package com.turborel.jdbc;

import com.turborel.jdbc.internal.session.Outcome;
import com.turborel.jdbc.internal.session.Pipeline;
import java.sql.BatchUpdateException;
import java.sql.SQLException;
import java.util.List;

/**
 * A batch's counts ([DESIGN] D2): each request's count, or {@link java.sql.Statement#EXECUTE_FAILED};
 * a request that failed, or gave a result set, fails the batch with a {@link BatchUpdateException} of
 * every count, the first failure its cause.
 */
final class BatchCounts {
    private BatchCounts() {}

    /** The counts of {@code pipeline}'s requests, run. */
    static long[] of(Pipeline pipeline) throws SQLException {
        List<Pipeline.Piped> outcomes = pipeline.run();
        long[] counts = new long[outcomes.size()];
        SQLException first = null;
        for (int i = 0; i < counts.length; i++) {
            Pipeline.Piped each = outcomes.get(i);
            counts[i] = java.sql.Statement.EXECUTE_FAILED;
            if (each instanceof Pipeline.Piped.Done done && done.outcome() instanceof Outcome.Done count) {
                Long rows = count.completed().fields().rows();
                counts[i] = rows == null ? java.sql.Statement.SUCCESS_NO_INFO : rows;
            } else if (first == null) {
                first = each instanceof Pipeline.Piped.Failed failed
                        ? failed.failure()
                        : Errors.misuse("request " + (i + 1) + " of a batch gave a result set");
            }
        }
        if (first != null) {
            throw new BatchUpdateException(
                    first.getMessage(), first.getSQLState(), first.getErrorCode(), counts, first);
        }
        return counts;
    }
}
