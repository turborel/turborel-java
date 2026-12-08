package com.turborel.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.turborel.jdbc.internal.session.Scripted;
import java.sql.SQLException;
import java.sql.SQLNonTransientConnectionException;
import java.sql.SQLTransactionRollbackException;
import java.sql.Statement;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The JDBC class of a statement's failure, and what it leaves ([PROTOCOL Errors and notices]). */
class JdbcErrorStatesTest {
    /** The failure of an UPDATE the server answers {@code sqlstate}, and the connection after it. */
    private record Failed(SQLException failure, JdbcConnection connection) {}

    private static Failed failed(int sqlcode, String sqlstate, boolean active) throws SQLException {
        JdbcConnection c = new JdbcConnection(
                Scripted.after(List.of(), Scripted.error(sqlcode, sqlstate, active), Scripted.complete(false)),
                "jdbc:turborel://scripted");
        SQLException failure;
        try (Statement s = c.createStatement()) {
            failure = assertThrows(SQLException.class, () -> s.executeUpdate("UPDATE T SET N = 1"));
        }
        assertEquals(sqlstate, failure.getSQLState(), "given whole");
        assertEquals(sqlcode, failure.getErrorCode());
        return new Failed(failure, c);
    }

    /**
     * Verifies: [PROTOCOL Errors and notices] class 40, 40000, 40001 and 40002, is raised as JDBC's
     * {@link SQLTransactionRollbackException}, the connection kept; TBS01 and TBR04 as a {@link
     * SQLNonTransientConnectionException}, the connection closed; 28T02 of SQLCODE -104 as a {@link
     * java.sql.SQLInvalidAuthorizationSpecException}, the connection kept, and 28000 of -919, a user
     * dropped, as one too, the connection closed; TB911, TB918, TB910, TB912,
     * TB914, TB915, TB916 and class 25, 25007 among it, never as a connection exception, the
     * connection kept; 08T05 as a {@link SQLNonTransientConnectionException}, never a transient one.
     */
    @Test
    void eachStateIsItsJdbcClass() throws SQLException {
        for (String state : List.of("40000", "40001", "40002")) {
            Failed f = failed(-911, state, true);
            assertInstanceOf(SQLTransactionRollbackException.class, f.failure(), state);
            assertFalse(f.connection().isClosed());
        }
        Failed range = failed(-104, "28T02", false);
        assertInstanceOf(java.sql.SQLInvalidAuthorizationSpecException.class, range.failure(), "class 28");
        assertFalse(range.connection().isClosed(), "28T02 of a statement keeps the connection");
        Failed dropped = failed(-919, "28000", false);
        assertInstanceOf(java.sql.SQLInvalidAuthorizationSpecException.class, dropped.failure());
        assertTrue(dropped.connection().isClosed(), "28000 of -919, the user dropped: the connection lost");
        Failed several = failed(-919, "08T05", false);
        assertInstanceOf(SQLNonTransientConnectionException.class, several.failure(), "08T05, never transient");
        for (String state : List.of("TBS01", "TBR04")) {
            Failed f = failed(-917, state, false);
            assertInstanceOf(SQLNonTransientConnectionException.class, f.failure(), state);
            assertTrue(f.connection().isClosed(), state + ": the server gone");
            assertFalse(f.connection().isValid(0));
        }
        for (String state : List.of(
                "TB911", "TB918", "TB910", "TB912", "TB914", "TB915", "TB916", "25000", "25001", "25006", "25007")) {
            Failed f = failed(-910, state, false);
            assertFalse(f.failure() instanceof java.sql.SQLRecoverableException, state);
            assertFalse(f.failure() instanceof SQLNonTransientConnectionException, state);
            assertFalse(f.failure() instanceof java.sql.SQLTransientConnectionException, state);
            assertFalse(f.connection().isClosed(), state + ": the connection kept");
            try (Statement s = f.connection().createStatement()) {
                s.execute("VALUES 1");
            }
        }
    }
}
