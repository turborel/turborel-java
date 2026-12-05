package com.turborel.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.turborel.jdbc.internal.codec.Value;
import com.turborel.jdbc.internal.session.Batch;
import java.math.BigInteger;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;

/** A scrollable result set's place and rows ([CLIENT Prepared statements]). */
class ScrollTest {
    /** Rows 1 to {@code n}, each its place, and a count of the reads made of them. */
    private static final class Counted implements Scroll.Source {
        private final List<List<Value>> all = new ArrayList<>();
        private int reads;
        private boolean closed;

        Counted(int n) {
            for (int i = 1; i <= n; i++) {
                all.add(List.of(new Value.Exact(BigInteger.valueOf(i), 0)));
            }
        }

        @Override
        public Batch from(long from, int count) throws SQLException {
            reads++;
            return Scroll.held(all).from(from, count);
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    /** Rows that fail to be read once {@code failing} is set. */
    private static final class Flaky implements Scroll.Source {
        private final Counted rows;
        private boolean failing;

        Flaky(Counted rows) {
            this.rows = rows;
        }

        @Override
        public Batch from(long from, int count) throws SQLException {
            if (failing) {
                throw new SQLException("a fetch failed", "22012");
            }
            return rows.from(from, count);
        }

        @Override
        public void close() {
            rows.close();
        }
    }

    private static long place(Scroll s) {
        return ((Value.Exact) Objects.requireNonNull(s.row()).get(0)).units().longValueExact();
    }

    /**
     * Verifies: [CLIENT Prepared statements] a scrollable result set moves next, previous, first,
     * last, absolute from either end and relative, the row moved to the one it is on; a move off
     * either end leaves it on none, before the first or after the last, and a move back from there
     * finds the row at that end; its rows are counted by probing as a move from the end needs it.
     */
    @Test
    void itMovesEveryWay() throws SQLException {
        Counted rows = new Counted(10);
        Scroll s = new Scroll(rows, new Batch(List.of(), true), 3, 0);
        assertTrue(s.next());
        assertEquals(1, place(s));
        assertTrue(s.isFirst());
        assertTrue(s.next());
        assertTrue(s.next());
        assertEquals(3, place(s));
        assertTrue(s.previous());
        assertEquals(2, place(s));
        assertTrue(s.absolute(-1));
        assertEquals(10, place(s));
        assertTrue(s.isLast());
        assertEquals(10, s.count());
        assertTrue(s.absolute(-3));
        assertEquals(8, place(s));
        assertTrue(s.relative(-5));
        assertEquals(3, place(s));
        assertFalse(s.relative(100), "past the last");
        assertTrue(s.isAfterLast());
        assertNull(s.row());
        assertEquals(0, s.place());
        assertTrue(s.previous(), "back from after the last, to the last");
        assertEquals(10, place(s));
        assertFalse(s.absolute(0), "before the first");
        assertTrue(s.isBeforeFirst());
        assertFalse(s.previous());
        assertTrue(s.to(1));
        assertFalse(s.previous());
        assertTrue(s.isBeforeFirst());
        s.afterLast();
        assertFalse(s.next(), "nothing after the last");
        s.beforeFirst();
        assertThrows(SQLException.class, () -> s.relative(1), "on no row");
        s.close();
        assertTrue(rows.closed);
    }

    /**
     * Verifies: [PROTOCOL Fetch 'F'] a failed Fetch leaves the cursor where it was: a move whose
     * read fails leaves the result set on the row it was on.
     */
    @Test
    void aFailedMoveLeavesItWhereItWas() throws SQLException {
        Counted rows = new Counted(10);
        Flaky flaky = new Flaky(rows);
        Scroll s = new Scroll(flaky, new Batch(List.of(), true), 2, 0);
        assertTrue(s.to(2));
        flaky.failing = true;
        assertThrows(SQLException.class, () -> s.to(9));
        assertEquals(2, place(s));
        assertEquals(2, s.place());
    }

    /**
     * Verifies: [CLIENT Prepared statements] rows are read a window at a time, so a scroll forward
     * reads a window, not a row, at a time; a result set of no rows is neither before its first nor
     * after its last; a limit of rows caps it.
     */
    @Test
    void itReadsAWindowAtATimeAndKeepsItsLimit() throws SQLException {
        Counted rows = new Counted(10);
        Scroll s = new Scroll(rows, new Batch(List.of(), true), 5, 0);
        for (int i = 1; i <= 10; i++) {
            assertTrue(s.next());
        }
        assertFalse(s.next());
        assertEquals(2, rows.reads, "two windows of five, the second the end");
        Scroll none = new Scroll(new Counted(0), new Batch(List.of(), false), 5, 0);
        assertFalse(none.next());
        assertFalse(none.isBeforeFirst());
        assertFalse(none.isAfterLast());
        assertFalse(none.absolute(-1));
        Scroll limited = new Scroll(new Counted(10), new Batch(List.of(), true), 4, 6);
        assertTrue(limited.absolute(-1));
        assertEquals(6, place(limited), "the last of six");
        assertFalse(limited.absolute(7));
        Scroll first =
                new Scroll(new Counted(10), Scroll.held(new Counted(10).all).from(1, 4), 4, 0);
        assertTrue(first.to(4), "the first window given");
    }
}
