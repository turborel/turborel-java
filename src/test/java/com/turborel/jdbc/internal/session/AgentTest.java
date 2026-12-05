package com.turborel.jdbc.internal.session;

import static com.turborel.jdbc.internal.session.Script.after;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.turborel.jdbc.TurborelException;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** An SQL-agent over connections the test scripts ([CLIENT The SQL-agent]). */
class AgentTest {
    private final List<String> asked = new ArrayList<>();

    private Connection scripted(@Nullable String server, @Nullable String user) throws TurborelException {
        asked.add(server + "/" + user);
        return after(List.of());
    }

    private static String completed(Outcome outcome) {
        return ((Outcome.Done) outcome).completed().sqlstate();
    }

    /**
     * Verifies: [CLIENT The SQL-agent] a name's and a user's spaces are trimmed, a name read as an
     * identifier, so 'c1' and ' C1 ' are one connection; a delimited name keeps its case; a user
     * that is no authorization identifier is refused (SQLSTATE 28000).
     */
    @Test
    void namesAreTrimmedAndReadAsIdentifiers() throws TurborelException {
        Agent agent = new Agent(this::scripted);
        assertEquals("00000", completed(agent.query("CONNECT TO ' srv ' AS ' c1 ' USER ' ann '")));
        assertEquals(List.of("srv/ann"), asked);
        assertEquals("C1", agent.currentName());
        assertEquals(
                "08002",
                assertThrows(TurborelException.class, () -> agent.query("CONNECT TO 's' AS 'C1'"))
                        .getSQLState());
        assertEquals(
                "28000",
                assertThrows(TurborelException.class, () -> agent.query("CONNECT TO 's' AS 'c2' USER '\"x'"))
                        .getSQLState());
        assertEquals(
                "2E000",
                assertThrows(TurborelException.class, () -> agent.query("CONNECT TO 's' AS '1x'"))
                        .getSQLState());
        agent.query("SET CONNECTION ' c1 '");
        assertEquals("C1", agent.currentName());
        assertEquals(
                "08003",
                assertThrows(TurborelException.class, () -> agent.query("SET CONNECTION 'c 2'"))
                        .getSQLState());
        assertEquals(
                "42000",
                assertThrows(TurborelException.class, () -> agent.query("SET CONNECTION 7"))
                        .getSQLState());
        assertTrue(agent.connectionStatement("VALUES 1") == null);
    }

    /**
     * Verifies: [CLIENT The SQL-agent] a connection that cannot be ended is a warning of DISCONNECT
     * (SQLSTATE 01002), the connection gone still; ending the agent ends every connection, giving
     * the first failure; a connection lost is the current one's state.
     */
    @Test
    void endingAConnectionThatFailsIsAWarning() throws TurborelException {
        Agent agent = new Agent(this::scripted);
        agent.query("CONNECT TO DEFAULT");
        agent.current().close();
        assertTrue(agent.isLost());
        assertEquals("01002", completed(agent.query("DISCONNECT CURRENT")));
        assertNull(agent.currentConnection());
        agent.query("CONNECT TO 'a' AS 'a'");
        agent.query("CONNECT TO 'b' AS 'b'");
        agent.current().close();
        TurborelException first = assertThrows(TurborelException.class, agent::terminate);
        assertEquals("08006", first.getSQLState());
        assertNull(agent.currentConnection());
        assertNull(agent.currentName());
        Agent quiet = Agent.connected(this::scripted, after(List.of()));
        quiet.terminate();
        Agent refused = new Agent((server, user) -> {
            throw new TurborelException(-104, "28000", "no");
        });
        TurborelException rejected = assertThrows(TurborelException.class, () -> refused.query("CONNECT TO DEFAULT"));
        assertEquals("08004", rejected.getSQLState());
        assertEquals(-919, rejected.getErrorCode());
    }

    /**
     * Verifies: [CLIENT The SQL-agent] CONNECT of a connection name in use is refused with SQLSTATE
     * 08002, and SET CONNECTION or DISCONNECT of a name not open with 08003, each the program's
     * other connections kept, the current one still current and none lost.
     */
    @Test
    void aNameInUseOrNotOpenIsRefusedTheOthersKept() throws TurborelException {
        Agent agent = new Agent(this::scripted);
        agent.query("CONNECT TO 'a' AS 'a'");
        agent.query("CONNECT TO 'b' AS 'b'");
        Connection a = assertConnection(agent, "a");
        Connection b = assertConnection(agent, "b");
        for (String refused : List.of("CONNECT TO 'x' AS 'a'", "CONNECT TO 'x' AS 'B'")) {
            TurborelException inUse = assertThrows(TurborelException.class, () -> agent.query(refused));
            assertEquals("08002", inUse.getSQLState(), refused);
        }
        for (String refused : List.of("SET CONNECTION 'c'", "DISCONNECT 'c'")) {
            TurborelException none = assertThrows(TurborelException.class, () -> agent.query(refused));
            assertEquals("08003", none.getSQLState(), refused);
        }
        assertEquals("B", agent.currentName());
        assertTrue(!a.isLost() && !b.isLost(), "the other connections kept");
        agent.query("SET CONNECTION 'a'");
        assertTrue(agent.current() == a);
        agent.terminate();
    }

    /** {@code name}'s connection, made current to reach it. */
    private static Connection assertConnection(Agent agent, String name) throws TurborelException {
        agent.query("SET CONNECTION '" + name + "'");
        return agent.current();
    }
}
