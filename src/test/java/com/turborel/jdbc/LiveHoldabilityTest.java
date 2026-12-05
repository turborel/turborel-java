package com.turborel.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.turborel.jdbc.testing.LiveServer;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Result sets closed at commit, their server cursors with them (turborel#119). */
@EnabledIfEnvironmentVariable(named = LiveServer.VARIABLE, matches = ".+")
class LiveHoldabilityTest {
    /** How a transaction is ended: by the connection, or by SQL another statement runs. */
    private interface Ending {
        void end(Connection c) throws SQLException;
    }

    private static PreparedStatement query(Connection c, boolean scroll) throws SQLException {
        return scroll
                ? c.prepareStatement(
                        "SELECT N FROM HELD ORDER BY N", ResultSet.TYPE_SCROLL_INSENSITIVE, ResultSet.CONCUR_READ_ONLY)
                : c.prepareStatement("SELECT N FROM HELD ORDER BY N");
    }

    /**
     * Verifies: [DESIGN] D22 a result set read by a server cursor, forward or scrollable, is closed
     * as its transaction ends, by commit, rollback, a COMMIT or ROLLBACK another statement runs, or
     * setAutoCommit(true), its cursor closed, so its statement executed again opens it anew and
     * reads from the first row, never refused with 24000 as the server's cursor kept open past the
     * transaction's end would make it (turborel#119).
     */
    @Test
    void aCursorIsClosedAsItsTransactionEnds() throws SQLException, IOException {
        try (Connection c = LiveJdbc.connect();
                Statement s = c.createStatement()) {
            s.execute("CREATE TABLE HELD (N INTEGER)");
            s.execute("INSERT INTO HELD VALUES (1), (2), (3)");
            c.setAutoCommit(false);
            List<Ending> endings = List.of(
                    Connection::commit,
                    Connection::rollback,
                    x -> s.execute("COMMIT"),
                    x -> s.execute("ROLLBACK"),
                    x -> {
                        x.setAutoCommit(true);
                        x.setAutoCommit(false);
                    });
            for (boolean scroll : new boolean[] {false, true}) {
                for (Ending ending : endings) {
                    try (PreparedStatement p = query(c, scroll)) {
                        p.setFetchSize(1);
                        ResultSet first = p.executeQuery();
                        assertTrue(first.next());
                        assertTrue(first.next());
                        assertEquals(2, first.getInt(1));
                        ending.end(c);
                        assertTrue(first.isClosed(), "closed as its transaction ended");
                        try (ResultSet again = p.executeQuery()) {
                            assertTrue(again.next(), "executed again, not refused with 24000");
                            assertEquals(1, again.getInt(1));
                        }
                    }
                    c.rollback();
                }
            }
            c.setAutoCommit(true);
            s.execute("DROP TABLE HELD CASCADE");
        }
    }

    /**
     * Verifies: [DESIGN] D22 rows read whole, of no server cursor, stay readable after commit; the
     * connection's holdability is CLOSE_CURSORS_AT_COMMIT.
     */
    @Test
    void rowsHeldWholeStayReadable() throws SQLException, IOException {
        try (Connection c = LiveJdbc.connect();
                Statement s = c.createStatement()) {
            assertEquals(ResultSet.CLOSE_CURSORS_AT_COMMIT, c.getHoldability());
            assertEquals(ResultSet.CLOSE_CURSORS_AT_COMMIT, c.getMetaData().getResultSetHoldability());
            c.setAutoCommit(false);
            ResultSet held = s.executeQuery("VALUES 1, 2");
            c.commit();
            assertFalse(held.isClosed());
            assertTrue(held.next());
            assertEquals(1, held.getInt(1));
            held.close();
        }
    }
}
