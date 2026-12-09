package com.turborel.jdbc.internal.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.turborel.jdbc.TurborelException;
import com.turborel.jdbc.internal.codec.CancelKey;
import com.turborel.jdbc.internal.transport.Target;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** A late Cancel never cancels another statement ([PROTOCOL Cancel 'Z']). */
class CancelGateTest {
    /**
     * Verifies: [CLIENT Running statements], [PROTOCOL Cancel 'Z'] a Cancel of a statement is claimed only while that statement
     * runs: once it has ended, or another statement of the connection runs, the claim is refused;
     * a Cancel claimed while it ran holds the connection's next request until it is applied, so it
     * finds the session idle, never the next statement; a JDBC statement's cancel finds only the
     * statement it runs; [DESIGN] D25.
     */
    @Test
    void aLateCancelIsRefusedOrWaitedFor() throws InterruptedException {
        CancelGate gate = new CancelGate();
        Object first = new Object();
        Object second = new Object();
        long one = gate.begin(first);
        assertEquals(one, gate.runningOf(first));
        assertEquals(0, gate.runningOf(second));
        assertTrue(gate.claim(one), "claimed as it runs");
        gate.end(one);
        long two = gate.begin(second);
        assertFalse(gate.claim(one), "its statement ended, another runs");
        assertFalse(gate.claim(0));
        assertEquals(0, gate.runningOf(first));
        CountDownLatch sending = new CountDownLatch(1);
        CountDownLatch sent = new CountDownLatch(1);
        Thread next = new Thread(() -> {
            sending.countDown();
            gate.settle();
            sent.countDown();
        });
        next.start();
        assertTrue(sending.await(5, TimeUnit.SECONDS));
        assertFalse(sent.await(100, TimeUnit.MILLISECONDS), "the next request held while the Cancel is in flight");
        gate.release();
        assertTrue(sent.await(5, TimeUnit.SECONDS), "sent once it is applied");
        next.join();
        gate.end(two);
        assertTrue(gate.claim(CancelGate.ANY), "a program's own Cancel, as nothing runs");
        gate.release();
        gate.settle();
    }

    /**
     * Verifies: [CLIENT Running statements], [PROTOCOL Cancel 'Z'] a Canceller's cancel of a generation sends Cancel while that
     * generation runs, and none once it has ended, no connection made; [DESIGN] D25.
     */
    @Test
    void aCancelOfAGenerationIsSentWhileItRunsAlone() throws IOException, TurborelException, InterruptedException {
        ServerSocket server = new ServerSocket(0, 4, InetAddress.getLoopbackAddress());
        AtomicInteger cancels = new AtomicInteger();
        Thread thread = new Thread(() -> {
            try {
                while (true) {
                    try (Socket accepted = server.accept()) {
                        cancels.incrementAndGet();
                        accepted.getInputStream().readNBytes(CancelKey.BYTES + 5);
                    }
                }
            } catch (IOException ended) {
                // The test closed the server.
            }
        });
        thread.start();
        try {
            CancelGate gate = new CancelGate();
            Canceller canceller = new Canceller(
                    new Target.Tcp(new InetSocketAddress(server.getInetAddress(), server.getLocalPort())),
                    CancelKey.of(new byte[CancelKey.BYTES]),
                    gate);
            Object owner = new Object();
            long running = gate.begin(owner);
            assertTrue(canceller.cancelIf(running));
            gate.end(running);
            assertFalse(canceller.cancelIf(running), "ended: no Cancel sent");
        } finally {
            server.close();
            thread.join();
        }
        assertEquals(1, cancels.get());
    }
}
