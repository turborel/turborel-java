package com.turborel.jdbc.internal.settings;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.turborel.jdbc.TurborelException;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Connecting again to a server whose database is opened again ([CLIENT Several servers]). */
class AgainTest {
    private static TurborelException of(String sqlstate) {
        return new TurborelException(-919, sqlstate, "refused");
    }

    /**
     * Verifies: [CLIENT Several servers] a round is made again only if a host refused for a reopen,
     * by its SQLSTATE 08T02 alone, and the wait ends within the connect timeout; never with no
     * timeout, nor for another refusal, as one past a limit or one not to be retried; each wait
     * doubles, or is the round's time if that is longer, as turborel-client's again.rs.
     */
    @Test
    void aRoundRefusedForAReopenIsMadeAgainWithinTheTimeout() {
        Duration second = Duration.ofSeconds(1);
        List<TurborelException> reopened = List.of(of("08004"), of("08T02"));
        assertTrue(Again.again(reopened, second, second, second.multipliedBy(3)));
        assertFalse(
                Again.again(reopened, second.multipliedBy(2), second, second.multipliedBy(3)),
                "it would end at the timeout");
        assertFalse(Again.again(reopened, Duration.ZERO, Duration.ZERO, null), "no bound to keep");
        for (String other : List.of("08004", "08T01", "08006")) {
            assertFalse(Again.again(List.of(of(other)), Duration.ZERO, Duration.ZERO, second), other);
        }
        assertEquals(Duration.ofMillis(3), Again.pause(Duration.ZERO, Duration.ofMillis(3)), "the round's time first");
        assertEquals(Duration.ofMillis(6), Again.pause(Duration.ofMillis(3), Duration.ofMillis(1)), "then doubled");
        assertEquals(
                Duration.ofMillis(20),
                Again.pause(Duration.ofMillis(6), Duration.ofMillis(20)),
                "or the round's, if longer");
    }

    /**
     * Verifies: [CLIENT Several servers] a round a clock measures as 0 waits {@link Again#FLOOR}, 1
     * ms, not 0, and the waits after it double from there, so the rounds never spin.
     */
    @Test
    void aRoundMeasuredAsZeroStillWaits() {
        Duration first = Again.pause(Duration.ZERO, Duration.ZERO);
        assertEquals(Duration.ofMillis(1), first);
        assertEquals(Duration.ofMillis(2), Again.pause(first, Duration.ZERO));
        assertEquals(Duration.ofMillis(4), Again.pause(Duration.ofMillis(2), Duration.ZERO));
    }
}
