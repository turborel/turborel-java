package com.turborel.jdbc.internal.settings;

import com.turborel.jdbc.TurborelException;
import com.turborel.jdbc.internal.auth.Certificate;
import com.turborel.jdbc.internal.auth.ChannelBinding;
import com.turborel.jdbc.internal.auth.Mechanism;
import com.turborel.jdbc.internal.auth.Scram;
import com.turborel.jdbc.internal.auth.Trust;
import com.turborel.jdbc.internal.codec.Broken;
import com.turborel.jdbc.internal.codec.Failure;
import com.turborel.jdbc.internal.session.Connect;
import com.turborel.jdbc.internal.session.Connection;
import com.turborel.jdbc.internal.session.Login;
import com.turborel.jdbc.internal.session.Offer;
import com.turborel.jdbc.internal.tls.TlsConfig;
import com.turborel.jdbc.internal.transport.Io;
import com.turborel.jdbc.internal.transport.Target;
import com.turborel.jdbc.internal.transport.Timeouts;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;
import org.jspecify.annotations.Nullable;

/**
 * Connecting as {@link Settings} say, to one of several servers ([CLIENT Several servers]): each
 * host tried in the order given, or in an order chosen at random for each connection under {@link
 * LoadBalance#RANDOM}, and each address a host's name resolves to in turn, every step within the
 * connect timeout. A server reached, logged in to and of the role the settings ask ({@link Role})
 * is kept; another is left and the next tried, but a refusal not to be retried (08T01) is given
 * whole at once. A round that kept none, one host refusing while its database is opened again,
 * or a replica's made anew awaits its group's state (08T02), is made again after a wait ({@link Again}). No server kept, the failure says why each was not.
 * A host whose server answered that it is gone, TBS01 or TBR04, as it was connected to or later on
 * a connection it made, is passed by every connection of the same settings after, a pool's too,
 * never sent anything again on the driver's own (RULES.md D21). A host that refuses a login with
 * 53100, its database waiting for room under STORAGE.MAX_BYTES, is passed for the next and not tried
 * again in a later round of the same connecting, as that wait lasts until an operator acts, and
 * so is one that refuses with 08T04, a range that keeps bounds. A refusal of 08T03 is followed to
 * the node its detail names, as far as three times in a row (Turborel's RULES.md D3610, D3619). As Turborel's {@code
 * client/src/failover.rs}, which has no gone host.
 */
final class Failover {
    /** The multiplier of the generator that orders hosts at random (Knuth's MMIX linear congruential generator). */
    private static final long MULTIPLIER = 6_364_136_223_846_793_005L;

    /** Its increment (MMIX's). */
    private static final long INCREMENT = 1_442_695_040_888_963_407L;

    /** The high bits of its state taken for each draw, the low bits of a linear congruential generator being the weakest. */
    private static final int DRAW_SHIFT = 33;

    /** The SQLSTATE class of a refusal of the user. */
    private static final String REFUSED = "28";

    /** The SQLSTATE of a connection a server rejected for now, as while its database reopens: connect again. */
    private static final String REJECTED = "08004";

    /** The SQLSTATE of a refusal not to be retried, while the database is held REFUSED: no next host is tried. */
    private static final String HELD_REFUSED = "08T01";

    /** The nanoseconds of a millisecond. */
    private static final int NANOS_PER_MILLI = 1_000_000;

    /**
     * The refusals whose host is passed in every later round of the same connecting: 53100, a
     * database waiting for room under its STORAGE.MAX_BYTES, no moment's wait (Turborel's RULES.md
     * D3641); 08T04, a range that keeps bounds refusing a client that did not ask for {@code range},
     * not to be retried (Turborel's RULES.md D3619).
     */
    private static final java.util.Set<String> PASSED_LATER = java.util.Set.of("53100", "08T04");

    /** A refusal sending the connection on to the node that writes its range, its detail that node's address. */
    private static final String SENT_ON = "08T03";

    /** The greatest port, a {@code u16}. */
    private static final int MOST_PORT = 0xFFFF;

    /** The most times in a row a connection is sent on to another node (Turborel's RULES.md D3610). */
    private static final int SENDS = 3;

    /** Why a host is passed: its server answered that it is gone. */
    private static final String GONE_PASSED = "[CLIENT Several servers] passed: its server answered that it is gone"
            + " (SQLSTATE TBS01 or TBR04) and serves nothing until it is stopped";

    private Failover() {}

    /** A seed of the system's randomness. */
    static long seed() {
        return ThreadLocalRandom.current().nextLong();
    }

    /**
     * {@code items} in an order drawn from {@code seed} (Fisher and Yates, as Durstenfeld gives
     * it): each order as likely, for a seed drawn at random; the same order as the reference's for
     * the same seed.
     */
    static <T> void shuffle(List<T> items, long seed) {
        long state = seed;
        for (int i = items.size() - 1; i >= 1; i--) {
            state = state * MULTIPLIER + INCREMENT;
            long drawn = Long.remainderUnsigned(state >>> DRAW_SHIFT, i + 1L);
            items.set(i, items.set((int) drawn, items.get(i)));
        }
    }

    /** A target of a host, or why it has none, as a Rust result holds either. */
    @FunctionalInterface
    private interface Resolved {
        Target target() throws TurborelException;
    }

    /**
     * A target of a host, named as a failure names it.
     *
     * @param at its name
     * @param resolved the target, or why there is none
     */
    private record Reached(String at, Resolved resolved) {}

    /** The connection {@link Settings#connect} gives. */
    static Connection connect(Settings settings) throws TurborelException {
        long began = System.nanoTime();
        Duration wait = Duration.ZERO;
        Map<Host, TurborelException> full = new HashMap<>();
        while (true) {
            long round = System.nanoTime();
            List<String> at = new ArrayList<>();
            List<TurborelException> tried = new ArrayList<>();
            Connection kept = round(settings, full, at, tried);
            if (kept != null) {
                return kept;
            }
            wait = Again.pause(wait, Duration.ofNanos(System.nanoTime() - round));
            if (!Again.again(tried, Duration.ofNanos(System.nanoTime() - began), wait, settings.connectTimeout())) {
                throw noneKept(at, tried);
            }
            try {
                Thread.sleep(wait.toMillis(), wait.toNanosPart() % NANOS_PER_MILLI);
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw noneKept(at, tried);
            }
        }
    }

    /**
     * One round of the hosts, in the order the settings say: a connection kept, or none, each
     * failure in turn put in {@code tried}, at the address put in {@code at}.
     *
     * @throws TurborelException a refusal not to be retried, 08T01, at once; a failure of the
     *     settings' TLS
     */
    private static @Nullable Connection round(
            Settings settings, Map<Host, TurborelException> full, List<String> at, List<TurborelException> tried)
            throws TurborelException {
        List<Host> hosts = new ArrayList<>(settings.hosts());
        if (settings.loadBalance() == LoadBalance.RANDOM) {
            shuffle(hosts, seed());
        }
        boolean overTcp = hosts.stream().anyMatch(h -> h instanceof Host.Tcp) || settings.range() != null;
        TlsConfig tls = overTcp ? Modes.config(settings.tlsMode(), settings.tls(), settings.credentials()) : null;
        tls = tls == null ? null : tls.offering(settings.offering());
        for (Host host : hosts) {
            if (settings.isGone(host)) {
                at.add(host.toString());
                tried.add(new TurborelException(Broken.SQLCODE, Invalid.UNABLE_TO_CONNECT, GONE_PASSED));
                continue;
            }
            TurborelException waiting = full.get(host);
            if (waiting != null) {
                at.add(host.toString());
                tried.add(waiting);
                continue;
            }
            for (Reached reached : targets(host, settings.tls().serverName(), tls)) {
                try {
                    return sent(settings, host, reached, tls);
                } catch (TurborelException failure) {
                    if (HELD_REFUSED.equals(failure.getSQLState())) {
                        throw failure;
                    }
                    if (Failure.gone(failure.getSQLState())) {
                        settings.gone(host);
                    }
                    if (PASSED_LATER.contains(failure.getSQLState())) {
                        full.put(host, failure);
                    }
                    at.add(reached.at());
                    tried.add(failure);
                }
            }
        }
        return null;
    }

    /**
     * The targets of {@code host}, each named: its local socket, or each address its name resolves
     * to, over TLS as {@code tls} says, the server's certificate of the name {@code serverName},
     * else the host's.
     */
    private static List<Reached> targets(Host host, @Nullable String serverName, @Nullable TlsConfig tls) {
        if (host instanceof Host.Local local) {
            return List.of(new Reached(local.name(), () -> new Target.Local(local.path())));
        }
        Host.Tcp tcp = (Host.Tcp) host;
        String server = serverName == null ? tcp.name() : serverName;
        List<Reached> found = new ArrayList<>();
        try {
            for (InetAddress address : InetAddress.getAllByName(tcp.name())) {
                InetSocketAddress a = new InetSocketAddress(address, tcp.port());
                Target target = tls == null ? new Target.Tcp(a) : new Target.Tls(a, server, tls);
                found.add(new Reached(tcp.name() + " (" + text(a) + ")", () -> target));
            }
        } catch (UnknownHostException e) {
            TurborelException failure = Io.failed("resolve the name", e);
            found.add(new Reached(tcp.name() + ":" + tcp.port(), () -> {
                throw failure;
            }));
        }
        return found;
    }

    /** An address and port as Rust writes a socket address: an IPv6 address in brackets, in its shortest form. */
    static String text(InetSocketAddress a) {
        InetAddress address = a.getAddress();
        if (address instanceof Inet6Address v6) {
            int scope = v6.getScopeId();
            return "[" + Ipv6Text.of(v6.getAddress()) + (scope == 0 ? "" : "%" + scope) + "]:" + a.getPort();
        }
        return address.getHostAddress() + ":" + a.getPort();
    }

    /**
     * Refuses, before anything is sent, settings whose channel binding is required and that
     * cannot bind one to {@code target}: a connection not over TLS, or no password for SCRAM.
     */
    private static void bindable(Settings settings, Host host, Target target) throws TurborelException {
        boolean binds = settings.passwordFor(host) != null;
        if (settings.bindingFor(binds, target.tls()) == ChannelBinding.REQUIRE && !(binds && target.tls())) {
            throw new TurborelException(
                    Broken.SQLCODE,
                    Invalid.INVALID_AUTHORIZATION,
                    "[CLIENT TLS by mode] channel binding is required: SCRAM over TLS alone binds one");
        }
    }

    /** What proves the user at {@code host}, over {@code target}. */
    private static Mechanism proof(Settings settings, Host host, Target target) {
        String password = settings.passwordFor(host);
        if (password != null) {
            ChannelBinding binding = settings.bindingFor(true, target.tls());
            return new Scram(password).channelBinding(binding).withCache(settings.keyCache());
        }
        boolean presents = settings.credentials() != null || settings.tls().certificate() != null;
        return presents ? new Certificate() : new Trust();
    }

    /**
     * A connection to {@code host} reached as {@code reached} is; refused with 08T03, which names in
     * its detail the node that writes the range, a connection to that node at once, over its
     * targets as a host of the settings, sent on again as far as {@link #SENDS} times in a row; else
     * the refusal (Turborel's RULES.md D3610).
     */
    private static Connection sent(Settings settings, Host host, Reached reached, @Nullable TlsConfig tls)
            throws TurborelException {
        TurborelException failure;
        try {
            return attempt(settings, host, reached.resolved().target());
        } catch (TurborelException refused) {
            failure = refused;
        }
        for (int i = 0; i < SENDS; i++) {
            Host.Tcp next = sentOn(failure);
            if (next == null) {
                throw failure;
            }
            for (Reached writer : targets(next, settings.tls().serverName(), tls)) {
                try {
                    return attempt(settings, next, writer.resolved().target());
                } catch (TurborelException refused) {
                    failure = refused;
                }
            }
        }
        throw failure;
    }

    /**
     * The node {@code failure} sends the connection on to: of SQLSTATE 08T03, decided by it alone,
     * its detail a host and a port, an IPv6 address in brackets; else none.
     */
    static Host.@Nullable Tcp sentOn(TurborelException failure) {
        String address = failure.diagnostics().get("DETAIL");
        return SENT_ON.equals(failure.getSQLState()) && address != null ? hostOf(address) : null;
    }

    /** The host and port {@code address} names, an IPv6 address in brackets, or none. */
    static Host.@Nullable Tcp hostOf(String address) {
        int colon = address.lastIndexOf(':');
        if (colon < 0) {
            return null;
        }
        String name = address.substring(0, colon);
        int port;
        try {
            port = Integer.parseInt(address.substring(colon + 1));
        } catch (NumberFormatException none) {
            return null;
        }
        if (name.startsWith("[") && name.endsWith("]") && name.length() > 1) {
            name = name.substring(1, name.length() - 1);
        }
        boolean ported = port >= 0 && port <= MOST_PORT;
        return ported && !name.isEmpty() ? new Host.Tcp(name, port) : null;
    }

    /**
     * A connection to {@code host} over {@code target}, logged in and of the role asked; under
     * {@link TlsMode#PREFER}, over plain TCP if TLS cannot be begun.
     */
    private static Connection attempt(Settings settings, Host host, Target target) throws TurborelException {
        bindable(settings, host, target);
        Timeouts timeouts = new Timeouts(settings.connectTimeout(), null);
        Target.Preferred reached = settings.tlsMode() == TlsMode.PREFER
                ? target.openedPreferring(timeouts.connect())
                : new Target.Preferred(target, target.opened(timeouts.connect()));
        try {
            bindable(settings, host, reached.target());
        } catch (TurborelException refused) {
            reached.opened().duplex().close();
            throw refused;
        }
        Login login = new Login(settings.user(), proof(settings, host, reached.target()));
        Connection connection = Connect.over(reached.target(), reached.opened(), login, timeouts, offer(settings));
        connection.told().whenGone(() -> settings.gone(host));
        try {
            ofRole(settings, connection);
        } catch (TurborelException left) {
            connection.close();
            throw left;
        }
        return connection;
    }

    /**
     * What a connection of the settings asks for as it opens: every capability but compression,
     * the program's name, if given, as the connection attribute {@code application}, and the
     * database and role, if given.
     */
    static Offer offer(Settings settings) {
        String name = settings.applicationName();
        Offer offer = Offer.standard().database(settings.database()).role(settings.role());
        Long range = settings.range();
        offer = range == null ? offer : offer.range(range);
        return name == null ? offer : offer.attribute(Offer.APPLICATION, name);
    }

    /** Refuses {@code connection} if its server is not of the role the settings ask (SQLSTATE 08001). */
    private static void ofRole(Settings settings, Connection connection) throws TurborelException {
        Role wanted = switch (settings.target()) {
            case ANY -> null;
            case READ_WRITE -> Role.READ_WRITE;
            case READ_ONLY -> Role.READ_ONLY;
        };
        if (wanted == null) {
            return;
        }
        Role found = Role.of(connection);
        if (found != wanted) {
            throw Invalid.setting("[CLIENT Several servers] the server is " + found.describe() + ", and "
                    + wanted.describe() + " is asked");
        }
    }

    /**
     * The failure of a connection none of the addresses {@code at} gave, each the failure of
     * {@code tried} at its place.
     */
    static TurborelException noneKept(List<String> at, List<TurborelException> tried) {
        if (tried.size() == 1) {
            return tried.get(0);
        }
        boolean refused = !tried.isEmpty()
                && String.valueOf(tried.get(tried.size() - 1).getSQLState()).startsWith(REFUSED);
        List<String> reasons = new ArrayList<>(tried.size());
        for (int i = 0; i < tried.size(); i++) {
            reasons.add(at.get(i) + ": " + tried.get(i).getMessage());
        }
        String message = reasons.isEmpty()
                ? "[CLIENT Several servers] no server is named"
                : "[CLIENT Several servers] no server was kept: " + String.join("; ", reasons);
        boolean rejected = !tried.isEmpty() && tried.stream().allMatch(t -> REJECTED.equals(t.getSQLState()));
        String state = refused ? Invalid.INVALID_AUTHORIZATION : rejected ? REJECTED : Invalid.UNABLE_TO_CONNECT;
        TurborelException failure = new TurborelException(Broken.SQLCODE, state, message);
        tried.forEach(failure::addSuppressed);
        return failure;
    }
}
