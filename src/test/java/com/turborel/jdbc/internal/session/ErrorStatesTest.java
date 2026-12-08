package com.turborel.jdbc.internal.session;

import static com.turborel.jdbc.internal.session.Script.after;
import static com.turborel.jdbc.internal.session.Script.complete;
import static com.turborel.jdbc.internal.session.Script.error;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.turborel.jdbc.TurborelException;
import java.util.List;
import org.junit.jupiter.api.Test;

/** How a statement's failure leaves the connection and its transaction ([PROTOCOL Errors and notices]). */
class ErrorStatesTest {
    /**
     * The failure of a statement the server answers {@code sqlstate}, its transaction active after
     * it if {@code active}; the connection then asserted kept, and the next statement run, so the
     * failed one was sent once and never again.
     */
    private static Connection failedThenKept(int sqlcode, String sqlstate, boolean active) throws TurborelException {
        Connection c = after(List.of(), error(sqlcode, sqlstate, active), complete());
        TurborelException failure =
                assertThrows(TurborelException.class, () -> c.statements().query("UPDATE T SET N = 1"));
        assertEquals(sqlstate, failure.getSQLState(), "given whole as the server sent it");
        assertEquals(sqlcode, failure.getErrorCode());
        assertFalse(c.isLost(), sqlstate + ": the connection kept");
        return c;
    }

    private static int sentAfter(Connection c, Runnable action) {
        int before = Script.class.cast(c.wire().duplex()).written().length;
        action.run();
        return Script.class.cast(c.wire().duplex()).written().length - before;
    }

    /**
     * Verifies: [PROTOCOL Errors and notices] class 40, the transaction rolled back, 40000, 40001
     * and 40002: the transaction taken as ended, even of an Error that says one active, the
     * connection kept, the transaction never run again on the driver's own.
     */
    @Test
    void aRollbackEndsTheTransaction() throws TurborelException {
        for (String state : List.of("40000", "40001", "40002")) {
            Connection c = failedThenKept(-911, state, true);
            assertFalse(c.inTransaction(), state + ": the transaction ended");
            c.statements().query("VALUES 1");
        }
    }

    /**
     * Verifies: [PROTOCOL Errors and notices] TB911, a conflict with another transaction, the
     * statement undone: the transaction kept active, the connection kept, the statement never run
     * again on the driver's own.
     */
    @Test
    void aConflictKeepsTheTransaction() throws TurborelException {
        Connection c = failedThenKept(-911, "TB911", true);
        assertTrue(c.inTransaction(), "the transaction going on");
        c.statements().query("VALUES 1");
    }

    /**
     * Verifies: [PROTOCOL Errors and notices] TB918, a budget spent, and TB910, TB912, TB914, TB915
     * and TB916: each given whole as the server sent it, never of class 08, the connection kept,
     * never run again on the driver's own.
     */
    @Test
    void theEngineStatesKeepTheConnection() throws TurborelException {
        for (String state : List.of("TB918", "TB910", "TB912", "TB914", "TB915", "TB916")) {
            Connection c = failedThenKept(-910, state, false);
            assertFalse(state.startsWith("08"));
            c.statements().query("VALUES 1");
        }
    }

    /**
     * Verifies: [PROTOCOL Errors and notices] a statement's class 28 of another SQLCODE than -919,
     * 28T02 of -104 and SET SESSION AUTHORIZATION's 28000 of -104, keeps the connection: given
     * whole, never retried; 28000 of SQLCODE -919 mid-session, the session's user dropped, loses it,
     * nothing sent again; 53100 of a statement, a database waiting for room, keeps the connection,
     * its passing to the next host being a login's alone.
     */
    @Test
    void aStatements28T02KeepsTheConnectionAndADroppedUserLosesIt() throws TurborelException {
        failedThenKept(-104, "28T02", false).statements().query("VALUES 1");
        failedThenKept(-104, "28000", false).statements().query("VALUES 1");
        failedThenKept(-904, "53100", false).statements().query("VALUES 1");
        Connection dropped = after(List.of(), error(-919, "28000", false), complete());
        TurborelException refused =
                assertThrows(TurborelException.class, () -> dropped.statements().query("VALUES 1"));
        assertEquals("28000", refused.getSQLState());
        assertTrue(dropped.isLost(), "the user dropped, the connection lost");
        assertEquals(
                0,
                sentAfter(
                        dropped,
                        () -> assertThrows(
                                TurborelException.class,
                                () -> dropped.statements().query("VALUES 2"))),
                "nothing sent again");
    }

    /**
     * Verifies: [PROTOCOL Errors and notices] class 25, 25000, 25001, 25006 and 25007: given as the server
     * sent it, the transaction's state as the Error's active flag says, the connection kept, never
     * retried.
     */
    @Test
    void anInvalidTransactionStateFollowsTheActiveFlag() throws TurborelException {
        for (String state : List.of("25000", "25001", "25006", "25007")) {
            for (boolean active : new boolean[] {true, false}) {
                Connection c = failedThenKept(-910, state, active);
                assertEquals(active, c.inTransaction(), state + " active " + active);
                c.statements().query("VALUES 1");
            }
        }
    }

    /**
     * Verifies: [PROTOCOL Errors and notices] a server gone is known by its SQLSTATE alone: 25000
     * of SQLCODE -917, as a backup refuses a write, keeps the connection and the host, nothing
     * noted gone.
     */
    @Test
    void aBackupsRefusalOfAWriteIsNotAServerGone() throws TurborelException {
        Connection c = failedThenKept(-917, "25000", false);
        boolean[] told = {false};
        c.told().whenGone(() -> told[0] = true);
        c.statements().query("VALUES 1");
        assertFalse(told[0], "not gone");
    }

    /**
     * Verifies: [PROTOCOL Errors and notices] TBS01 and TBR04, SQLCODE -917, a server gone: given
     * whole, the connection lost, the statement never retried and nothing sent on it again.
     */
    @Test
    void aServerGoneLosesTheConnection() throws TurborelException {
        for (String state : List.of("TBS01", "TBR04")) {
            Connection c = after(List.of(), error(-917, state, false), complete());
            boolean[] told = {false};
            c.told().whenGone(() -> told[0] = true);
            TurborelException gone =
                    assertThrows(TurborelException.class, () -> c.statements().query("VALUES 1"));
            assertEquals(state, gone.getSQLState());
            assertEquals(-917, gone.getErrorCode());
            assertTrue(c.isLost());
            assertTrue(told[0], "its host passed for the next");
            assertEquals(
                    0,
                    sentAfter(
                            c,
                            () -> assertThrows(
                                    TurborelException.class,
                                    () -> c.statements().query("VALUES 2"))),
                    "nothing sent again");
        }
    }
}
