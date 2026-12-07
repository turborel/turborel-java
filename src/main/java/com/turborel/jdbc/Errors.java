package com.turborel.jdbc;

import com.turborel.jdbc.internal.codec.Failures;
import java.sql.SQLException;
import java.sql.SQLSyntaxErrorException;
import java.sql.SQLWarning;
import java.util.List;
import org.jspecify.annotations.Nullable;

/** The JDBC layer's own failures ([DESIGN] D2, D9): each a {@link TurborelException}. */
final class Errors {
    /** The SQLCODE and SQLSTATE of a parameter with no value: a dynamic SQL error, using clause. */
    static final int DYNAMIC_SQLCODE = -921;

    static final String NO_VALUE_STATE = "07001";

    /** The characters of a SQLSTATE's class. */
    private static final int CLASS_LENGTH = 2;

    /** The SQLSTATE classes JDBC throws as a {@link SQLSyntaxErrorException}: class 42, and 2A and 37 of old. */
    private static final java.util.Set<String> SYNTAX_CLASSES = java.util.Set.of("42", "2A", "37");

    /** The SQLSTATE class of a connection exception. */
    private static final String CONNECTION_CLASS = "08";

    /** The SQLSTATE class of invalid authorization. */
    private static final String AUTHORIZATION_CLASS = "28";

    /** The SQLSTATE of a connection the server rejected for now: connect again, as during a reopen. */
    static final String REJECTED = "08004";

    /** The SQLSTATE of a login refused while the database is opened again in place: it passes once open. */
    static final String REOPENING = "08T02";

    /** The SQLSTATE of a value that cannot be converted: invalid character value for cast. */
    static final String INVALID_CAST = "22018";

    private Errors() {}

    /**
     * What JDBC has and the driver does not: SQLCODE -900, SQLSTATE 0A000.
     *
     * @param what what is not supported
     * @return the failure
     */
    static TurborelException unsupported(String what) {
        return Failures.beyond("[DESIGN] D2 " + what + " is not supported");
    }

    /**
     * The program's misuse of the JDBC interface: SQLCODE -910, SQLSTATE TB910.
     *
     * @param why what was wrong
     * @return the failure
     */
    static TurborelException misuse(String why) {
        return Failures.misuse("[DESIGN] D2 " + why);
    }

    /**
     * A value that cannot be read or sent as asked: SQLCODE -301, SQLSTATE 22018.
     *
     * @param why what was wrong
     * @return the failure
     */
    static TurborelException conversion(String why) {
        return new TurborelException(Failures.DATA_SQLCODE, INVALID_CAST, "[DESIGN] D2 " + why);
    }

    /**
     * {@code failure} as JDBC classes it: a syntax error or access rule violation, SQLSTATE class
     * 42 (and the older 2A and 37), a {@link SQLSyntaxErrorException}; a connection the server
     * rejected for now, 08004, or while its database is opened again or a replica's database made
     * anew awaits its group's state, 08T02, which connecting again may make, a {@link
     * java.sql.SQLTransientConnectionException}; any other connection exception, class 08, or a
     * server gone, TBS01 or TBR04, a {@link java.sql.SQLNonTransientConnectionException}; invalid
     * authorization, class 28, a {@link java.sql.SQLInvalidAuthorizationSpecException}, decided by
     * the SQLSTATE alone; a
     * transaction rolled back, class 40, a {@link java.sql.SQLTransactionRollbackException}: each of its SQLSTATE, vendor code and message,
     * its cause the failure itself, which carries all of it (RULES.md D9); another as it is.
     *
     * @param failure the failure
     * @return the failure to throw
     */
    static SQLException classed(SQLException failure) {
        String state = String.valueOf(failure.getSQLState());
        if (!(failure instanceof TurborelException)) {
            return failure;
        }
        String of = state.substring(0, Math.min(CLASS_LENGTH, state.length()));
        if (SYNTAX_CLASSES.contains(of)) {
            return new SQLSyntaxErrorException(failure.getMessage(), state, failure.getErrorCode(), failure);
        } else if (of.equals(AUTHORIZATION_CLASS)) {
            return new java.sql.SQLInvalidAuthorizationSpecException(
                    failure.getMessage(), state, failure.getErrorCode(), failure);
        } else if (com.turborel.jdbc.internal.codec.Failure.rolledBack(state)) {
            return new java.sql.SQLTransactionRollbackException(
                    failure.getMessage(), state, failure.getErrorCode(), failure);
        } else if (state.equals(REJECTED) || state.equals(REOPENING)) {
            return new java.sql.SQLTransientConnectionException(
                    failure.getMessage(), state, failure.getErrorCode(), failure);
        } else if (of.equals(CONNECTION_CLASS) || com.turborel.jdbc.internal.codec.Failure.gone(state)) {
            return new java.sql.SQLNonTransientConnectionException(
                    failure.getMessage(), state, failure.getErrorCode(), failure);
        }
        return failure;
    }

    /**
     * The chain of warnings {@code conditions} are, each a {@link SQLWarning} of its SQLSTATE, its
     * SQLCODE the vendor code.
     *
     * @param conditions the conditions, in order
     * @return the first warning, the rest chained to it, or none
     */
    static @Nullable SQLWarning warnings(List<TurborelException> conditions) {
        SQLWarning first = null;
        for (TurborelException each : conditions) {
            SQLWarning warning = new SQLWarning(each.getMessage(), each.getSQLState(), each.getErrorCode());
            if (first == null) {
                first = warning;
            } else {
                first.setNextWarning(warning);
            }
        }
        return first;
    }
}
