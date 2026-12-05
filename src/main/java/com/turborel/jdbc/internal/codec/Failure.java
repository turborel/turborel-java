package com.turborel.jdbc.internal.codec;

import com.turborel.jdbc.TurborelException;
import org.jspecify.annotations.Nullable;

/**
 * A failure, as an Error or a condition carries it ([PROTOCOL Composite fields]): its SQLCODE,
 * SQLSTATE and message, the rule it cites, where in the statement, whether a transaction is
 * active after it, and its diagnostics, tags 7 to 15 of its tail.
 *
 * @param sqlcode its SQLCODE
 * @param sqlstate its SQLSTATE, five characters
 * @param message what went wrong
 * @param rule the clause of a standard it cites, if it cites one
 * @param position where in the statement, in characters, a {@code u64}'s bits, if placed
 * @param active whether the session's transaction is active after it
 * @param diagnostics what else it says, if anything
 */
public record Failure(
        int sqlcode,
        String sqlstate,
        String message,
        @Nullable String rule,
        @Nullable Long position,
        boolean active,
        @Nullable Diagnostics diagnostics) {
    /** The SQLSTATE class of a connection exception. */
    private static final String CONNECTION_CLASS = "08";

    /** Connection does not exist, which names another connection and leaves this one. */
    private static final String NO_CONNECTION = "08003";

    /**
     * The SQLSTATEs of a server gone, which serves nothing until it is stopped: TBS01, a database
     * whose store a newer opener took, and TBR04, a member removed from its replica group.
     */
    private static final java.util.Set<String> GONE = java.util.Set.of("TBS01", "TBR04");

    /** The SQLSTATE class of a transaction rolled back. */
    private static final String ROLLBACK_CLASS = "40";

    /** The SQLSTATE class of invalid authorization. */
    private static final String AUTHORIZATION_CLASS = "28";

    /**
     * A cluster node's certificate bound to other ranges than the one asked, of class 28 and SQLCODE
     * -919, after which the server keeps the session.
     */
    private static final String OTHER_RANGES = "28T02";

    /**
     * Whether the connection it came on is lost ([PROTOCOL Error 'E']): a connection exception,
     * SQLSTATE class 08 but 08003; a server gone, TBS01 or TBR04; or invalid authorization, class 28
     * of SQLCODE -919, at login and when the session's user is dropped (28000), but 28T02, after
     * which the server keeps the session (RULES.md D23; turborel#120, turborel#121).
     *
     * @return whether it ends the connection
     */
    public boolean endsConnection() {
        return endsConnection(sqlcode, sqlstate);
    }

    /**
     * Whether a failure of {@code sqlcode} and {@code sqlstate} ends the connection it came on, as
     * {@link #endsConnection()} says.
     *
     * @param sqlcode its SQLCODE
     * @param sqlstate its SQLSTATE
     * @return whether it ends the connection
     */
    static boolean endsConnection(int sqlcode, String sqlstate) {
        boolean refused = sqlcode == Broken.SQLCODE && sqlstate.startsWith(AUTHORIZATION_CLASS);
        boolean exception = sqlstate.startsWith(CONNECTION_CLASS) && !sqlstate.equals(NO_CONNECTION);
        return exception || (refused && !sqlstate.equals(OTHER_RANGES)) || gone(sqlstate);
    }

    /**
     * Whether {@code sqlstate} says its server is gone ([PROTOCOL Errors and notices]): TBS01, a
     * database kept in a store whose directory a newer opener took, or TBR04, a member removed
     * from its replica group, each serving nothing, reads included, until it is stopped. The
     * driver sends that server nothing more on its own and, of several hosts, passes it for the
     * next.
     *
     * @param sqlstate the SQLSTATE
     * @return whether the server is gone
     */
    public static boolean gone(@Nullable String sqlstate) {
        return sqlstate != null && GONE.contains(sqlstate);
    }

    /**
     * Whether {@code sqlstate} says its transaction was rolled back, class 40: the transaction
     * ended, whatever else the Error says.
     *
     * @param sqlstate the SQLSTATE
     * @return whether rolled back
     */
    public static boolean rolledBack(String sqlstate) {
        return sqlstate.startsWith(ROLLBACK_CLASS);
    }

    /**
     * The failure as the driver's error, carrying all of it (RULES.md D9).
     *
     * @return the error
     */
    public TurborelException toException() {
        java.util.Map<String, String> told = new java.util.LinkedHashMap<>();
        if (diagnostics != null) {
            diagnostics.fields().forEach((field, text) -> told.put(field.name(), text));
        }
        return new TurborelException(
                sqlcode, sqlstate, message, new TurborelException.Details(rule, position, active, told));
    }

    /**
     * A failure read, its tail to the end of what the reader reads.
     *
     * @param r where it is read
     * @return the failure
     * @throws TurborelException if it is malformed
     */
    static Failure read(Reader r) throws TurborelException {
        int sqlcode = r.bits32();
        String sqlstate = r.string();
        String message = r.string();
        String rule = r.flag() ? r.string() : null;
        Long position = r.flag() ? r.u64() : null;
        boolean active = r.flag();
        return new Failure(sqlcode, sqlstate, message, rule, position, active, Diagnostics.read(r));
    }
}
