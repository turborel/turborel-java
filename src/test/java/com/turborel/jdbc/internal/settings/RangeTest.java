package com.turborel.jdbc.internal.settings;

import static com.turborel.jdbc.internal.settings.FailoverTest.readyOnce;
import static com.turborel.jdbc.internal.settings.FailoverTest.reopening;
import static com.turborel.jdbc.internal.settings.FailoverTest.settings;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.turborel.jdbc.TurborelException;
import com.turborel.jdbc.internal.codec.Attribute;
import com.turborel.jdbc.internal.codec.Frames;
import com.turborel.jdbc.internal.codec.Writer;
import com.turborel.jdbc.internal.session.Capability;
import com.turborel.jdbc.internal.session.Connection;
import com.turborel.jdbc.internal.session.Offer;
import com.turborel.jdbc.testing.Ending;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** The capability and setting {@code range}, and a connection sent on to a range's writer ([CLIENT Several servers]). */
class RangeTest {

    /** An Error of {@code sqlstate} and {@code message}, its detail, tag 8, {@code detail} if any. */
    private static byte[] refusal(String sqlstate, @Nullable String detail, String message) throws TurborelException {
        Writer w = new Writer()
                .bits32(-919)
                .string(sqlstate)
                .string(message)
                .flag(false)
                .flag(false)
                .flag(false);
        if (detail != null) {
            w.u8(8).string(detail);
        }
        return Frames.frame((byte) 'E', w.toByteArray());
    }

    /** A server on loopback that answers every connection with {@code sqlstate} and {@code detail}, {@code count} counting them. */
    private static Thread refusing(ServerSocket server, String sqlstate, @Nullable String detail, AtomicInteger count) {
        return refusing(server, sqlstate, detail, "refused", count);
    }

    /** As {@link #refusing(ServerSocket, String, String, AtomicInteger)}, of {@code message}. */
    private static Thread refusing(
            ServerSocket server, String sqlstate, @Nullable String detail, String message, AtomicInteger count) {
        Thread thread = new Thread(() -> {
            try {
                while (true) {
                    try (Socket accepted = server.accept()) {
                        count.incrementAndGet();
                        accepted.getOutputStream().write(refusal(sqlstate, detail, message));
                        Ending.end(accepted);
                    }
                }
            } catch (IOException | TurborelException ended) {
                // The test closed the server.
            }
        });
        thread.start();
        return thread;
    }

    private static String at(ServerSocket server) {
        return "127.0.0.1:" + server.getLocalPort();
    }

    /** Whether {@code server} is connected to within a short wait. */
    private static boolean reached(ServerSocket server) throws IOException {
        server.setSoTimeout(200);
        try (Socket accepted = server.accept()) {
            return accepted.isConnected();
        } catch (SocketTimeoutException none) {
            return false;
        }
    }

    private static Settings ofUri(String query, Map<String, String> environment) throws TurborelException {
        return Settings.resolveIn(Options.fromUri("turborel://ann@h/" + query), name -> environment.get(name));
    }

    /**
     * Verifies: [PROTOCOL Capabilities] every Hello asks for {@code range}, whether or not the
     * settings name a range; [CLIENT Where settings come from] the setting {@code range} is sent as
     * Hello's attribute {@code range}, its decimal value, in place of any attribute of that name;
     * none named, no attribute.
     */
    @Test
    void everyHelloAsksForRange() throws TurborelException {
        assertTrue(Capability.ALL.contains(Capability.RANGE));
        Offer plain = Failover.offer(ofUri("", Map.of()));
        assertTrue(plain.capabilities().contains(Capability.RANGE), "asked with no range named");
        assertTrue(plain.attributes().stream().noneMatch(a -> a.name().equals("range")));
        Offer ranged = Failover.offer(ofUri("?range=3", Map.of()));
        assertTrue(ranged.capabilities().contains(Capability.RANGE));
        assertEquals(List.of(new Attribute("range", "3")), ranged.attributes());
        Offer replaced = Offer.none().attribute("range", "9").range(2);
        assertEquals(List.of(Capability.RANGE), replaced.capabilities());
        assertEquals(List.of(new Attribute("range", "2")), replaced.attributes(), "in place of the one named before");
        assertEquals(
                List.of(new Attribute("range", "18446744073709551615")),
                Offer.none().range(-1L).attributes());
    }

    /**
     * Verifies: [CLIENT Where settings come from] the setting {@code range}, of a URI, the program
     * or TURBOREL_RANGE, the URI's over the environment's, is a whole number from 1; none named is
     * none; one that is not, 0, x, -1 or past 64 bits, is refused with SQLSTATE 08001.
     */
    @Test
    void theSettingRangeIsAWholeNumberFromOne() throws TurborelException {
        assertEquals(2L, ofUri("?range=2", Map.of()).range());
        assertEquals(3L, ofUri("", Map.of("TURBOREL_RANGE", "3")).range());
        assertEquals(2L, ofUri("?range=2", Map.of("TURBOREL_RANGE", "3")).range(), "the URI's first");
        assertNull(ofUri("", Map.of()).range());
        for (String wrong : List.of("0", "x", "-1", "18446744073709551616")) {
            assertEquals(
                    "08001",
                    assertThrows(TurborelException.class, () -> ofUri("?range=" + wrong, Map.of()))
                            .getSQLState(),
                    wrong);
        }
    }

    /**
     * Verifies: [CLIENT Several servers] an 08T03's detail names the node it sends the connection
     * on to, a host and a port, an IPv6 address in brackets; one of no port, or an empty host, is
     * none; decided by the SQLSTATE 08T03 alone.
     */
    @Test
    void anAddressIsAHostAndAPort() {
        assertEquals(new Host.Tcp("w1", 7422), Failover.hostOf("w1:7422"));
        assertEquals(new Host.Tcp("::1", 7500), Failover.hostOf("[::1]:7500"));
        assertNull(Failover.hostOf("w1"));
        assertNull(Failover.hostOf(":7422"));
        assertNull(Failover.hostOf("w1:port"));
        assertNull(Failover.hostOf("w1:70000"));
        assertNull(Failover.hostOf("w1:-1"));
        assertNull(Failover.hostOf("[]:7422"), "an empty host in brackets");
        assertEquals(new Host.Tcp("[::1", 7500), Failover.hostOf("[::1:7500"), "a bracket not closed, as written");
        assertEquals(new Host.Tcp("w1]", 7500), Failover.hostOf("w1]:7500"));
        TurborelException elsewhere = new TurborelException(
                -919,
                "08T03",
                "sent on",
                new TurborelException.Details(null, null, false, Map.of("DETAIL", "w1:7422")));
        assertEquals(new Host.Tcp("w1", 7422), Failover.sentOn(elsewhere));
        TurborelException other = new TurborelException(
                -919,
                "08004",
                "rejected",
                new TurborelException.Details(null, null, false, Map.of("DETAIL", "w1:7422")));
        assertNull(Failover.sentOn(other), "another SQLSTATE sends nothing on");
        assertNull(Failover.sentOn(new TurborelException(-919, "08T03", "no detail")));
    }

    /**
     * Verifies: [CLIENT Several servers] a refusal of 08T03 naming the node that writes the range is
     * followed at once, that node connected to and kept; as far as three times in a row, a fourth
     * 08T03 a refusal like any other, the node it names never reached, the next host of the
     * settings tried; an 08T03 with no detail, or an address of no port, is not followed.
     */
    @Test
    void anElsewhereIsFollowedThreeTimes() throws IOException, TurborelException, InterruptedException {
        List<Thread> threads = new ArrayList<>();
        try (ServerSocket first = new ServerSocket(0, 8, InetAddress.getLoopbackAddress());
                ServerSocket writer = new ServerSocket(0, 8, InetAddress.getLoopbackAddress())) {
            AtomicInteger sent = new AtomicInteger();
            threads.add(refusing(first, "08T03", at(writer), sent));
            threads.add(readyOnce(writer));
            try (Connection c = settings("turborel://ann@" + at(first) + "/?tls_mode=disable")
                    .connect()) {
                assertEquals("ANN", c.authorization(), "the writer kept");
            }
            assertEquals(1, sent.get());
        }
        try (ServerSocket a = new ServerSocket(0, 8, InetAddress.getLoopbackAddress());
                ServerSocket b = new ServerSocket(0, 8, InetAddress.getLoopbackAddress());
                ServerSocket c = new ServerSocket(0, 8, InetAddress.getLoopbackAddress());
                ServerSocket d = new ServerSocket(0, 8, InetAddress.getLoopbackAddress());
                ServerSocket e = new ServerSocket(0, 8, InetAddress.getLoopbackAddress());
                ServerSocket next = new ServerSocket(0, 8, InetAddress.getLoopbackAddress())) {
            AtomicInteger hops = new AtomicInteger();
            threads.add(refusing(a, "08T03", at(b), hops));
            threads.add(refusing(b, "08T03", at(c), hops));
            threads.add(refusing(c, "08T03", at(d), hops));
            threads.add(refusing(d, "08T03", at(e), hops));
            threads.add(readyOnce(next));
            try (Connection kept = settings("turborel://ann@" + at(a) + "," + at(next) + "/?tls_mode=disable")
                    .connect()) {
                assertEquals("ANN", kept.authorization(), "the next host of the settings");
            }
            assertEquals(4, hops.get(), "the first refusal and three followed");
            assertFalse(reached(e), "a fourth 08T03 not followed");
        }
        for (String detail : new String[] {null, "127.0.0.1"}) {
            try (ServerSocket a = new ServerSocket(0, 8, InetAddress.getLoopbackAddress());
                    ServerSocket next = new ServerSocket(0, 8, InetAddress.getLoopbackAddress())) {
                AtomicInteger once = new AtomicInteger();
                threads.add(refusing(a, "08T03", detail, once));
                threads.add(readyOnce(next));
                try (Connection kept = settings("turborel://ann@" + at(a) + "," + at(next) + "/?tls_mode=disable")
                        .connect()) {
                    assertEquals("ANN", kept.authorization(), detail + ": not followed, the next host");
                }
                assertEquals(1, once.get());
            }
        }
        for (Thread each : threads) {
            each.join();
        }
    }

    /**
     * Verifies: [CLIENT Several servers] settings of local hosts alone that name a range still make
     * the TLS the mode asks, as the node the range sends the connection on to is reached over TCP;
     * a socket no server listens at is passed, none kept.
     */
    @Test
    void aRangeOfLocalHostsMakesTls() throws TurborelException {
        Settings local = settings("turborel://ann@%2Fnowhere%2Fturborel.sock/?tls_mode=disable&range=2");
        assertTrue(local.hosts().get(0) instanceof Host.Local);
        assertThrows(TurborelException.class, local::connect);
    }

    /**
     * Verifies: [CLIENT Several servers] a refusal of 08T05, a node of several ranges with no
     * default range and a connection naming no range and no database, passes to the next host as
     * any refusal does; one host alone gives it as the server told it, its message naming the
     * ranges the node serves; 08T04, which no server sends now, is a refusal like any other, tried
     * again in each round another host's 08T02 makes (Turborel's RULES.md D3619).
     */
    @Test
    void aNodeOfSeveralRangesIsARefusalLikeAnyOther() throws IOException, TurborelException, InterruptedException {
        String named = "a node of several ranges and no default range serves ranges 1, 2: name one, or RANGE_n";
        AtomicInteger several = new AtomicInteger();
        AtomicInteger old = new AtomicInteger();
        AtomicInteger reopens = new AtomicInteger();
        List<Thread> threads = new ArrayList<>();
        try (ServerSocket ranges = new ServerSocket(0, 8, InetAddress.getLoopbackAddress());
                ServerSocket next = new ServerSocket(0, 8, InetAddress.getLoopbackAddress())) {
            threads.add(refusing(ranges, "08T05", null, named, several));
            threads.add(readyOnce(next));
            try (Connection c = settings("turborel://ann@" + at(ranges) + "," + at(next) + "/?tls_mode=disable")
                    .connect()) {
                assertEquals("ANN", c.authorization(), "the next host");
            }
            TurborelException alone = assertThrows(
                    TurborelException.class,
                    () -> settings("turborel://ann@" + at(ranges) + "/?tls_mode=disable")
                            .connect());
            assertEquals("08T05", alone.getSQLState(), "as the server told it");
            assertEquals(named, alone.getMessage());
        }
        try (ServerSocket refused = new ServerSocket(0, 8, InetAddress.getLoopbackAddress());
                ServerSocket opening = new ServerSocket(0, 8, InetAddress.getLoopbackAddress())) {
            threads.add(refusing(refused, "08T04", null, old));
            threads.add(reopening(opening, 2, reopens));
            try (Connection c = settings("turborel://ann@" + at(refused) + "," + at(opening)
                            + "/?tls_mode=disable&connect_timeout=5")
                    .connect()) {
                assertEquals("ANN", c.authorization());
            }
            assertEquals(3, reopens.get());
            assertEquals(3, old.get(), "08T04 tried in each round, no special case");
        }
        for (Thread each : threads) {
            each.join();
        }
    }
}
