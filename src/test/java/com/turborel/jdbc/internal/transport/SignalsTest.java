package com.turborel.jdbc.internal.transport;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.turborel.jdbc.TurborelException;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.StandardProtocolFamily;
import java.net.UnixDomainSocketAddress;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;

/**
 * Waits a signal interrupts ([CLIENT Timeouts]): signals sent to the process all through a wait,
 * each with a handler, so a system call of a thread it lands on returns EINTR.
 */
@DisabledOnOs(value = OS.WINDOWS, disabledReason = "signals and EINTR are POSIX's")
class SignalsTest {
    /** The bound of each wait. */
    private static final Duration BOUND = Duration.ofSeconds(1);

    /** The signals handled. */
    private static final AtomicInteger HANDLED = new AtomicInteger();

    /** Handles SIGWINCH, by default ignored, so it interrupts the system call of the thread it lands on. */
    @BeforeAll
    static void handleWinch() throws ReflectiveOperationException {
        Class<?> signal = Class.forName("sun.misc.Signal");
        Class<?> handler = Class.forName("sun.misc.SignalHandler");
        Object counting =
                Proxy.newProxyInstance(handler.getClassLoader(), new Class<?>[] {handler}, (proxy, method, args) -> {
                    if (method.getName().equals("handle")) {
                        HANDLED.incrementAndGet();
                    }
                    return method.getName().equals("hashCode") ? Integer.valueOf(0) : null;
                });
        try {
            signal.getMethod("handle", signal, handler)
                    .invoke(null, signal.getConstructor(String.class).newInstance("WINCH"), counting);
        } catch (InvocationTargetException refused) {
            throw new IllegalStateException(refused.getCause());
        }
    }

    /**
     * Runs {@code wait}, signalling the process every few milliseconds all through it: the wait,
     * bounded by {@link #BOUND}, fails in time, neither early, as if a signal were a failure, nor
     * late, as if each signal began the whole bound again.
     */
    private static void signalledThrough(Duplex duplex) throws IOException, InterruptedException, TurborelException {
        duplex.bound(BOUND);
        long pid = ProcessHandle.current().pid();
        Process sender =
                new ProcessBuilder("sh", "-c", "while :; do kill -WINCH " + pid + "; sleep 0.01; done").start();
        int before = HANDLED.get();
        long began = System.nanoTime();
        try {
            assertThrows(IOException.class, () -> duplex.input().read());
        } finally {
            sender.destroy();
            sender.waitFor();
        }
        Duration took = Duration.ofNanos(System.nanoTime() - began);
        assertTrue(HANDLED.get() - before > 10, "signals handled while it waited: " + (HANDLED.get() - before));
        assertTrue(took.compareTo(BOUND.minusMillis(50)) >= 0, "not early: " + took);
        assertTrue(
                took.compareTo(BOUND.multipliedBy(3).dividedBy(2)) < 0,
                "the time left, not the whole bound again: " + took);
    }

    /**
     * Verifies: [CLIENT Timeouts] a wait of a TCP connection a signal interrupts (EINTR) is made
     * again with the time left of its bound, measured from a monotonic clock, never the whole bound
     * again, and is no failure of the connection: the JDK's socket polls again so.
     */
    @Test
    void aTcpWaitSignalledEndsInTime() throws IOException, InterruptedException, TurborelException {
        try (ServerSocket server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            Opened opened =
                    new Target.Tcp(new InetSocketAddress(server.getInetAddress(), server.getLocalPort())).opened(BOUND);
            try (Socket accepted = server.accept()) {
                signalledThrough(opened.duplex());
                assertTrue(accepted.isConnected());
            } finally {
                opened.duplex().close();
            }
        }
    }

    /**
     * Verifies: [CLIENT Timeouts] a wait of a Unix socket a signal interrupts (EINTR) is made again
     * with the time left of its bound, never the whole bound again: the JDK's selector polls again
     * so.
     */
    @Test
    void aUnixSocketWaitSignalledEndsInTime() throws IOException, InterruptedException, TurborelException {
        Path dir = Files.createTempDirectory(Path.of("/tmp"), "tj");
        Path path = dir.resolve("s");
        try (ServerSocketChannel server = ServerSocketChannel.open(StandardProtocolFamily.UNIX)) {
            server.bind(UnixDomainSocketAddress.of(path));
            Opened opened = new Target.Local(path).opened(BOUND);
            try (SocketChannel accepted = server.accept()) {
                signalledThrough(opened.duplex());
                assertTrue(accepted.isConnected());
            } finally {
                opened.duplex().close();
            }
        } finally {
            Files.deleteIfExists(path);
            Files.deleteIfExists(dir);
        }
    }
}
