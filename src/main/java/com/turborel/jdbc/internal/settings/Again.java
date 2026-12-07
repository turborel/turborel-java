package com.turborel.jdbc.internal.settings;

import com.turborel.jdbc.TurborelException;
import java.time.Duration;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Connecting again to a server whose database is opened again in place ([CLIENT Several servers],
 * *(extension)*). Such a server refuses a login with SQLSTATE 08T02 until the database is open, as
 * its node starts, is deposed or takes over, and then takes it; so does a replica's server whose
 * database was made anew, or whose log was lost, until its group's state is installed. So a round of the hosts that kept
 * none, one of them refusing so, is made again within the connect timeout. Each wait is the longer
 * of twice the one before and the time the round took, so the rounds cost the server no more than
 * half the time, and the last wait ends by the timeout. With no connect timeout there is no bound to
 * keep, and no round is made again. As Turborel's {@code client/src/failover/again.rs}.
 */
final class Again {
    /**
     * The shortest wait between rounds: a round a clock measures as 0, as a coarse one may, would
     * keep every wait 0 by doubling it, and the rounds would spin.
     */
    static final Duration FLOOR = Duration.ofMillis(1);

    /** The SQLSTATE of a login refused while the database is opened again. */
    static final String REOPENING = "08T02";

    private Again() {}

    /**
     * Whether {@code failure} refuses a login while the database is opened again, or a replica's
     * database made anew awaits its group's state.
     *
     * @param failure the failure
     * @return whether it is to be made again once the database is open
     */
    static boolean reopening(TurborelException failure) {
        return REOPENING.equals(failure.getSQLState());
    }

    /**
     * The wait before the next round, after one that took {@code round} and the wait {@code
     * before}: the longer of twice {@code before} and {@code round}, and at least {@link #FLOOR}.
     * The rounds are timed by {@code System.nanoTime}, a monotonic clock of fine resolution.
     *
     * @param before the wait before it
     * @param round how long the round took
     * @return the wait
     */
    static Duration pause(Duration before, Duration round) {
        Duration doubled = before.plus(before);
        Duration longer = doubled.compareTo(round) >= 0 ? doubled : round;
        return longer.compareTo(FLOOR) >= 0 ? longer : FLOOR;
    }

    /**
     * Whether the round that {@code tried} is made again after waiting {@code pause}: a host refused
     * for a reopen, and the wait ends within {@code limit} of the first round's start, {@code spent}
     * ago.
     *
     * @param tried each host's failure in the round
     * @param spent how long since the first round began
     * @param pause the wait before the next round
     * @param limit the connect timeout, or none
     * @return whether to make it again
     */
    static boolean again(List<TurborelException> tried, Duration spent, Duration pause, @Nullable Duration limit) {
        boolean within = limit != null && spent.plus(pause).compareTo(limit) < 0;
        return within && tried.stream().anyMatch(Again::reopening);
    }
}
