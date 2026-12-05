package com.turborel.jdbc;

import com.turborel.jdbc.internal.codec.Orientation;
import com.turborel.jdbc.internal.codec.Value;
import com.turborel.jdbc.internal.session.Batch;
import com.turborel.jdbc.internal.session.Statement;
import com.turborel.jdbc.internal.session.Statements;
import java.sql.SQLException;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Where a scrollable result set is, and its rows by their place ([CLIENT Prepared statements],
 * RULES.md D20): before the first row, on a row of its place from 1, or after the last. Rows are
 * read a window at a time from where a move goes, of rows held or of a scrollable cursor the
 * server moves by ABSOLUTE ([PROTOCOL Fetch 'F']), so a scroll forward reads a window, not a row,
 * at a time. The rows are counted only as a move from the end needs it, by probing places.
 */
final class Scroll {
    /** A count not yet known. */
    private static final long UNCOUNTED = -1;

    /** The rows a scrollable cursor reads at a time where the statement's fetch size names none. */
    static final int WINDOW = 100;

    /** Where the rows come from: the rows from a place, at most {@code count}. */
    interface Source {
        /**
         * The rows from place {@code from}, 1 the first, at most {@code count}; none past the
         * last.
         *
         * @param from the first row's place
         * @param count the most rows
         * @return the rows, and whether more follow
         * @throws SQLException a fetch's failure
         */
        Batch from(long from, int count) throws SQLException;

        /**
         * Ends the rows: a cursor closed.
         *
         * @throws SQLException a close's failure
         */
        void close() throws SQLException;

        /**
         * Whether the rows are a cursor on the server.
         *
         * @return whether they are
         */
        default boolean server() {
            return false;
        }
    }

    /** Where the result set is. */
    private enum Place {
        BEFORE,
        ON,
        AFTER
    }

    private final Source source;
    private final int window;
    private final long limit;
    private Place place = Place.BEFORE;
    private long at;
    private @Nullable List<Value> row;
    private long windowStart = 1;
    private List<List<Value>> rows = List.of();
    private long count = UNCOUNTED;
    private boolean closed;

    /** The first place known to have no row: past the last. */
    private long beyond = Long.MAX_VALUE;

    /**
     * A scroll of {@code source}, its first rows {@code first}, read {@code window} at a time, of
     * at most {@code limit} rows, all if 0; a first batch of no rows and more to come says nothing
     * is read yet.
     */
    Scroll(Source source, Batch first, int window, long limit) {
        this.source = source;
        this.window = window;
        this.limit = limit;
        if (!first.rows().isEmpty() || !first.more()) {
            seen(1, first);
        }
    }

    /** The rows held. */
    static Source held(List<List<Value>> all) {
        return new Source() {
            @Override
            public Batch from(long from, int count) {
                int start = (int) Math.min(Math.max(from - 1, 0), all.size());
                int end = (int) Math.min((long) start + count, all.size());
                return new Batch(all.subList(start, end), end < all.size());
            }

            @Override
            public void close() {
                // Nothing to end.
            }
        };
    }

    /** The rows of {@code statement}'s scrollable cursor, moved by ABSOLUTE, closed as they end. */
    static Source cursor(Statements statements, Statement statement) {
        return new Source() {
            @Override
            public Batch from(long from, int count) throws SQLException {
                return statements.fetch(statement, count, Orientation.absolute(from));
            }

            @Override
            public void close() throws SQLException {
                statements.closeCursor(statement);
            }

            @Override
            public boolean server() {
                return true;
            }
        };
    }

    /**
     * Takes a window read from {@code from}, and what it says of the count: none read, that no row
     * is there; some, and no more, that the last is the last of them.
     */
    private void seen(long from, Batch batch) {
        if (batch.rows().isEmpty()) {
            beyond = Math.min(beyond, from);
            return;
        }
        windowStart = from;
        rows = batch.rows();
        if (!batch.more()) {
            count = from - 1 + rows.size();
        }
        if (limit > 0 && (count < 0 || count > limit) && from - 1 + rows.size() >= limit) {
            count = limit;
        }
    }

    /** The row of place {@code n}, none if there is none. */
    private @Nullable List<Value> row(long n) throws SQLException {
        if (n < 1 || n >= beyond || (count >= 0 && n > count)) {
            return null;
        }
        if (n < windowStart || n >= windowStart + rows.size()) {
            seen(n, source.from(n, window));
            if (n >= beyond) {
                return null;
            }
        }
        long i = n - windowStart;
        return i < rows.size() ? rows.get((int) i) : null;
    }

    /** How many rows there are, found by probing places where no read has said. */
    long count() throws SQLException {
        long known = Math.max(place == Place.ON ? at : 0, windowStart - 1 + rows.size());
        long probe = Math.max(known, 1);
        while (count < 0 && row(probe) != null) {
            known = probe;
            probe = probe + probe;
        }
        long low = known;
        long high = probe;
        while (count < 0 && high - low > 1) {
            long middle = low + ((high - low) >>> 1);
            if (row(middle) != null) {
                low = middle;
            } else {
                high = middle;
            }
        }
        if (count < 0) {
            count = low;
        }
        return count;
    }

    /** Moves to place {@code n}: before the first if under 1, after the last if past it. */
    boolean to(long n) throws SQLException {
        if (n < 1) {
            place = Place.BEFORE;
            row = null;
            return false;
        }
        List<Value> found = row(n);
        if (found == null) {
            place = Place.AFTER;
            row = null;
            return false;
        }
        place = Place.ON;
        at = n;
        row = found;
        return true;
    }

    /** The next row. */
    boolean next() throws SQLException {
        return place == Place.AFTER ? false : to(place == Place.ON ? at + 1 : 1);
    }

    /** The row before. */
    boolean previous() throws SQLException {
        return switch (place) {
            case BEFORE -> false;
            case ON -> to(at - 1);
            case AFTER -> to(count());
        };
    }

    /** The row of place {@code n}, from the last if negative; before the first if 0. */
    boolean absolute(long n) throws SQLException {
        return to(n >= 0 ? n : count() + n + 1);
    }

    /** The last row. */
    boolean last() throws SQLException {
        return to(count());
    }

    /** The row {@code n} on, or back if negative, from the row it is on. */
    boolean relative(long n) throws SQLException {
        if (place != Place.ON) {
            throw Errors.misuse("relative of a result set on no row");
        }
        return to(at + n);
    }

    /** Before the first row. */
    void beforeFirst() {
        place = Place.BEFORE;
        row = null;
    }

    /** After the last row. */
    void afterLast() {
        place = Place.AFTER;
        row = null;
    }

    /** The row it is on, or none. */
    @Nullable
    List<Value> row() {
        return row;
    }

    /** The place of the row it is on, 0 if on none. */
    long place() {
        return place == Place.ON ? at : 0;
    }

    boolean isBeforeFirst() throws SQLException {
        return place == Place.BEFORE && count() > 0;
    }

    boolean isAfterLast() throws SQLException {
        return place == Place.AFTER && count() > 0;
    }

    boolean isFirst() {
        return place == Place.ON && at == 1;
    }

    boolean isLast() throws SQLException {
        return place == Place.ON && at == count();
    }

    /** Whether a cursor on the server is still open under it. */
    boolean holdsCursor() {
        return source.server() && !closed;
    }

    /** Takes the cursor as ended with its transaction, so closing sends no Close for it. */
    void cursorEnded() {
        closed = true;
    }

    void close() throws SQLException {
        if (!closed) {
            closed = true;
            source.close();
        }
    }
}
