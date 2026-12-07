package com.turborel.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.turborel.jdbc.testing.LiveServer;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** Server statements released as the program lets go of them, past SERVER.MAX_STATEMENTS ([CLIENT Prepared statements]). */
@EnabledIfEnvironmentVariable(named = LiveServer.VARIABLE, matches = ".+")
class LiveStatementReleaseTest {
    /** More statements than a connection holds at once, SERVER.MAX_STATEMENTS's 1024. */
    private static final int MANY = 3000;

    /** Collects garbage until the cleaner has noted a statement for release, or a while passed. */
    private static void collected(JdbcConnection c) throws InterruptedException {
        for (int i = 0; i < 200 && c.released.pending() == 0; i++) {
            System.gc();
            Thread.sleep(10);
        }
    }

    /**
     * Verifies: [CLIENT Prepared statements] a PreparedStatement closed, as a program closes one per
     * request, or closed by its result set under closeOnCompletion, deallocates its server
     * statement, so 3000 on one connection never meet SQLSTATE TB918, a connection's most prepared
     * statements; [DESIGN] D24.
     */
    @Test
    void closedStatementsAreReleased() throws SQLException, IOException {
        try (Connection c = LiveJdbc.connect()) {
            for (int i = 0; i < MANY; i++) {
                try (PreparedStatement p = c.prepareStatement("VALUES CAST(? AS INTEGER)")) {
                    p.setInt(1, i);
                    try (ResultSet rs = p.executeQuery()) {
                        assertTrue(rs.next());
                        assertEquals(i, rs.getInt(1));
                    }
                }
            }
            for (int i = 0; i < MANY; i++) {
                PreparedStatement p = c.prepareStatement("VALUES CAST(? AS INTEGER)");
                p.closeOnCompletion();
                p.setInt(1, i);
                try (ResultSet rs = p.executeQuery()) {
                    assertTrue(rs.next());
                }
                assertTrue(p.isClosed(), "closed with its result set");
            }
        }
    }

    /**
     * Verifies: [CLIENT Prepared statements] a PreparedStatement dropped without close, found
     * unreachable, has its server statement deallocated before the connection next prepares, executes or queries, so
     * 3000 on one connection never meet TB918; so too a plain Statement's statement prepared for a
     * cursor, read by a fetch size, dropped with its result set unread; [DESIGN] D24.
     */
    @Test
    void droppedStatementsAreReleased() throws SQLException, IOException, InterruptedException {
        try (Connection c = LiveJdbc.connect()) {
            JdbcConnection jdbc = c.unwrap(JdbcConnection.class);
            for (int i = 0; i < MANY; i++) {
                PreparedStatement p = c.prepareStatement("VALUES CAST(? AS INTEGER)");
                p.setInt(1, i);
                p.executeQuery().next();
                if (i % 500 == 499) {
                    collected(jdbc);
                }
            }
            for (int i = 0; i < MANY; i++) {
                Statement s = c.createStatement();
                s.setFetchSize(1);
                s.executeQuery("VALUES 1, 2").next();
                if (i % 500 == 499) {
                    collected(jdbc);
                }
            }
            try (Statement last = c.createStatement()) {
                assertTrue(last.execute("VALUES 1"), "the connection still prepares and runs");
            }
        }
    }
}
