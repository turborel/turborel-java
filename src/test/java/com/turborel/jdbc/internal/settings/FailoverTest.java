package com.turborel.jdbc.internal.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.turborel.jdbc.TurborelException;
import com.turborel.jdbc.internal.codec.Frames;
import com.turborel.jdbc.internal.codec.Writer;
import com.turborel.jdbc.internal.session.Connection;
import com.turborel.jdbc.internal.transport.Target;
import com.turborel.jdbc.testing.Ending;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** Connecting to one of several servers ([CLIENT Several servers], [CLIENT TLS by mode]). */
class FailoverTest {
    /** The orders the reference's shuffle gives 0 to 7 for the seeds 7, 0, all ones and 123456789. */
    private static final long[] SEEDS = {7L, 0L, -1L, 123_456_789L};

    private static final List<List<Integer>> ORDERS = List.of(
            List.of(7, 0, 2, 1, 5, 3, 4, 6),
            List.of(3, 0, 2, 4, 5, 6, 1, 7),
            List.of(6, 5, 4, 7, 2, 1, 3, 0),
            List.of(3, 5, 0, 2, 1, 6, 7, 4));

    private static List<Integer> order(long seed) {
        List<Integer> hosts = IntStream.range(0, 8).boxed().collect(Collectors.toCollection(ArrayList::new));
        Failover.shuffle(hosts, seed);
        return hosts;
    }

    /**
     * Verifies: [CLIENT Several servers] hosts ordered at random are each host once, in an order
     * the seed decides, the same for the same seed and the same as the reference's; different
     * seeds give different orders; one host or none stays as it is.
     */
    @Test
    void hostsAreShuffledByTheirSeed() {
        for (int i = 0; i < SEEDS.length; i++) {
            assertEquals(ORDERS.get(i), order(SEEDS[i]), "seed " + SEEDS[i]);
        }
        Set<List<Integer>> orders = new HashSet<>();
        for (long seed = 0; seed < 16; seed++) {
            orders.add(order(seed));
        }
        assertTrue(orders.size() > 8, orders::toString);
        List<Integer> one = new ArrayList<>(List.of(1));
        Failover.shuffle(one, 3);
        Failover.shuffle(new ArrayList<Integer>(), 3);
        assertEquals(List.of(1), one);
        assertNotEquals(Failover.seed(), Failover.seed(), "each seed the system's own");
    }

    /**
     * Verifies: [CLIENT Several servers] of one server tried, its own failure is given; of
     * several, SQLSTATE 08001 names each and why, or 28000 where the last refused the user, or
     * 08004 where each rejected the connection for now, as during a reopen of its database, each
     * failure kept as suppressed; of none, 08001.
     */
    @Test
    void noServerKeptSaysWhyEachWasNot() {
        TurborelException lost = new TurborelException(-919, "08006", "cannot connect");
        TurborelException refused = new TurborelException(-919, "28000", "no");
        assertSame(refused, Failover.noneKept(List.of("a"), List.of(refused)));
        TurborelException both = Failover.noneKept(List.of("a", "b"), List.of(refused, lost));
        assertEquals("08001", both.getSQLState());
        assertEquals(-919, both.getErrorCode());
        assertTrue(
                String.valueOf(both.getMessage()).contains("a: no")
                        && String.valueOf(both.getMessage()).contains("b: cannot connect"),
                both.getMessage());
        assertEquals(2, both.getSuppressed().length);
        assertEquals(
                "28000",
                Failover.noneKept(List.of("b", "a"), List.of(lost, refused)).getSQLState());
        TurborelException again = new TurborelException(-919, "08004", "connect again");
        assertEquals(
                "08004",
                Failover.noneKept(List.of("a", "b"), List.of(again, again)).getSQLState(),
                "every server rejected it for now: connecting again may make it");
        assertEquals(
                "08001",
                Failover.noneKept(List.of("a", "b"), List.of(again, lost)).getSQLState());
        assertEquals(
                "08001",
                Failover.noneKept(List.of("a", "b"), List.of(refused, again)).getSQLState(),
                "a server that rejected it for now refused no credentials");
        TurborelException none = Failover.noneKept(List.of(), List.of());
        assertEquals("08001", none.getSQLState());
        assertTrue(String.valueOf(none.getMessage()).contains("no server is named"));
    }

    /**
     * Verifies: [CLIENT Several servers] an address is named as the reference names it: an IPv6
     * address in brackets in its shortest form, as Rust writes it, its scope after {@code %}.
     */
    @Test
    void addressesAreNamedAsTheReferenceNamesThem() throws IOException {
        String[][] cases = {
            {"::1", "::1"},
            {"fe80::1", "fe80::1"},
            {"2001:db8::ff00:42:8329", "2001:db8::ff00:42:8329"},
            {"::", "::"},
            {"1::", "1::"},
            {"::1.2.3.4", "::102:304"},
            {"1:0:0:2:0:0:0:3", "1:0:0:2::3"},
            {"1:0:0:2:0:0:3:4", "1::2:0:0:3:4"},
            {"1:0:2:3:4:5:6:7", "1:0:2:3:4:5:6:7"},
            {"ABCD:0:0:0:0:0:0:0", "abcd::"}
        };
        for (String[] each : cases) {
            assertEquals(each[1], Ipv6Text.of(InetAddress.getAllByName(each[0])[0].getAddress()), each[0]);
        }
        byte[] mapped = new byte[16];
        mapped[10] = (byte) 0xFF;
        mapped[11] = (byte) 0xFF;
        mapped[12] = 1;
        mapped[13] = 2;
        mapped[14] = 3;
        mapped[15] = 4;
        assertEquals("::ffff:1.2.3.4", Ipv6Text.of(mapped));
        mapped[10] = 0;
        assertEquals("::ff:102:304", Ipv6Text.of(mapped), "only ffff before it maps an IPv4 address");
        mapped[10] = (byte) 0xFF;
        mapped[0] = 1;
        assertEquals("100::ffff:102:304", Ipv6Text.of(mapped));
        InetAddress scoped =
                java.net.Inet6Address.getByAddress(null, InetAddress.getAllByName("fe80::1")[0].getAddress(), 3);
        assertEquals("[fe80::1%3]:7422", Failover.text(new InetSocketAddress(scoped, 7422)));
        assertEquals("[::1]:7422", Failover.text(new InetSocketAddress(InetAddress.getAllByName("::1")[0], 7422)));
        assertEquals("127.0.0.1:1", Failover.text(new InetSocketAddress(InetAddress.getAllByName("127.0.0.1")[0], 1)));
    }

    /** A port on loopback no server listens at: one the system gave, then gave up. */
    private static int dead() throws IOException {
        try (ServerSocket gone = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return gone.getLocalPort();
        }
    }

    private static Settings settings(String uri) throws TurborelException {
        return Settings.resolveIn(Options.fromUri(uri), name -> null);
    }

    /**
     * Verifies: [CLIENT TLS by mode] channel binding required is refused before any connection
     * (SQLSTATE 28000) by settings that cannot bind one: no password for SCRAM, or a connection
     * not over TLS; settings that can bind try the server, and an address no server listens at is
     * a connection failure; a name that does not resolve is named with its port.
     */
    @Test
    void bindingRequiredIsRefusedBeforeAnyConnection() throws IOException, TurborelException {
        int port = dead();
        for (String uri : List.of(
                "turborel://ann@127.0.0.1:" + port + "/?tls_mode=require&channel_binding=require",
                "turborel://ann:x@127.0.0.1:" + port + "/?tls_mode=disable&channel_binding=require")) {
            TurborelException e =
                    assertThrows(TurborelException.class, () -> settings(uri).connect());
            assertEquals("28000", e.getSQLState(), uri);
            assertTrue(String.valueOf(e.getMessage()).contains("channel binding is required"), e.getMessage());
        }
        String bound = "turborel://ann:x@127.0.0.1:" + port + "/?tls_mode=require&channel_binding=require";
        assertEquals(
                "08006",
                assertThrows(TurborelException.class, () -> settings(bound).connect())
                        .getSQLState());
        TurborelException unknown = assertThrows(
                TurborelException.class,
                () -> settings("turborel://ann@no-such-host.invalid:5/?tls_mode=disable")
                        .connect());
        assertEquals("08006", unknown.getSQLState());
        assertTrue(String.valueOf(unknown.getMessage()).contains("cannot resolve the name"), unknown.getMessage());
    }

    /**
     * A server on loopback that drops its first connection, as a server that takes no TLS ends a
     * handshake, then, if asked, answers the next with Ready and reads until the client closes.
     */
    private static Thread dropsThenReady(ServerSocket server, boolean then) {
        Thread thread = new Thread(() -> {
            try {
                Ending.end(server.accept());
                if (!then) {
                    return;
                }
                try (Socket accepted = server.accept()) {
                    accepted.getOutputStream()
                            .write(Frames.frame(
                                    (byte) 'R',
                                    new Writer()
                                            .string("ANN")
                                            .raw(new byte[16])
                                            .strings(List.of())
                                            .string("turborel 0.1.0")
                                            .toByteArray()));
                    InputStream in = accepted.getInputStream();
                    while (in.read() >= 0) {
                        // Read until the client closes.
                    }
                }
            } catch (IOException | TurborelException ended) {
                // The client closed, or the test ended the server.
            }
        });
        thread.start();
        return thread;
    }

    /**
     * Verifies: [CLIENT TLS by mode] under {@code prefer}, a server reached whose TLS handshake
     * fails is connected to again over plain TCP, but refused there (SQLSTATE 28000) where channel
     * binding is required; under {@code require}, its handshake failing, there is no connection.
     */
    @Test
    void preferFallsBackAndRequireDoesNot() throws IOException, TurborelException, InterruptedException {
        try (ServerSocket server = new ServerSocket(0, 2, InetAddress.getLoopbackAddress())) {
            Thread thread = dropsThenReady(server, true);
            String at = "127.0.0.1:" + server.getLocalPort();
            try (Connection plain =
                    settings("turborel://ann@" + at + "/?tls_mode=prefer").connect()) {
                assertInstanceOf(Target.Tcp.class, plain.target());
                assertEquals("ANN", plain.authorization());
            }
            thread.join();
            Thread again = dropsThenReady(server, false);
            TurborelException required = assertThrows(
                    TurborelException.class,
                    () -> settings("turborel://ann@" + at + "/?tls_mode=require")
                            .connect());
            assertTrue(String.valueOf(required.getMessage()).contains("handshake"), required.getMessage());
            again.join();
            Thread bound = dropsThenReady(server, false);
            TurborelException unbound = assertThrows(
                    TurborelException.class,
                    () -> settings("turborel://ann:x@" + at + "/?tls_mode=prefer&channel_binding=require")
                            .connect());
            assertEquals("28000", unbound.getSQLState(), "binding required, and TLS fell back to plain TCP");
            bound.join();
        }
    }

    /**
     * A server on loopback that answers one connection with an Error of {@code sqlstate}, then ends
     * it as Turborel's server does, so no reset of a close with the Hello unread, as Windows sends
     * one, loses the Error before the client reads it.
     */
    private static Thread refuses(ServerSocket server, String sqlstate) {
        Thread thread = new Thread(() -> {
            try (Socket accepted = server.accept()) {
                accepted.getOutputStream()
                        .write(Frames.frame(
                                (byte) 'E',
                                new Writer()
                                        .bits32(-919)
                                        .string(sqlstate)
                                        .string("refused")
                                        .flag(false)
                                        .flag(false)
                                        .flag(false)
                                        .toByteArray()));
                Ending.end(accepted);
            } catch (IOException | TurborelException ended) {
                // The client closed, or the test ended the server.
            }
        });
        thread.start();
        return thread;
    }

    /**
     * Verifies: [PROTOCOL A refusal not to be retried] a server's 08T01, while its database is held
     * REFUSED, is given whole at once, no next host tried; a server's 08004, connect again, leaves
     * the next host tried, which is kept.
     */
    @Test
    void aRefusalNotToBeRetriedTriesNoNextHost() throws IOException, TurborelException, InterruptedException {
        try (ServerSocket first = new ServerSocket(0, 2, InetAddress.getLoopbackAddress());
                ServerSocket second = new ServerSocket(0, 2, InetAddress.getLoopbackAddress())) {
            String hosts = "127.0.0.1:" + first.getLocalPort() + ",127.0.0.1:" + second.getLocalPort();
            Thread held = refuses(first, "08T01");
            TurborelException refused = assertThrows(
                    TurborelException.class,
                    () -> settings("turborel://ann@" + hosts + "/?tls_mode=disable")
                            .connect());
            assertEquals("08T01", refused.getSQLState(), refused.getMessage());
            assertEquals(0, refused.getSuppressed().length, "given whole, no other host named");
            held.join();
            second.setSoTimeout(200);
            assertThrows(java.net.SocketTimeoutException.class, second::accept, "the second host was not tried");
            Thread again = refuses(first, "08004");
            Thread kept = readyOnce(second);
            try (Connection c =
                    settings("turborel://ann@" + hosts + "/?tls_mode=disable").connect()) {
                assertEquals("ANN", c.authorization(), "the next host tried after 08004");
            }
            again.join();
            kept.join();
        }
    }

    /** A server on loopback that answers one connection with Ready and reads until the client closes. */
    private static Thread readyOnce(ServerSocket server) throws IOException {
        server.setSoTimeout(0);
        Thread thread = new Thread(() -> {
            try (Socket accepted = server.accept()) {
                accepted.getOutputStream()
                        .write(Frames.frame(
                                (byte) 'R',
                                new Writer()
                                        .string("ANN")
                                        .raw(new byte[16])
                                        .strings(List.of())
                                        .string("turborel 0.1.0")
                                        .toByteArray()));
                InputStream in = accepted.getInputStream();
                while (in.read() >= 0) {
                    // Read until the client closes.
                }
            } catch (IOException | TurborelException ended) {
                // The client closed, or the test ended the server.
            }
        });
        thread.start();
        return thread;
    }

    /**
     * A server on loopback that refuses each of the first {@code refusals} connections with 08T02,
     * as one whose database is opened again, then answers the next with Ready, until it is closed;
     * {@code count} counts the connections it took.
     */
    private static Thread reopening(
            ServerSocket server, int refusals, java.util.concurrent.atomic.AtomicInteger count) {
        Thread thread = new Thread(() -> {
            try {
                while (true) {
                    Socket accepted = server.accept();
                    if (count.incrementAndGet() <= refusals) {
                        accepted.getOutputStream()
                                .write(Frames.frame(
                                        (byte) 'E',
                                        new Writer()
                                                .bits32(-919)
                                                .string("08T02")
                                                .string("the database is opened again")
                                                .flag(false)
                                                .flag(false)
                                                .flag(false)
                                                .toByteArray()));
                        Ending.end(accepted);
                    } else {
                        accepted.getOutputStream()
                                .write(Frames.frame(
                                        (byte) 'R',
                                        new Writer()
                                                .string("ANN")
                                                .raw(new byte[16])
                                                .strings(List.of())
                                                .string("turborel 0.1.0")
                                                .toByteArray()));
                        InputStream in = accepted.getInputStream();
                        while (in.read() >= 0) {
                            // Read until the client closes.
                        }
                        accepted.close();
                    }
                }
            } catch (IOException | TurborelException ended) {
                // The test closed the server.
            }
        });
        thread.start();
        return thread;
    }

    /**
     * Verifies: [CLIENT Several servers] a round of the hosts refused with 08T02, while the database
     * is opened again, is made again after a wait, so a server that takes the login once its
     * database is open is kept; with {@code connect_timeout=0} no round is made again, the 08T02
     * given; refused past the connect timeout, the 08T02 is given after several rounds
     * ([PROTOCOL Errors and notices]).
     */
    @Test
    void aRoundRefusedForAReopenIsMadeAgain() throws IOException, TurborelException, InterruptedException {
        java.util.concurrent.atomic.AtomicInteger count = new java.util.concurrent.atomic.AtomicInteger();
        Thread serving;
        try (ServerSocket server = new ServerSocket(0, 8, InetAddress.getLoopbackAddress())) {
            String at = "turborel://ann@127.0.0.1:" + server.getLocalPort() + "/?tls_mode=disable";
            serving = reopening(server, 2, count);
            try (Connection c = settings(at + "&connect_timeout=5").connect()) {
                assertEquals("ANN", c.authorization());
            }
            assertEquals(3, count.get(), "two rounds refused, the third kept");
        }
        serving.join();
        try (ServerSocket server = new ServerSocket(0, 8, InetAddress.getLoopbackAddress())) {
            String at = "turborel://ann@127.0.0.1:" + server.getLocalPort() + "/?tls_mode=disable";
            count.set(0);
            serving = reopening(server, Integer.MAX_VALUE, count);
            TurborelException once = assertThrows(
                    TurborelException.class,
                    () -> settings(at + "&connect_timeout=0").connect());
            assertEquals("08T02", once.getSQLState());
            assertEquals(1, count.get(), "no timeout, no round again");
            count.set(0);
            long began = System.nanoTime();
            TurborelException past = assertThrows(
                    TurborelException.class,
                    () -> settings(at + "&connect_timeout=1").connect());
            long tookMillis = (System.nanoTime() - began) / 1_000_000;
            assertEquals("08T02", past.getSQLState());
            assertTrue(count.get() > 1, "rounds made again: " + count.get());
            assertTrue(tookMillis < 1500, "within the timeout: " + tookMillis + " ms");
        }
        serving.join();
    }
}
