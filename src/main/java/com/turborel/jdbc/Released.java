package com.turborel.jdbc;

import com.turborel.jdbc.internal.session.Statement;
import com.turborel.jdbc.internal.session.Statements;
import java.lang.ref.Cleaner;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * The statements a connection prepared on the server for the program, released as the program
 * lets go of them ([CLIENT Prepared statements], RULES.md D24): at {@code close}, as JDBC asks,
 * and of a JDBC statement the program dropped without closing, once the collector finds it
 * unreachable, so a connection never comes to hold SERVER.MAX_STATEMENTS of them (SQLSTATE TB918)
 * by ordinary use. A {@link Cleaner}, of a daemon thread named {@value #THREAD}, notes the server
 * statements of each unreachable JDBC statement, which its connection holds weakly so the
 * collector can find it; the connection deallocates them on its own thread before it next
 * prepares, executes or queries, as it is not to be used by two threads at once.
 */
final class Released {
    /** The cleaner's thread's name. */
    static final String THREAD = "turborel-jdbc-released";

    private static final Cleaner CLEANER = Cleaner.create(run -> {
        Thread thread = new Thread(run, THREAD);
        thread.setDaemon(true);
        return thread;
    });

    /** The server statements of JDBC statements found unreachable, to be deallocated. */
    private final Queue<Statement> pending = new ConcurrentLinkedQueue<>();

    /** What one JDBC statement holds on the server, released when it is closed or found unreachable. */
    final class Held implements Runnable {
        private final Set<Statement> statements = ConcurrentHashMap.newKeySet();
        private final Cleaner.Cleanable cleanable;

        /** What {@code owner} holds, noted for release once it is unreachable. */
        Held(Object owner) {
            cleanable = CLEANER.register(owner, this);
        }

        /** Notes {@code statement} held. */
        void add(Statement statement) {
            statements.add(statement);
        }

        /** Notes {@code statement} released, as it was deallocated. */
        void remove(Statement statement) {
            statements.remove(statement);
        }

        /** Notes {@code statement} for its connection to deallocate before it next prepares, executes or queries. */
        void release(Statement statement) {
            statements.remove(statement);
            pending.add(statement);
        }

        /** Notes each statement still held for its connection to deallocate. */
        @Override
        public void run() {
            pending.addAll(statements);
            statements.clear();
        }

        /** As the owner closes: what it still holds noted for release, the cleaner's registration ended. */
        void close() {
            cleanable.clean();
        }
    }

    /** What {@code owner}, a JDBC statement, holds on the server. */
    Held held(Object owner) {
        return new Held(owner);
    }

    /**
     * Deallocates each statement noted for release, its cursor closed first if one is open, as a
     * result set dropped unread leaves it. A cursor not open, or a statement the session forgot
     * already, by a reset, or of a connection lost, is no failure of what the connection then runs.
     */
    void drain(Statements statements) {
        for (Statement each = pending.poll(); each != null; each = pending.poll()) {
            try {
                statements.closeCursor(each);
            } catch (TurborelException notOpen) {
                // Its cursor was closed, or ended with its transaction.
            }
            try {
                statements.deallocate(each);
            } catch (TurborelException forgotten) {
                // Nothing the program asked for failed: the server has no such statement now.
            }
        }
    }

    /** How many statements are noted for release, not yet deallocated. */
    int pending() {
        return pending.size();
    }
}
