package com.turborel.jdbc.internal.session;

import static com.turborel.jdbc.internal.session.LiveStatementsTest.connected;
import static com.turborel.jdbc.internal.session.LiveStatementsTest.integer;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.turborel.jdbc.TurborelException;
import com.turborel.jdbc.internal.codec.Orientation;
import com.turborel.jdbc.testing.LiveServer;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** A cursor closed by its transaction's end ([PROTOCOL Execute 'E']). */
@EnabledIfEnvironmentVariable(named = LiveServer.VARIABLE, matches = ".+")
class LiveCursorEndTest {
    /**
     * Verifies: [PROTOCOL Execute 'E'] a transaction's end, COMMIT or ROLLBACK, closes every cursor
     * opened in it, scrollable or not: a Fetch of it then fails with 24000, and so does its Close;
     * an Execute of its statement opens it anew, with no Close before it, from the first row.
     */
    @Test
    void aTransactionsEndClosesItsCursors() throws TurborelException, IOException {
        try (Connection c = connected()) {
            Statements s = c.statements();
            c.setAutocommit(false);
            s.query("CREATE TABLE ENDED (N INTEGER)");
            s.query("INSERT INTO ENDED VALUES (1), (2), (3)");
            s.query("COMMIT");
            for (boolean scroll : new boolean[] {false, true}) {
                for (String end : List.of("COMMIT", "ROLLBACK")) {
                    Statement select = s.prepare("SELECT N FROM ENDED ORDER BY N");
                    Batch first = scroll ? s.openScrollable(select, List.of(), 1) : s.openCursor(select, List.of(), 1);
                    assertEquals(List.of(List.of(integer(1))), first.rows());
                    s.query(end);
                    String what = (scroll ? "scrollable, " : "forward, ") + end;
                    TurborelException fetched = assertThrows(TurborelException.class, () -> {
                        if (scroll) {
                            s.fetch(select, 1, Orientation.FIRST);
                        } else {
                            s.fetch(select, 1);
                        }
                    });
                    assertEquals("24000", fetched.getSQLState(), what + ": " + fetched.getMessage());
                    assertEquals(
                            "24000",
                            assertThrows(TurborelException.class, () -> s.closeCursor(select))
                                    .getSQLState(),
                            what + ": its Close fails too");
                    Batch again = scroll ? s.openScrollable(select, List.of(), 1) : s.openCursor(select, List.of(), 1);
                    assertEquals(List.of(List.of(integer(1))), again.rows(), what + ": opened anew, no Close before");
                    s.closeCursor(select);
                    s.deallocate(select);
                    s.query("ROLLBACK");
                }
            }
            s.query("DROP TABLE ENDED CASCADE");
            s.query("COMMIT");
        }
    }
}
