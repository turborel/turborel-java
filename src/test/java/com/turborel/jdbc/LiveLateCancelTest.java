package com.turborel.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.turborel.jdbc.testing.LiveServer;
import java.io.IOException;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** A late Cancel never cancels another statement ([PROTOCOL Cancel 'Z']). */
@EnabledIfEnvironmentVariable(named = LiveServer.VARIABLE, matches = ".+")
class LiveLateCancelTest {
    /** How long the callers run. */
    private static final long RUN_MILLIS = 10_000;

    /** The TB920 of a statement cancelled. */
    private static final String CANCELLED = "TB920";

    /** A count of the rows of three lists of 50 numbers joined, 125,000 rows, a few milliseconds' work. */
    private static final String WORK = work();

    private static String work() {
        StringBuilder list = new StringBuilder("(VALUES ");
        for (int i = 1; i <= 50; i++) {
            list.append(i == 1 ? "" : ", ").append(i);
        }
        list.append(")");
        return "SELECT COUNT(*) FROM " + list + " AS A(X), " + list + " AS B(Y), " + list + " AS C(Z)";
    }

    /** Callers sharing a pool of connections until a deadline, and what befell those that cancel nothing. */
    private static final class Callers {
        private final BlockingQueue<Connection> pool;
        private final ScheduledExecutorService late = Executors.newScheduledThreadPool(2);
        private final long until = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(RUN_MILLIS);
        private final AtomicInteger innocent = new AtomicInteger();
        private final AtomicInteger hit = new AtomicInteger();
        private final AtomicInteger failed = new AtomicInteger();
        private final AtomicReference<@Nullable String> first = new AtomicReference<>();
        private final java.util.Queue<ScheduledFuture<?>> cancels = new java.util.concurrent.ConcurrentLinkedQueue<>();

        Callers(BlockingQueue<Connection> pool) {
            this.pool = pool;
        }

        /** Runs statements until the deadline, cancelling each late if {@code cancels}. */
        void call(boolean cancels) {
            while (System.nanoTime() < until) {
                try {
                    Connection c = pool.take();
                    try {
                        if (cancels) {
                            cancelledLate(c);
                        } else {
                            innocent(c);
                        }
                    } finally {
                        pool.put(c);
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (SQLException unmade) {
                    failed.incrementAndGet();
                }
            }
        }

        /** A statement run, then cancelled within 3 ms after it ended, its connection handed on. */
        private void cancelledLate(Connection c) throws SQLException {
            Statement s = c.createStatement();
            try (ResultSet rs = s.executeQuery(WORK)) {
                rs.next();
            } catch (SQLException cancelled) {
                // Its own statement cancelled.
            }
            cancels.add(late.schedule(
                    () -> {
                        try {
                            s.cancel();
                        } catch (SQLException ended) {
                            // Its connection was closed meanwhile.
                        }
                    },
                    ThreadLocalRandom.current().nextLong(3_000),
                    TimeUnit.MICROSECONDS));
        }

        /** A statement of a caller that cancels nothing. */
        private void innocent(Connection c) {
            try (Statement s = c.createStatement();
                    ResultSet rs = s.executeQuery(WORK)) {
                rs.next();
                innocent.incrementAndGet();
            } catch (SQLException f) {
                (CANCELLED.equals(f.getSQLState()) ? hit : failed).incrementAndGet();
                first.compareAndSet(null, f.getSQLState() + " " + f.getMessage());
            }
        }
    }

    /**
     * Verifies: [CLIENT Running statements], [PROTOCOL Cancel 'Z'] two connections shared by callers, half of whom cancel their
     * statement late, at random within 3 ms after it ended, its connection gone to another caller,
     * as a timeout firing as its statement ends does, and half of whom cancel nothing: no statement
     * of a caller that cancels nothing ever fails with TB920, as a Cancel is sent only while the
     * statement it meant runs, and the connection sends nothing more until it is applied ([DESIGN]
     * D25).
     */
    @Test
    void noInnocentStatementIsCancelled()
            throws SQLException, IOException, InterruptedException, java.util.concurrent.ExecutionException {
        BlockingQueue<Connection> pool = new ArrayBlockingQueue<>(2);
        pool.add(LiveJdbc.connect());
        pool.add(LiveJdbc.connect());
        Callers callers = new Callers(pool);
        List<Thread> threads = new ArrayList<>();
        for (int i = 0; i < 8; i++) {
            boolean cancels = i % 2 == 0;
            Thread caller = new Thread(() -> callers.call(cancels));
            threads.add(caller);
            caller.start();
        }
        for (Thread caller : threads) {
            caller.join();
        }
        callers.late.shutdown();
        assertTrue(callers.late.awaitTermination(30, TimeUnit.SECONDS));
        for (ScheduledFuture<?> each : callers.cancels) {
            each.get();
        }
        for (Connection c : pool) {
            c.close();
        }
        assertEquals(0, callers.hit.get(), "innocent statements cancelled, of " + callers.innocent.get());
        assertEquals(0, callers.failed.get(), String.valueOf(callers.first.get()));
        assertTrue(callers.innocent.get() > 100, "innocent statements run: " + callers.innocent.get());
    }
}
