package com.turborel.jdbc.internal.settings;

import static com.turborel.jdbc.internal.settings.FailoverTest.readyOnce;
import static com.turborel.jdbc.internal.settings.FailoverTest.settings;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.turborel.jdbc.TurborelException;
import com.turborel.jdbc.internal.codec.FrameHeader;
import com.turborel.jdbc.internal.codec.Frames;
import com.turborel.jdbc.internal.codec.Writer;
import com.turborel.jdbc.internal.session.Connection;
import com.turborel.jdbc.internal.session.Pool;
import com.turborel.jdbc.internal.session.PoolConfig;
import com.turborel.jdbc.internal.session.Pooled;
import com.turborel.jdbc.testing.Ending;
import java.io.DataInputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.List;
import org.junit.jupiter.api.Test;

/** A server that answers it is gone, TBS01 or TBR04, passed for the next host ([CLIENT Several servers]). */
class GoneHostTest {
    /** The SQLCODE of a server gone. */
    private static final int GONE_SQLCODE = -917;

    private static byte[] gone(String sqlstate) throws TurborelException {
        return Frames.frame(
                (byte) 'E',
                new Writer()
                        .bits32(GONE_SQLCODE)
                        .string(sqlstate)
                        .string("gone")
                        .flag(false)
                        .flag(false)
                        .flag(false)
                        .toByteArray());
    }

    private static byte[] ready() throws TurborelException {
        return Frames.frame(
                (byte) 'R',
                new Writer()
                        .string("ANN")
                        .raw(new byte[16])
                        .strings(List.of())
                        .string("turborel 0.1.0")
                        .toByteArray());
    }

    /**
     * A server on loopback that answers one connection with {@code sqlstate} as it logs in, or, if
     * {@code logsIn}, with Ready and then {@code sqlstate} to the first request after the Hello.
     */
    private static Thread answersGone(ServerSocket server, String sqlstate, boolean logsIn) {
        Thread thread = new Thread(() -> {
            try (Socket accepted = server.accept()) {
                DataInputStream in = new DataInputStream(accepted.getInputStream());
                skipFrame(in);
                if (logsIn) {
                    accepted.getOutputStream().write(ready());
                    skipFrame(in);
                }
                accepted.getOutputStream().write(gone(sqlstate));
                Ending.end(accepted);
            } catch (IOException | TurborelException ended) {
                // The client closed, or the test ended the server.
            }
        });
        thread.start();
        return thread;
    }

    private static void skipFrame(DataInputStream in) throws IOException {
        byte[] header = new byte[FrameHeader.BYTES];
        in.readFully(header);
        int length = java.nio.ByteBuffer.wrap(header, 1, Integer.BYTES)
                .order(java.nio.ByteOrder.LITTLE_ENDIAN)
                .getInt();
        in.skipNBytes(length);
    }

    /** Whether {@code server} is connected to within a short wait. */
    private static boolean reached(ServerSocket server) throws IOException {
        server.setSoTimeout(200);
        try (Socket accepted = server.accept()) {
            return accepted.isConnected();
        } catch (SocketTimeoutException none) {
            return false;
        } finally {
            server.setSoTimeout(0);
        }
    }

    /**
     * Verifies: [CLIENT Several servers] a server that answers SQLSTATE TBS01, or TBR04, as it is
     * connected to is passed for the next host, as one gone, and every connection of the same
     * settings after passes it, never sending it anything again on its own.
     */
    @Test
    void aServerGoneAsItIsConnectedToIsPassed() throws IOException, TurborelException, InterruptedException {
        for (String state : List.of("TBS01", "TBR04")) {
            try (ServerSocket first = new ServerSocket(0, 2, InetAddress.getLoopbackAddress());
                    ServerSocket second = new ServerSocket(0, 2, InetAddress.getLoopbackAddress())) {
                Settings settings = settings("turborel://ann@127.0.0.1:" + first.getLocalPort() + ",127.0.0.1:"
                        + second.getLocalPort() + "/?tls_mode=disable");
                Thread gone = answersGone(first, state, false);
                Thread kept = readyOnce(second);
                try (Connection c = settings.connect()) {
                    assertEquals("ANN", c.authorization(), state + ": the next host kept");
                }
                gone.join();
                kept.join();
                Thread next = readyOnce(second);
                try (Connection c = settings.connect()) {
                    assertEquals("ANN", c.authorization());
                }
                next.join();
                assertFalse(reached(first), state + ": the gone server never connected to again");
            }
        }
    }

    /**
     * Verifies: [PROTOCOL Errors and notices] SQLSTATE TBS01 or TBR04, SQLCODE -917, on a
     * connection made is given whole, the connection lost, nothing sent on it again, the statement
     * never retried; [CLIENT Several servers] a pool's next connection passes that server for the
     * next host.
     */
    @Test
    void aServerGoneLaterIsPassedByThePoolsNextConnection()
            throws IOException, TurborelException, InterruptedException {
        for (String state : List.of("TBS01", "TBR04")) {
            try (ServerSocket first = new ServerSocket(0, 2, InetAddress.getLoopbackAddress());
                    ServerSocket second = new ServerSocket(0, 2, InetAddress.getLoopbackAddress())) {
                Settings settings = settings("turborel://ann@127.0.0.1:" + first.getLocalPort() + ",127.0.0.1:"
                        + second.getLocalPort() + "/?tls_mode=disable");
                Pool pool = new Pool(settings::connect, PoolConfig.defaults().withCheck(false));
                Thread gone = answersGone(first, state, true);
                try (Pooled pooled = pool.get()) {
                    Connection c = pooled.connection();
                    TurborelException refused = assertThrows(
                            TurborelException.class, () -> c.statements().query("VALUES 1"));
                    assertEquals(state, refused.getSQLState());
                    assertEquals(GONE_SQLCODE, refused.getErrorCode());
                    assertTrue(c.isLost(), "the connection lost");
                    assertEquals(
                            state,
                            assertThrows(
                                            TurborelException.class,
                                            () -> c.statements().query("VALUES 2"))
                                    .getSQLState(),
                            "nothing sent again");
                }
                gone.join();
                Thread kept = readyOnce(second);
                try (Pooled pooled = pool.get()) {
                    assertEquals(
                            "ANN", pooled.connection().authorization(), state + ": the pool's next, the next host");
                }
                pool.close();
                kept.join();
                assertFalse(reached(first), state + ": the gone server never connected to again");
            }
        }
    }

    /**
     * Verifies: [CLIENT Several servers] a server gone is known by its SQLSTATE alone: a backup's
     * refusal of a write, 25000 of SQLCODE -917, keeps the connection, and the next connection of
     * the same settings goes to that host still.
     */
    @Test
    void aBackupsRefusalLeavesTheHostUsable() throws IOException, TurborelException, InterruptedException {
        try (ServerSocket first = new ServerSocket(0, 2, InetAddress.getLoopbackAddress());
                ServerSocket second = new ServerSocket(0, 2, InetAddress.getLoopbackAddress())) {
            Settings settings = settings("turborel://ann@127.0.0.1:" + first.getLocalPort() + ",127.0.0.1:"
                    + second.getLocalPort() + "/?tls_mode=disable");
            Thread backup = answersGone(first, "25000", true);
            try (Connection c = settings.connect()) {
                TurborelException refused = assertThrows(
                        TurborelException.class, () -> c.statements().query("INSERT INTO T VALUES (1)"));
                assertEquals("25000", refused.getSQLState());
                assertEquals(GONE_SQLCODE, refused.getErrorCode());
                assertFalse(c.isLost(), "the connection kept");
            }
            backup.join();
            assertFalse(settings.isGone(settings.hosts().get(0)), "the host not noted gone");
            Thread again = readyOnce(first);
            try (Connection c = settings.connect()) {
                assertEquals("ANN", c.authorization(), "the same host used again");
            }
            again.join();
            assertFalse(reached(second), "the next host not needed");
        }
    }

    /**
     * Verifies: [CLIENT Several servers] with every host gone, connecting fails with SQLSTATE
     * 08001, saying each was passed, and reaches none of them.
     */
    @Test
    void everyHostGoneConnectsToNone() throws IOException, TurborelException, InterruptedException {
        try (ServerSocket only = new ServerSocket(0, 2, InetAddress.getLoopbackAddress())) {
            Settings settings = settings("turborel://ann@127.0.0.1:" + only.getLocalPort() + "/?tls_mode=disable");
            Thread gone = answersGone(only, "TBS01", false);
            assertEquals(
                    "TBS01",
                    assertThrows(TurborelException.class, settings::connect).getSQLState());
            gone.join();
            TurborelException none = assertThrows(TurborelException.class, settings::connect);
            assertEquals("08001", none.getSQLState());
            assertTrue(String.valueOf(none.getMessage()).contains("gone"), none.getMessage());
            assertFalse(reached(only));
        }
    }
}
