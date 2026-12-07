package com.turborel.jdbc;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.turborel.jdbc.internal.session.Connection;
import com.turborel.jdbc.internal.session.Scripted;
import com.turborel.jdbc.internal.session.Statement;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Server statements released as the program lets go of them, over a scripted connection ([CLIENT Prepared statements]). */
class ReleasedTest {
    /**
     * Verifies: [CLIENT Prepared statements] a statement released, or still held as its owner
     * closes, is noted and deallocated before the connection next prepares, executes or queries, its cursor closed
     * first; a cursor not open (24000) or a statement the session forgot (26000) is no failure; a
     * statement removed, deallocated by its owner, is not noted again; [DESIGN] D24.
     */
    @Test
    void releasedStatementsAreDeallocatedBeforeTheNextRequest() throws TurborelException {
        Released released = new Released();
        Statement first = new Statement(1, List.of(), List.of());
        Statement second = new Statement(2, List.of(), List.of());
        Statement third = new Statement(3, List.of(), List.of());
        Released.Held held = released.held(new Object());
        held.add(first);
        held.add(second);
        held.add(third);
        held.release(first);
        held.remove(third);
        assertEquals(1, released.pending());
        held.close();
        assertEquals(2, released.pending(), "what it still held, as it closed");
        Connection c = Scripted.after(
                List.of(),
                Scripted.error(-910, "24000"),
                Scripted.complete(false),
                Scripted.complete(false),
                Scripted.error(-910, "26000"));
        released.drain(c.statements());
        assertEquals(0, released.pending());
        held.close();
        assertEquals(0, released.pending(), "noted once");
    }
}
