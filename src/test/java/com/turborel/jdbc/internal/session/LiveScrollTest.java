package com.turborel.jdbc.internal.session;

import static com.turborel.jdbc.internal.session.LiveStatementsTest.connected;
import static com.turborel.jdbc.internal.session.LiveStatementsTest.integer;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.turborel.jdbc.TurborelException;
import com.turborel.jdbc.internal.codec.Orientation;
import com.turborel.jdbc.internal.codec.Value;
import com.turborel.jdbc.testing.LiveServer;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** A scrollable cursor on a live server ([PROTOCOL Fetch 'F']). */
@EnabledIfEnvironmentVariable(named = LiveServer.VARIABLE, matches = ".+")
class LiveScrollTest {
    private static List<List<Value>> one(long n) {
        return List.of(List.of(integer(n)));
    }

    /**
     * Verifies: [PROTOCOL Execute 'E'] granted {@code scroll}, Execute's tag 23 opens a query's
     * cursor scrollable, its first rows sent as any cursor's; [PROTOCOL Fetch 'F'] Fetch's tag 24
     * moves it PRIOR, FIRST, LAST, ABSOLUTE J from either end and RELATIVE J either way, the row
     * moved to the first sent; a move past either end finds none, a Complete, the cursor left
     * there and open, a move back finding the row at that end; without tag 24, NEXT. [PROTOCOL
     * Fetch 'F'] a scrollable cursor's Complete counts its own Fetch's rows alone.
     */
    @Test
    void aScrollableCursorMovesEveryWay() throws TurborelException, IOException {
        try (Connection c = connected()) {
            assertTrue(c.granted().contains(Capability.SCROLL));
            Statements s = c.statements();
            s.query("CREATE TABLE SCROLLED (N INTEGER)");
            s.query("INSERT INTO SCROLLED VALUES (1), (2), (3), (4), (5)");
            Statement select = s.prepare("SELECT N FROM SCROLLED ORDER BY N");
            Batch first = s.openScrollable(select, List.of(), 2);
            assertEquals(List.of(List.of(integer(1)), List.of(integer(2))), first.rows());
            assertTrue(first.more());
            assertEquals(one(5), s.fetch(select, 1, Orientation.LAST).rows());
            assertEquals(one(4), s.fetch(select, 1, Orientation.PRIOR).rows());
            assertEquals(one(1), s.fetch(select, 1, Orientation.FIRST).rows());
            assertEquals(one(3), s.fetch(select, 1, Orientation.absolute(3)).rows());
            assertEquals(one(4), s.fetch(select, 1, Orientation.absolute(-2)).rows());
            assertEquals(one(2), s.fetch(select, 1, Orientation.relative(-2)).rows());
            assertEquals(one(3), s.fetch(select, 1).rows(), "NEXT, no tag");
            Batch tail = s.fetch(select, 5, Orientation.absolute(3));
            assertEquals(3, tail.rows().size());
            assertFalse(tail.more());
            assertEquals(3L, c.told().rowsAffected(), "its own Fetch's rows alone");
            Batch past = s.fetch(select, 1, Orientation.relative(10));
            assertTrue(past.rows().isEmpty());
            assertFalse(past.more());
            assertEquals(one(5), s.fetch(select, 1, Orientation.PRIOR).rows(), "back from after the last");
            assertTrue(s.fetch(select, 1, Orientation.absolute(0)).rows().isEmpty(), "before the first");
            s.closeCursor(select);
            s.query("ROLLBACK");
        }
    }

    /**
     * Verifies: [PROTOCOL Fetch 'F'] tag 24 of a cursor not scrollable fails (SQLSTATE 42000), the
     * cursor left open as it was; a Fetch that fails leaves a cursor where it was.
     */
    @Test
    void anOrientationOfAForwardCursorIsRefused() throws TurborelException, IOException {
        try (Connection c = connected()) {
            Statements s = c.statements();
            s.query("CREATE TABLE FORWARD_ONLY (N INTEGER)");
            s.query("INSERT INTO FORWARD_ONLY VALUES (1), (2), (3)");
            Statement select = s.prepare("SELECT N FROM FORWARD_ONLY ORDER BY N");
            assertEquals(one(1), s.openCursor(select, List.of(), 1).rows());
            TurborelException refused =
                    assertThrows(TurborelException.class, () -> s.fetch(select, 1, Orientation.FIRST));
            assertEquals("42000", refused.getSQLState(), refused.getMessage());
            assertEquals(one(2), s.fetch(select, 1).rows(), "left open as it was");
            s.closeCursor(select);
            s.query("ROLLBACK");
        }
    }

    /**
     * Verifies: [PROTOCOL Fetch 'F'] the manual's example of a scrollable cursor, moved LAST, PRIOR
     * and past the last, gives the batches it shows.
     */
    @Test
    void theManualsExampleRuns() throws TurborelException, IOException {
        try (Connection c = connected()) {
            Statements statements = c.statements();
            statements.query("CREATE TABLE STAFF (ID INTEGER, NAME CHARACTER VARYING(20))");
            statements.query("INSERT INTO STAFF VALUES (1, 'Ada'), (2, 'Grace')");
            Statement names = statements.prepare("SELECT NAME FROM STAFF ORDER BY ID");
            statements.openScrollable(names, List.of(), 0);
            assertEquals(
                    "Batch[rows=[[Text[text=Grace]]], more=true]",
                    statements.fetch(names, 1, Orientation.LAST).toString());
            assertEquals(
                    "Batch[rows=[[Text[text=Ada]]], more=true]",
                    statements.fetch(names, 1, Orientation.PRIOR).toString());
            assertEquals(
                    "Batch[rows=[], more=false]",
                    statements.fetch(names, 1, Orientation.relative(5)).toString());
            statements.closeCursor(names);
            statements.query("ROLLBACK");
        }
    }
}
