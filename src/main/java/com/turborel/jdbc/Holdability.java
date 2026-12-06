package com.turborel.jdbc;

import com.turborel.jdbc.internal.session.Connection;
import java.sql.SQLException;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Result sets closed at commit, CLOSE_CURSORS_AT_COMMIT ([DESIGN] D2, RULES.md D22): a
 * transaction's end closes every cursor opened in it, whatever ends it (Turborel's RULES.md
 * D3680), so each result set a cursor on the server was open under is closed with it, nothing sent
 * for the cursor, as the driver learns the transaction ended: after {@code commit}, {@code
 * rollback}, {@code setAutoCommit(true)}, or any statement that leaves no transaction active, as a
 * COMMIT or ROLLBACK run as SQL or a rollback of class 40. A statement prepared for the result set
 * alone is still deallocated. Rows held whole stay readable.
 */
final class Holdability {
    private Holdability() {}

    /** Closes {@code held} if a cursor on the server was open under it, its cursor taken as ended. */
    static void closeHeld(@Nullable JdbcResultSet held) throws SQLException {
        if (held != null && held.holdsCursor()) {
            held.cursorEnded();
            held.close();
        }
    }

    /** Closes the result set of each of {@code statements} a server cursor was open under. */
    static void ended(java.util.Collection<JdbcStatement> statements) throws SQLException {
        for (JdbcStatement each : List.copyOf(statements)) {
            each.transactionEnded();
        }
    }

    /** As {@link #ended}, if {@code session} has no transaction active after a statement. */
    static void checked(Connection session, java.util.Collection<JdbcStatement> statements) throws SQLException {
        if (!session.isLost() && !session.inTransaction()) {
            ended(statements);
        }
    }

    /** As {@link #checked}, after a statement's {@code failure}, any failure of the closing suppressed on it. */
    static void checkedAfter(Connection session, java.util.Collection<JdbcStatement> statements, SQLException failure) {
        try {
            checked(session, statements);
        } catch (SQLException closing) {
            failure.addSuppressed(closing);
        }
    }
}
