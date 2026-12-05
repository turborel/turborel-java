package com.turborel.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.turborel.jdbc.internal.session.Scripted;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** A commit whose outcome is unknown, over a connection the test scripts ([PROTOCOL Errors and notices]). */
class CommitInDoubtTest {
    /** The SQL of each Query the client wrote after its login, in order. */
    private static List<String> queries(byte[] written) {
        ByteBuffer b = ByteBuffer.wrap(written).order(ByteOrder.LITTLE_ENDIAN);
        List<String> sql = new ArrayList<>();
        while (b.hasRemaining()) {
            byte kind = b.get();
            int length = b.getInt();
            int body = b.position();
            if (kind == 'Q') {
                int size = b.getInt();
                byte[] text = new byte[size];
                b.get(text);
                sql.add(new String(text, StandardCharsets.UTF_8));
            }
            b.position(body + length);
        }
        return sql;
    }

    /**
     * Verifies: [PROTOCOL Errors and notices] a COMMIT answered with SQLSTATE 08007, SQLCODE -922,
     * a commit in doubt, is given whole to the program, as a non-transient connection failure, not
     * a transient one a pool would retry; the driver sends no second COMMIT, replays nothing, and
     * the connection is lost.
     */
    @Test
    void aCommitInDoubtIsGivenWholeAndNeverRetried() throws SQLException {
        com.turborel.jdbc.internal.session.Connection session =
                Scripted.after(List.of(), Scripted.complete(true), Scripted.error(-922, "08007"));
        JdbcConnection c = new JdbcConnection(session, "jdbc:turborel://scripted");
        c.setAutoCommit(false);
        try (java.sql.Statement s = c.createStatement()) {
            s.executeUpdate("INSERT INTO T VALUES (1)");
        }
        SQLException doubt = assertThrows(SQLException.class, c::commit);
        assertEquals("08007", doubt.getSQLState());
        assertEquals(-922, doubt.getErrorCode());
        assertInstanceOf(java.sql.SQLNonTransientConnectionException.class, doubt);
        assertFalse(doubt instanceof java.sql.SQLTransientException, "no pool retries it");
        assertTrue(session.isLost());
        assertEquals(
                List.of("INSERT INTO T VALUES (1)", "COMMIT"),
                queries(Scripted.written(session)),
                "one COMMIT, none sent again");
    }
}
