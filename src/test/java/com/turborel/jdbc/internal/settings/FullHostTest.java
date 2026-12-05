package com.turborel.jdbc.internal.settings;

import static com.turborel.jdbc.internal.settings.FailoverTest.reopening;
import static com.turborel.jdbc.internal.settings.FailoverTest.settings;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.turborel.jdbc.TurborelException;
import com.turborel.jdbc.internal.codec.Frames;
import com.turborel.jdbc.internal.codec.Writer;
import com.turborel.jdbc.internal.session.Connection;
import com.turborel.jdbc.testing.Ending;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** A login refused while the database waits for room under STORAGE.MAX_BYTES ([CLIENT Several servers]). */
class FullHostTest {
    /** A server on loopback that refuses every login with 53100, {@code count} counting them. */
    private static Thread full(ServerSocket server, AtomicInteger count) {
        Thread thread = new Thread(() -> {
            try {
                while (true) {
                    try (Socket accepted = server.accept()) {
                        count.incrementAndGet();
                        accepted.getOutputStream()
                                .write(Frames.frame(
                                        (byte) 'E',
                                        new Writer()
                                                .bits32(-904)
                                                .string("53100")
                                                .string("the database waits for room under STORAGE.MAX_BYTES")
                                                .flag(false)
                                                .flag(false)
                                                .flag(false)
                                                .toByteArray()));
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

    /**
     * Verifies: [CLIENT Several servers] a login refused with SQLSTATE 53100, the database waiting
     * for room under its STORAGE.MAX_BYTES, passes to the next host, and no later round tries that
     * host again, though another host's 08T02 makes rounds again; one host alone gives the 53100
     * whole, tried once.
     */
    @Test
    void aFullDatabaseIsPassedAndNotTriedAgain() throws IOException, TurborelException, InterruptedException {
        AtomicInteger fullTries = new AtomicInteger();
        AtomicInteger reopenTries = new AtomicInteger();
        Thread first;
        Thread second;
        try (ServerSocket waiting = new ServerSocket(0, 8, InetAddress.getLoopbackAddress());
                ServerSocket opening = new ServerSocket(0, 8, InetAddress.getLoopbackAddress())) {
            first = full(waiting, fullTries);
            second = reopening(opening, 2, reopenTries);
            String hosts = "127.0.0.1:" + waiting.getLocalPort() + ",127.0.0.1:" + opening.getLocalPort();
            try (Connection c = settings("turborel://ann@" + hosts + "/?tls_mode=disable&connect_timeout=5")
                    .connect()) {
                assertEquals("ANN", c.authorization(), "the next host kept");
            }
            assertEquals(3, reopenTries.get(), "three rounds of the second host");
            assertEquals(1, fullTries.get(), "the full host tried in the first round alone");
            fullTries.set(0);
            TurborelException alone = assertThrows(
                    TurborelException.class,
                    () -> settings("turborel://ann@127.0.0.1:" + waiting.getLocalPort()
                                    + "/?tls_mode=disable&connect_timeout=5")
                            .connect());
            assertEquals("53100", alone.getSQLState(), "given whole");
            assertEquals(1, fullTries.get());
        }
        first.join();
        second.join();
    }
}
