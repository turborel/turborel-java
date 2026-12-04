package com.turborel.jdbc.internal.session;

import static com.turborel.jdbc.internal.session.LiveStatementsTest.connected;
import static com.turborel.jdbc.internal.session.LiveStatementsTest.rows;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.turborel.jdbc.TurborelException;
import com.turborel.jdbc.internal.auth.Password;
import com.turborel.jdbc.internal.codec.Value;
import com.turborel.jdbc.internal.transport.Target;
import com.turborel.jdbc.internal.transport.Timeouts;
import com.turborel.jdbc.testing.LiveServer;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** The database and role a connection names as it opens, on a live server ([PROTOCOL Hello 'H']). */
@EnabledIfEnvironmentVariable(named = LiveServer.VARIABLE, matches = ".+")
class LiveRolesTest {
    private static final Password BOB = new Password("bob's");

    /** Runs each statement as the owner, each its own transaction; one that fails, as a user made already, passed. */
    private static void asOwner(String... statements) throws TurborelException, IOException {
        try (Connection owner = connected()) {
            owner.setAutocommit(true);
            for (String sql : statements) {
                try {
                    owner.statements().query(sql);
                } catch (TurborelException made) {
                    // Made by another test of the run, or so already.
                }
            }
        }
    }

    private static Value role(Connection c) throws TurborelException {
        return rows(c.statements().query("VALUES CURRENT_ROLE")).get(0).get(0);
    }

    private static Connection bob(Offer offer) throws TurborelException, IOException {
        return Connect.to(new Target.Local(LiveServer.get().socket()), "bob", BOB, Timeouts.DEFAULT, offer);
    }

    /**
     * Verifies: [PROTOCOL Hello 'H'] tag 22 names the role the session sets as it begins, as SET
     * ROLE would, before Ready; a Reset sets it again ([PROTOCOL Reset 'W']); a ChangeUser's tag 22
     * names a role for the new session ([PROTOCOL ChangeUser 'U']); a role not granted refuses the
     * login with SQLSTATE 0P000.
     */
    @Test
    void theRoleNamedIsSetAsTheSessionBegins() throws TurborelException, IOException {
        asOwner(
                "CREATE USER BOB WITH PASSWORD 'bob''s'",
                "CREATE ROLE ROLE_CLERK",
                "CREATE ROLE ROLE_UNGRANTED",
                "GRANT ROLE_CLERK TO BOB");
        try (Connection c = bob(Offer.standard().role("role_clerk"))) {
            c.setAutocommit(true);
            assertEquals(new Value.Text("ROLE_CLERK"), role(c), "read as an identifier");
            c.statements().query("SET ROLE NONE");
            assertEquals(Value.NULL, role(c));
            c.controls().reset();
            assertEquals(new Value.Text("ROLE_CLERK"), role(c), "set again by Reset");
        }
        TurborelException refused =
                assertThrows(TurborelException.class, () -> bob(Offer.standard().role("ROLE_UNGRANTED")));
        assertEquals("0P000", refused.getSQLState(), refused.getMessage());
        try (Connection c =
                Connect.local(LiveServer.get().socket(), "ann", new com.turborel.jdbc.internal.auth.Trust())) {
            c.controls().changeUser("bob", BOB, "ROLE_CLERK");
            assertEquals("BOB", c.authorization());
            assertEquals(new Value.Text("ROLE_CLERK"), role(c));
        }
    }

    /**
     * Verifies: [PROTOCOL Opening a connection] a user's default role granted no more is passed
     * over, the login taken with no role, told by a Notice of SQLSTATE 01T03 before Ready.
     */
    @Test
    void aDefaultRolePassedOverIsNoticed() throws TurborelException, IOException {
        asOwner(
                "CREATE USER BOB WITH PASSWORD 'bob''s'",
                "CREATE ROLE ROLE_GONE",
                "GRANT ROLE_GONE TO BOB",
                "ALTER USER BOB DEFAULT ROLE ROLE_GONE",
                "REVOKE ROLE_GONE FROM BOB CASCADE");
        try (Connection c = bob(Offer.standard())) {
            List<String> states =
                    c.takeNotices().stream().map(n -> n.sqlstate()).toList();
            assertTrue(states.contains("01T03"), states.toString());
            assertEquals(Value.NULL, role(c));
        } finally {
            asOwner("ALTER USER BOB NO DEFAULT ROLE");
        }
    }

    /**
     * Verifies: [PROTOCOL Hello 'H'] tag 21 names the database; one the server does not serve is
     * refused before the user is proved, SQLSTATE 08004, the connection closed.
     */
    @Test
    void aDatabaseNotServedIsRefused() throws IOException {
        TurborelException refused = assertThrows(
                TurborelException.class,
                () -> Connect.to(
                        new Target.Local(LiveServer.get().socket()),
                        "ann",
                        new com.turborel.jdbc.internal.auth.Trust(),
                        Timeouts.DEFAULT,
                        Offer.standard().database("NO_SUCH_DATABASE")));
        assertEquals("08004", refused.getSQLState(), refused.getMessage());
    }
}
