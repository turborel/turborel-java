package com.turborel.jdbc.internal.tls;

import com.turborel.jdbc.TurborelException;
import com.turborel.jdbc.internal.codec.Broken;
import java.net.Socket;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.List;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.TrustManager;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.X509ExtendedTrustManager;
import org.jspecify.annotations.Nullable;

/**
 * A client's TLS ([CLIENT Connecting]): the authorities it trusts, the certificate it presents if
 * any, and whether it checks the server's certificate is of the name connected to. The JDK's own
 * JSSE does the work (RULES.md D1).
 */
public final class TlsConfig {
    /** The TLS protocol the context is made for, which negotiates TLS 1.3 or 1.2. */
    private static final String PROTOCOL = "TLS";

    /** The identification JSSE checks a server's certificate's name by. */
    static final String CHECK_NAME = "HTTPS";

    /** The alias of the client's key in its key store. */
    private static final String IDENTITY = "identity";

    /** What an identity read from memory is called, as a failure names it. */
    private static final String MEMORY = "the identity held in memory";

    /** The SQLSTATE of an identity refused as it is made, before any connection: unable to connect. */
    private static final String UNABLE_TO_CONNECT = "08001";

    /** The password of the key store held in memory alone. */
    private static final char[] IN_MEMORY = new char[0];

    private final SSLContext context;
    private final boolean checkName;
    private final Offering offering;
    private final String[] groups;

    private TlsConfig(SSLContext context, boolean checkName, Offering offering) throws TurborelException {
        this.context = context;
        this.checkName = checkName;
        this.offering = offering;
        this.groups = offering.namedGroups(context);
    }

    /**
     * As it is, taking the versions and offering the groups {@code offered} says ([CLIENT Versions
     * and key exchange]).
     *
     * @param offered the versions and groups
     * @return the configuration
     * @throws TurborelException SQLSTATE 08001 where the JDK cannot offer them
     */
    public TlsConfig offering(Offering offered) throws TurborelException {
        return new TlsConfig(context, checkName, offered);
    }

    /** The versions and groups it offers. */
    Offering offering() {
        return offering;
    }

    /** JSSE's names of the groups it offers, empty for the JDK's own. */
    String[] groups() {
        return groups.clone();
    }

    /**
     * A TLS that trusts the certificates of a PEM file, and only them, and checks the server's
     * name, as Turborel's {@code tls::trusting} does.
     *
     * @param roots the PEM file of authorities
     * @return the configuration
     * @throws TurborelException a connection failure if the file cannot be read or holds none
     */
    public static TlsConfig trusting(Path roots) throws TurborelException {
        return of(Roots.of(roots, false, System::getenv), null);
    }

    /**
     * A TLS that trusts the certificates of a PEM file and presents a certificate chain and key,
     * its own first, for the mechanism {@code certificate}, as Turborel's {@code tls::presenting}.
     *
     * @param roots the PEM file of authorities
     * @param chain the PEM file of the client's certificate chain
     * @param key the PEM file of its private key
     * @return the configuration
     * @throws TurborelException a connection failure if a file cannot be read, or the key does not
     *     fit
     */
    public static TlsConfig presenting(Path roots, Path chain, Path key) throws TurborelException {
        return of(Roots.of(roots, false, System::getenv), new Identity(Pem.certificates(chain), Pem.privateKey(key)));
    }

    /**
     * A TLS that trusts the authorities of a store, presents an identity if one is given, and
     * checks the server's name.
     *
     * @param trusted the authorities trusted
     * @param identity the client's certificate chain and key, or none
     * @return the configuration
     * @throws TurborelException a connection failure if the JDK cannot make it
     */
    public static TlsConfig of(KeyStore trusted, @Nullable Identity identity) throws TurborelException {
        return of(trusted, identity, true);
    }

    /**
     * A TLS that trusts the authorities of a store, presents an identity if one is given, and
     * checks the server's name if asked: {@code verify-full} checks it, {@code verify-ca} not
     * ([CLIENT TLS by mode]).
     *
     * @param trusted the authorities trusted
     * @param identity the client's certificate chain and key, or none
     * @param checkName whether the server's certificate is checked to be of its name
     * @return the configuration
     * @throws TurborelException a connection failure if the JDK cannot make it
     */
    public static TlsConfig of(KeyStore trusted, @Nullable Identity identity, boolean checkName)
            throws TurborelException {
        try {
            TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trust.init(trusted);
            return of(trust.getTrustManagers(), identity, checkName);
        } catch (GeneralSecurityException e) {
            throw Broken.connection("[CLIENT Connecting] cannot make TLS: " + e.getMessage());
        }
    }

    /**
     * A TLS of the trust managers given.
     *
     * @param trust what checks the server's certificate
     * @param identity the client's certificate chain and key, or none
     * @param checkName whether the server's certificate is checked to be of its name
     * @return the configuration
     * @throws TurborelException a connection failure if the JDK cannot make it
     */
    public static TlsConfig of(TrustManager[] trust, @Nullable Identity identity, boolean checkName)
            throws TurborelException {
        try {
            SSLContext context = SSLContext.getInstance(PROTOCOL);
            context.init(identity == null ? null : identity.managers(), trust.clone(), null);
            return new TlsConfig(context, checkName, Offering.DEFAULT);
        } catch (GeneralSecurityException e) {
            throw Broken.connection("[CLIENT Connecting] cannot make TLS: " + e.getMessage());
        }
    }

    /**
     * The TLS of {@code prefer} and {@code require} ([CLIENT TLS by mode]): any certificate the
     * server presents taken, the handshake's signatures still checked against its key, so it keeps
     * out an eavesdropper and not a server in the middle; an identity presented if one is given.
     *
     * @param identity the client's certificate chain and key, or none
     * @return the configuration
     * @throws TurborelException a connection failure if the JDK cannot make it
     */
    public static TlsConfig unchecked(@Nullable Identity identity) throws TurborelException {
        return of(new TrustManager[] {new Unchecked()}, identity, false);
    }

    /** Takes any certificate a server presents; a client's it never sees. */
    static final class Unchecked extends X509ExtendedTrustManager {
        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType) {
            // Taken unchecked, as prefer and require ask.
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, Socket socket) {
            // Taken unchecked, as prefer and require ask.
        }

        @Override
        public void checkServerTrusted(X509Certificate[] chain, String authType, SSLEngine engine) {
            // Taken unchecked, as prefer and require ask.
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType) throws CertificateException {
            throw new CertificateException("a client's TLS checks no client");
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, Socket socket)
                throws CertificateException {
            throw new CertificateException("a client's TLS checks no client");
        }

        @Override
        public void checkClientTrusted(X509Certificate[] chain, String authType, SSLEngine engine)
                throws CertificateException {
            throw new CertificateException("a client's TLS checks no client");
        }

        @Override
        public X509Certificate[] getAcceptedIssuers() {
            return new X509Certificate[0];
        }
    }

    /**
     * What makes its sockets.
     *
     * @return the context
     */
    SSLContext context() {
        return context;
    }

    /**
     * Whether it checks the server's certificate is of the name connected to.
     *
     * @return whether it checks the name
     */
    public boolean checksName() {
        return checkName;
    }

    /**
     * A client's certificate chain, its own first, and its private key.
     *
     * @param chain the chain
     * @param key the private key
     */
    public record Identity(List<X509Certificate> chain, PrivateKey key) {
        /**
         * An identity of the parts given.
         *
         * @param chain the chain, copied
         * @param key the private key
         */
        public Identity {
            chain = List.copyOf(chain);
        }

        /**
         * An identity of a certificate chain and key held in memory as PEM, the chain the client's
         * own first, the key PKCS #8, PKCS #1 or SEC 1 ([CLIENT A certificate held in memory]).
         *
         * @param chain the chain's PEM
         * @param key the key's PEM
         * @return the identity
         * @throws TurborelException SQLSTATE 08001 of a chain of no certificate, a key that cannot be
         *     read, or a key not the first certificate's
         */
        public static Identity fromPem(String chain, String key) throws TurborelException {
            try {
                return checked(Pem.certificates(MEMORY, chain), Pem.privateKey(MEMORY, key));
            } catch (TurborelException unread) {
                throw refused(unread.getMessage());
            }
        }

        /**
         * An identity of certificates and a key held in memory as DER, the chain the client's own
         * first, the key PKCS #8, PKCS #1 or SEC 1.
         *
         * @param chain each certificate's DER
         * @param key the key's DER
         * @return the identity
         * @throws TurborelException SQLSTATE 08001 as {@link #fromPem}'s
         */
        public static Identity fromDer(List<byte[]> chain, byte[] key) throws TurborelException {
            List<X509Certificate> read = new java.util.ArrayList<>();
            try {
                java.security.cert.CertificateFactory factory =
                        java.security.cert.CertificateFactory.getInstance("X.509");
                for (byte[] der : chain) {
                    read.add((X509Certificate) factory.generateCertificate(new java.io.ByteArrayInputStream(der)));
                }
                return checked(read, Pem.privateKey(MEMORY, key));
            } catch (GeneralSecurityException | TurborelException unread) {
                throw refused(unread.getMessage());
            }
        }

        /**
         * The identity of a key entry of a key store, as one the platform's keychain or a PKCS #12
         * file loaded into memory gives.
         *
         * @param store the store, loaded
         * @param alias the entry's alias
         * @param password the entry's password
         * @return the identity
         * @throws TurborelException SQLSTATE 08001 of an alias of no key entry, or as {@link #fromPem}'s
         */
        public static Identity fromKeyStore(KeyStore store, String alias, char[] password) throws TurborelException {
            try {
                if (!(store.getKey(alias, password) instanceof PrivateKey key)) {
                    throw refused("[CLIENT A certificate held in memory] the key store has no private key " + alias);
                }
                Certificate[] chain = store.getCertificateChain(alias);
                List<X509Certificate> read = new java.util.ArrayList<>();
                for (Certificate each : chain == null ? new Certificate[0] : chain) {
                    if (each instanceof X509Certificate x509) {
                        read.add(x509);
                    }
                }
                return checked(read, key);
            } catch (GeneralSecurityException unread) {
                throw refused(
                        "[CLIENT A certificate held in memory] cannot read the key store: " + unread.getMessage());
            }
        }

        /**
         * An identity of a chain and key, refused where the chain has no certificate, a certificate
         * is not of X.509 or the key is not the first certificate's.
         */
        static Identity checked(List<X509Certificate> chain, PrivateKey key) throws TurborelException {
            if (chain.isEmpty()) {
                throw refused("[CLIENT A certificate held in memory] a chain of no certificate");
            }
            X509Certificate own = chain.get(0);
            if (!Keys.pair(key, own.getPublicKey())) {
                throw refused("[CLIENT A certificate held in memory] the private key held in memory is not the key of"
                        + " the certificate of " + own.getSubjectX500Principal().getName());
            }
            return new Identity(chain, key);
        }

        private static TurborelException refused(@Nullable String why) {
            return new TurborelException(Broken.SQLCODE, UNABLE_TO_CONNECT, String.valueOf(why));
        }

        /** Names its certificate, never its key. */
        @Override
        public String toString() {
            return "Identity[" + chain.get(0).getSubjectX500Principal().getName() + "]";
        }

        javax.net.ssl.KeyManager[] managers() throws GeneralSecurityException {
            KeyStore store = KeyStore.getInstance(KeyStore.getDefaultType());
            try {
                store.load(null, IN_MEMORY);
            } catch (java.io.IOException e) {
                throw new GeneralSecurityException(e.getMessage(), e);
            }
            store.setKeyEntry(IDENTITY, key, IN_MEMORY, chain.toArray(new Certificate[0]));
            KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            keys.init(store, IN_MEMORY);
            return keys.getKeyManagers();
        }
    }
}
