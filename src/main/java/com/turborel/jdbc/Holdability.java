package com.turborel.jdbc;

import com.turborel.jdbc.internal.session.Connection;
import java.sql.SQLException;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Result sets closed at commit, CLOSE_CURSORS_AT_COMMIT ([DESIGN] D2, RULES.md D22): each result
 * set a cursor on the server is still open under is closed, its cursor's Close sent, as its
 * transaction ends. The server keeps such a cursor open past a COMMIT or ROLLBACK, so the next
 * Execute of its statement would fail with 24000 until a Close (turborel#119). {@code commit},
 * {@code rollback} and {@code setAutoCommit(true)} close them before the transaction ends; a
 * transaction ended otherwise, by COMMIT or ROLLBACK run as SQL or a rollback of class 40, closes
 * them as the driver learns it, a Close of a cursor the server already ended (24000) being no
 * failure. Rows held whole stay readable.
 */
final class Holdability {
    /** Invalid cursor state: a cursor not open. */
    private static final String CURSOR_STATE = "24000";

    private Holdability() {}

    /** Closes {@code held} if a cursor on the server is still open under it, a 24000 of its Close no failure. */
    static void closeHeld(@Nullable JdbcResultSet held) throws SQLException {
        if (held == null || !held.holdsCursor()) {
            return;
        }
        try {
            held.close();
        } catch (SQLException failure) {
            if (!CURSOR_STATE.equals(failure.getSQLState())) {
                throw failure;
            }
        }
    }

    /** Closes the result set of each of {@code statements} a server cursor is open under. */
    static void ended(List<JdbcStatement> statements) throws SQLException {
        for (JdbcStatement each : List.copyOf(statements)) {
            each.transactionEnded();
        }
    }

    /** As {@link #ended}, if {@code session} has no transaction active after a statement. */
    static void checked(Connection session, List<JdbcStatement> statements) throws SQLException {
        if (!session.isLost() && !session.inTransaction()) {
            ended(statements);
        }
    }

    /** As {@link #checked}, after a statement's {@code failure}, any failure of the closing suppressed on it. */
    static void checkedAfter(Connection session, List<JdbcStatement> statements, SQLException failure) {
        try {
            checked(session, statements);
        } catch (SQLException closing) {
            failure.addSuppressed(closing);
        }
    }
}
