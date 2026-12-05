package com.turborel.jdbc.internal.codec;

import com.turborel.jdbc.TurborelException;

/**
 * How a Fetch moves a scrollable cursor before it sends rows, tag 24 ([PROTOCOL Fetch 'F'],
 * *(extension)*): the row moved to is the first sent. ABSOLUTE J moves to the Jth row, from the last
 * if J is negative; RELATIVE J moves J rows on, or back if J is negative.
 *
 * @param kind how it moves
 * @param offset J, of ABSOLUTE and RELATIVE; else 0
 */
public record Orientation(Kind kind, long offset) {
    /** The ways a Fetch moves, by their codes. */
    public enum Kind {
        /** The row before, 1. */
        PRIOR(1),
        /** The first row, 2. */
        FIRST(2),
        /** The last row, 3. */
        LAST(3),
        /** The Jth row, 4. */
        ABSOLUTE(4),
        /** J rows on, or back, 5. */
        RELATIVE(5);

        private final int code;

        Kind(int code) {
            this.code = code;
        }

        /**
         * Its code on the wire.
         *
         * @return the code
         */
        public int code() {
            return code;
        }
    }

    /** The row before. */
    public static final Orientation PRIOR = new Orientation(Kind.PRIOR, 0);

    /** The first row. */
    public static final Orientation FIRST = new Orientation(Kind.FIRST, 0);

    /** The last row. */
    public static final Orientation LAST = new Orientation(Kind.LAST, 0);

    /**
     * The Jth row, from the last if J is negative.
     *
     * @param j the row's place
     * @return the orientation
     */
    public static Orientation absolute(long j) {
        return new Orientation(Kind.ABSOLUTE, j);
    }

    /**
     * J rows on, or back if J is negative.
     *
     * @param j how many rows
     * @return the orientation
     */
    public static Orientation relative(long j) {
        return new Orientation(Kind.RELATIVE, j);
    }

    /** Writes it as tag 24: its code, then of ABSOLUTE and RELATIVE J as an {@code i64 as u64}. */
    void write(Writer w) throws TurborelException {
        w.u8(Tail.ORIENTATION).u8(kind.code());
        if (kind == Kind.ABSOLUTE || kind == Kind.RELATIVE) {
            w.u64(offset);
        }
    }
}
