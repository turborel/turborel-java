package com.turborel.jdbc;

import com.turborel.jdbc.internal.codec.Column;
import java.sql.SQLException;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A scroll-insensitive, read-only result set ([CLIENT Prepared statements], RULES.md D20): it moves
 * by {@code next}, {@code previous}, {@code first}, {@code last}, {@code absolute}, {@code
 * relative}, {@code beforeFirst} and {@code afterLast}, of rows held or of a scrollable cursor the
 * server moves ({@link Scroll}).
 */
final class ScrollResultSet extends JdbcResultSet {
    private final Scroll scroll;

    /**
     * A scrollable result set of {@code columns}, its rows as {@code scroll} gives them.
     *
     * @param statement the statement that made it, or none
     * @param connection its connection
     * @param columns its columns
     * @param scroll its rows by their place
     */
    ScrollResultSet(@Nullable JdbcStatement statement, JdbcConnection connection, List<Column> columns, Scroll scroll) {
        super(statement, connection, columns, Rows.of(List.of()));
        this.scroll = scroll;
    }

    /** Takes the row {@code moved} leaves it on. */
    private boolean on(boolean moved) {
        current(scroll.row());
        return moved;
    }

    @Override
    public boolean next() throws SQLException {
        open();
        return on(scroll.next());
    }

    @Override
    public boolean previous() throws SQLException {
        open();
        return on(scroll.previous());
    }

    @Override
    public boolean first() throws SQLException {
        open();
        return on(scroll.to(1));
    }

    @Override
    public boolean last() throws SQLException {
        open();
        return on(scroll.last());
    }

    @Override
    public boolean absolute(int row) throws SQLException {
        open();
        return on(scroll.absolute(row));
    }

    @Override
    public boolean relative(int rows) throws SQLException {
        open();
        return on(scroll.relative(rows));
    }

    @Override
    public void beforeFirst() throws SQLException {
        open();
        scroll.beforeFirst();
        current(null);
    }

    @Override
    public void afterLast() throws SQLException {
        open();
        scroll.afterLast();
        current(null);
    }

    @Override
    public boolean isBeforeFirst() throws SQLException {
        open();
        return scroll.isBeforeFirst();
    }

    @Override
    public boolean isAfterLast() throws SQLException {
        open();
        return scroll.isAfterLast();
    }

    @Override
    public boolean isFirst() throws SQLException {
        open();
        return scroll.isFirst();
    }

    @Override
    public boolean isLast() throws SQLException {
        open();
        return scroll.isLast();
    }

    @Override
    public int getRow() throws SQLException {
        open();
        return (int) Math.min(Integer.MAX_VALUE, scroll.place());
    }

    @Override
    public int getType() throws SQLException {
        open();
        return TYPE_SCROLL_INSENSITIVE;
    }

    @Override
    public void setFetchDirection(int direction) throws SQLException {
        open();
        if (direction != FETCH_FORWARD && direction != FETCH_REVERSE && direction != FETCH_UNKNOWN) {
            throw Errors.misuse("a fetch direction is FETCH_FORWARD, FETCH_REVERSE or FETCH_UNKNOWN");
        }
    }

    @Override
    boolean holdsCursor() {
        return !isClosed() && scroll.holdsCursor();
    }

    @Override
    void cursorEnded() {
        scroll.cursorEnded();
    }

    @Override
    public void close() throws SQLException {
        if (!isClosed()) {
            try {
                scroll.close();
            } finally {
                super.close();
            }
        }
    }
}
