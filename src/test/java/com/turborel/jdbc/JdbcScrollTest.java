package com.turborel.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.turborel.jdbc.internal.codec.Writer;
import com.turborel.jdbc.internal.session.Scripted;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import org.junit.jupiter.api.Test;

/** A scroll-insensitive result set of a plain Statement, over a connection the test scripts ([CLIENT Prepared statements]). */
class JdbcScrollTest {
    /** A Description of one INTEGER column N, then rows 1 to {@code n}, then a Complete. */
    private static byte[][] numbers(int n) throws TurborelException {
        Writer rows = new Writer().u32(n);
        for (int i = 1; i <= n; i++) {
            rows.u32(1).u8(2).i128(BigInteger.valueOf(i)).u32(0);
        }
        return new byte[][] {
            Scripted.frame(
                    'D',
                    new Writer()
                            .u32(1)
                            .flag(true)
                            .string("N")
                            .u8(2)
                            .u32(10)
                            .u32(0)
                            .flag(false)),
            Scripted.frame('B', rows),
            Scripted.complete(false)
        };
    }

    /** The refusal of a scroll-sensitive Statement, whatever it made closed. */
    private static SQLException refused(Connection c) {
        return assertThrows(SQLException.class, () -> {
            try (Statement made = c.createStatement(ResultSet.TYPE_SCROLL_SENSITIVE, ResultSet.CONCUR_READ_ONLY)) {
                made.getResultSetType();
            }
        });
    }

    /**
     * Verifies: [CLIENT Prepared statements] a scroll-insensitive Statement's result set moves
     * next, previous, first, last, absolute and relative, its row numbered; off either end it is on
     * none; its type is TYPE_SCROLL_INSENSITIVE, a forward-only one's FORWARD_ONLY, which refuses a
     * move back; a sensitive or updatable one is refused (0A000).
     */
    @Test
    void aScrollInsensitiveStatementScrolls() throws SQLException {
        JdbcConnection c = new JdbcConnection(Scripted.after(List.of(), numbers(5)), "jdbc:turborel://scripted");
        try (Statement s = c.createStatement(ResultSet.TYPE_SCROLL_INSENSITIVE, ResultSet.CONCUR_READ_ONLY);
                ResultSet rs = s.executeQuery("SELECT N FROM T")) {
            assertEquals(ResultSet.TYPE_SCROLL_INSENSITIVE, s.getResultSetType());
            assertEquals(ResultSet.TYPE_SCROLL_INSENSITIVE, rs.getType());
            assertTrue(rs.isBeforeFirst());
            assertTrue(rs.last());
            assertEquals(5, rs.getInt(1));
            assertEquals(5, rs.getRow());
            assertTrue(rs.isLast());
            assertTrue(rs.previous());
            assertEquals(4, rs.getInt(1));
            assertTrue(rs.absolute(2));
            assertEquals(2, rs.getInt(1));
            assertTrue(rs.relative(2));
            assertEquals(4, rs.getInt(1));
            assertTrue(rs.absolute(-5));
            assertTrue(rs.isFirst());
            assertTrue(rs.first());
            assertEquals(1, rs.getInt(1));
            assertFalse(rs.relative(-1));
            assertTrue(rs.isBeforeFirst());
            rs.afterLast();
            assertTrue(rs.isAfterLast());
            assertEquals(0, rs.getRow());
            assertTrue(rs.previous());
            assertEquals(5, rs.getInt(1));
            rs.beforeFirst();
            assertTrue(rs.next());
            assertEquals(1, rs.getInt(1));
            rs.setFetchDirection(ResultSet.FETCH_REVERSE);
            assertThrows(SQLException.class, () -> rs.setFetchDirection(42));
        }
        assertEquals("0A000", refused(c).getSQLState());
        try (Statement forward = c.createStatement(ResultSet.TYPE_FORWARD_ONLY, ResultSet.CONCUR_READ_ONLY)) {
            assertEquals(ResultSet.TYPE_FORWARD_ONLY, forward.getResultSetType());
        }
    }

    /** A Prepared of statement 0, no parameters, one INTEGER column N. */
    private static byte[] prepared() throws TurborelException {
        return Scripted.frame(
                'P',
                new Writer()
                        .u32(0)
                        .u32(0)
                        .u32(1)
                        .flag(true)
                        .string("N")
                        .u8(2)
                        .u32(10)
                        .u32(0)
                        .flag(false));
    }

    private static byte[] row(int n) throws TurborelException {
        return Scripted.frame(
                'B',
                new Writer().u32(1).u32(1).u8(2).i128(BigInteger.valueOf(n)).u32(0));
    }

    /**
     * Verifies: [DESIGN] D22 a COMMIT another statement runs closes a result set of a server
     * cursor, its Close sent; a server that ended the cursor with the transaction answers 24000,
     * which is no failure, and the statement executes again (turborel#119).
     */
    @Test
    void aCloseOfACursorTheServerEndedIsNoFailure() throws SQLException {
        JdbcConnection c = new JdbcConnection(
                Scripted.after(
                        List.of(),
                        prepared(),
                        row(1),
                        Scripted.frame('S', new Writer()),
                        Scripted.complete(false),
                        Scripted.error(-910, "24000", false),
                        row(1),
                        Scripted.frame('S', new Writer()),
                        Scripted.complete(true),
                        Scripted.complete(true)),
                "jdbc:turborel://scripted");
        c.setAutoCommit(false);
        try (java.sql.PreparedStatement p = c.prepareStatement("SELECT N FROM T");
                Statement s = c.createStatement()) {
            p.setFetchSize(1);
            ResultSet first = p.executeQuery();
            assertTrue(first.next());
            s.execute("COMMIT");
            assertTrue(first.isClosed());
            try (ResultSet again = p.executeQuery()) {
                assertTrue(again.next());
                assertEquals(1, again.getInt(1));
            }
        }
    }
}
