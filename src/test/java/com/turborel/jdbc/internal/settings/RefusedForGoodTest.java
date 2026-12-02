package com.turborel.jdbc.internal.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.turborel.jdbc.TurborelException;
import com.turborel.jdbc.internal.codec.FrameHeader;
import com.turborel.jdbc.internal.codec.Frames;
import com.turborel.jdbc.internal.codec.Writer;
import com.turborel.jdbc.internal.session.Pool;
import com.turborel.jdbc.internal.session.PoolConfig;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A connection refused for good, SQLSTATE 08T01, against servers on loopback: the server's failure
 * given as it sent it, never tried again, and no other server tried after it, whether the Error
 * comes before the server reads Hello or in reply to it.
 */
class RefusedForGoodTest {
    /** The message the refusing server sends, which the failure gives exactly. */
    private static final String HELD = "the database is held: the account is suspended, call support";

    /** How long the refusing server waits for the client to close; a test that passes ends well within it. */
    private static final int CLOSE_WAIT_MILLIS = 10_000;

    /** How long a listener is asked for a connection the client may have made and it has not taken. */
    private static final int QUEUED_WAIT_MILLIS = 100;

    /** The Error of a refusal for good, as sent before login: no rule, no position, no tail. */
    private static byte[] refusal() throws TurborelException {
        Writer body = new Writer()
                .bits32(-919)
                .string("08T01")
                .string(HELD)
                .flag(false)
                .flag(false)
                .flag(false);
        return Frames.frame((byte) 'E', body.toByteArray());
    }

    private static ServerSocket listener() throws IOException {
        return new ServerSocket(0, 2, InetAddress.getLoopbackAddress());
    }

    /**
     * A server that takes one connection, reads its Hello first if asked, sends the refusal, then
     * reads until the client closes.
     */
    private static Thread refusing(ServerSocket server, boolean afterHello) {
        Thread thread = new Thread(() -> {
            try (Socket accepted = server.accept()) {
                accepted.setSoTimeout(CLOSE_WAIT_MILLIS);
                InputStream in = accepted.getInputStream();
                if (afterHello) {
                    byte[] head = in.readNBytes(FrameHeader.BYTES);
                    in.readNBytes(FrameHeader.decode(head, FrameHeader.MAX_BODY).length());
                }
                accepted.getOutputStream().write(refusal());
                while (in.read() >= 0) {
                    // Read until the client closes.
                }
            } catch (IOException | TurborelException ended) {
                // The client closed, or the wait for it ran out.
            }
        });
        thread.start();
        return thread;
    }

    /**
     * Whether a connection the client made waits on {@code server}, not taken: one the client made
     * is queued before its connect returns, so none there means none was made.
     */
    private static boolean queued(ServerSocket server) throws IOException {
        server.setSoTimeout(QUEUED_WAIT_MILLIS);
        try {
            server.accept().close();
            return true;
        } catch (SocketTimeoutException none) {
            return false;
        }
    }

    private static Settings settings(ServerSocket first, ServerSocket second) throws TurborelException {
        String uri = "turborel://ann@127.0.0.1:" + first.getLocalPort() + ",127.0.0.1:" + second.getLocalPort()
                + "/?tls_mode=disable";
        return Settings.resolveIn(Options.fromUri(uri), name -> null);
    }

    private static void refusedAsSent(TurborelException failure) {
        assertEquals("08T01", failure.getSQLState());
        assertEquals(-919, failure.getErrorCode());
        assertEquals(HELD, failure.getMessage());
    }

    /**
     * Verifies: [CLIENT Several servers] a server's refusal for good (SQLSTATE 08T01), sent
     * before it reads Hello or in reply to it, is the failure given, its message exactly the
     * server's; the server is connected to once, and the next server named is not tried.
     */
    @Test
    void aRefusalForGoodIsNeitherRetriedNorFailedOver() throws IOException, TurborelException, InterruptedException {
        for (boolean afterHello : List.of(false, true)) {
            try (ServerSocket held = listener();
                    ServerSocket next = listener()) {
                Thread thread = refusing(held, afterHello);
                Settings settings = settings(held, next);
                refusedAsSent(assertThrows(TurborelException.class, settings::connect));
                thread.join();
                assertFalse(queued(held), "the refusing server was connected to once");
                assertFalse(queued(next), "the next server was not tried");
            }
        }
    }

    /**
     * Verifies: [CLIENT Pools] a pool's get, its connection refused for good (SQLSTATE 08T01),
     * fails with the server's failure after one attempt, no connection left made.
     */
    @Test
    void aPoolsGetIsRefusedAfterOneAttempt() throws IOException, TurborelException, InterruptedException {
        try (ServerSocket held = listener();
                ServerSocket next = listener()) {
            Thread thread = refusing(held, false);
            Pool pool = new Pool(settings(held, next)::connect, PoolConfig.defaults());
            refusedAsSent(assertThrows(TurborelException.class, pool::get));
            thread.join();
            assertFalse(queued(held), "the refusing server was connected to once");
            assertFalse(queued(next), "the next server was not tried");
            assertEquals(new Pool.Counts(0, 0), pool.counts());
        }
    }
}
