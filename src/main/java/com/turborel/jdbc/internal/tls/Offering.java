package com.turborel.jdbc.internal.tls;

import com.turborel.jdbc.TurborelException;
import com.turborel.jdbc.internal.codec.Broken;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import org.jspecify.annotations.Nullable;

/**
 * The versions of TLS a connection takes and the key exchange groups it offers ([CLIENT Versions
 * and key exchange]): TLS 1.3 alone unless 1.2 is allowed too, and the groups in order, the hybrid
 * X25519MLKEM768 first by default. JSSE names the groups as Turborel does, in another case, and
 * chooses them only from JDK 20, where {@code SSLParameters.setNamedGroups} is found by name, the
 * library being compiled for release 17; of the groups asked, those the JDK has are offered.
 *
 * @param withTls12 whether TLS 1.2 is taken too, of {@code tls_least_version} 1.2
 * @param groups the groups, by Turborel's names, in order
 */
public record Offering(boolean withTls12, List<String> groups) {
    /** The groups Turborel knows, by its names. */
    static final List<String> KNOWN =
            List.of("X25519MLKEM768", "SECP256R1MLKEM768", "MLKEM768", "MLKEM1024", "X25519", "SECP256R1", "SECP384R1");

    /** The groups offered by default, in order. */
    static final List<String> DEFAULT_GROUPS = List.of("X25519MLKEM768", "X25519", "SECP256R1", "SECP384R1");

    /** TLS 1.3 alone, the default groups. */
    public static final Offering DEFAULT = new Offering(false, DEFAULT_GROUPS);

    /** The SQLSTATE of an offering refused before any connection: unable to connect. */
    private static final String UNABLE_TO_CONNECT = "08001";

    /** What {@code String.split} keeps, every part, empty ones too. */
    private static final int EVERY_PART = -1;

    /** JSSE's names of the protocols. */
    private static final String TLS12 = "TLSv1.2";

    /** JSSE's named groups, read and chosen, of JDK 20 and later; none before. */
    private static final @Nullable Jsse JSSE = Jsse.found();

    /**
     * JSSE's {@code SSLParameters.getNamedGroups} and {@code setNamedGroups}, found by name.
     *
     * @param get what reads the groups a context enables
     * @param set what sets the groups a connection offers
     */
    private record Jsse(Method get, Method set) {
        static @Nullable Jsse found() {
            try {
                return new Jsse(
                        SSLParameters.class.getMethod("getNamedGroups"),
                        SSLParameters.class.getMethod("setNamedGroups", String[].class));
            } catch (NoSuchMethodException absent) {
                return null;
            }
        }
    }

    /**
     * An offering of the groups given, copied.
     *
     * @param withTls12 whether TLS 1.2 is taken too
     * @param groups the groups
     */
    public Offering {
        groups = List.copyOf(groups);
    }

    /**
     * The offering of the settings {@code tls_least_version} and {@code tls_key_exchange}, each
     * its default if none.
     *
     * @param leastVersion {@code 1.2} or {@code 1.3}, or none
     * @param keyExchange the groups, by commas, in order, or none
     * @return the offering
     * @throws TurborelException SQLSTATE 08001 of another version, or a list of no group, of a name
     *     no group has, or of a group twice
     */
    public static Offering of(@Nullable String leastVersion, @Nullable String keyExchange) throws TurborelException {
        boolean withTls12 = false;
        if (leastVersion != null && !leastVersion.equals("1.3")) {
            if (!leastVersion.equals("1.2")) {
                throw refused("tls_least_version is 1.2 or 1.3, not " + leastVersion);
            }
            withTls12 = true;
        }
        if (keyExchange == null) {
            return new Offering(withTls12, DEFAULT_GROUPS);
        }
        List<String> groups = new ArrayList<>();
        for (String named : keyExchange.split(",", EVERY_PART)) {
            String group = named.trim().toUpperCase(Locale.ROOT);
            if (!KNOWN.contains(group)) {
                throw refused("tls_key_exchange names no group " + named.trim() + ": the groups are " + KNOWN);
            }
            if (groups.contains(group)) {
                throw refused("tls_key_exchange names " + group + " twice");
            }
            groups.add(group);
        }
        return new Offering(withTls12, groups);
    }

    /**
     * JSSE's names of the groups offered, of those {@code context} enables, in this order: none
     * where the JDK chooses no groups, before JDK 20, and the default is asked, so the JDK's own
     * are offered.
     *
     * @param context the context the connection is made by
     * @return the groups, empty for the JDK's own
     * @throws TurborelException SQLSTATE 08001 where the JDK has none of the groups asked, or chooses
     *     none and other groups than the default are asked
     */
    String[] namedGroups(SSLContext context) throws TurborelException {
        Jsse jsse = JSSE;
        if (jsse == null) {
            return byDefault();
        }
        try {
            return select((String[]) jsse.get().invoke(context.getDefaultSSLParameters()));
        } catch (IllegalAccessException | InvocationTargetException | ClassCastException e) {
            throw Broken.connection("[CLIENT Versions and key exchange] cannot read the JDK's groups: " + e);
        }
    }

    /** Of a JDK that chooses no groups: none, the JDK's own, for the default list; another refused. */
    String[] byDefault() throws TurborelException {
        if (!groups.equals(DEFAULT_GROUPS)) {
            throw refused("this JDK chooses no key exchange groups, as JDK 20 and later do, so offers its own: "
                    + "tls_key_exchange is its default here");
        }
        return new String[0];
    }

    /**
     * JSSE's names of the groups asked that the JDK enables, in the order asked.
     *
     * @param enabled JSSE's names of the groups the JDK enables
     * @return the groups offered
     * @throws TurborelException SQLSTATE 08001 where the JDK enables none of them
     */
    String[] select(String[] enabled) throws TurborelException {
        List<String> offered = new ArrayList<>();
        for (String group : groups) {
            for (String jsse : enabled) {
                if (jsse.equalsIgnoreCase(group)) {
                    offered.add(jsse);
                }
            }
        }
        if (offered.isEmpty()) {
            throw refused("this JDK's TLS has none of the key exchange groups " + groups);
        }
        return offered.toArray(new String[0]);
    }

    /**
     * Sets the protocols and the groups of a connection's parameters.
     *
     * @param parameters the parameters
     * @param groupsOffered JSSE's names of the groups, empty for the JDK's own
     * @throws TurborelException a connection failure if the JDK refuses them
     */
    void apply(SSLParameters parameters, String[] groupsOffered) throws TurborelException {
        parameters.setProtocols(withTls12 ? new String[] {Handshake.TLS13, TLS12} : new String[] {Handshake.TLS13});
        Jsse jsse = JSSE;
        if (jsse != null && groupsOffered.length > 0) {
            try {
                jsse.set().invoke(parameters, (Object) groupsOffered.clone());
            } catch (IllegalAccessException | InvocationTargetException e) {
                throw Broken.connection("[CLIENT Versions and key exchange] the JDK refused the groups: " + e);
            }
        }
    }

    private static TurborelException refused(String why) {
        return new TurborelException(Broken.SQLCODE, UNABLE_TO_CONNECT, "[CLIENT Versions and key exchange] " + why);
    }
}
