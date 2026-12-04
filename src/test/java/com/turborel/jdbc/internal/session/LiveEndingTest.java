package com.turborel.jdbc.internal.session;

import static com.turborel.jdbc.internal.session.LiveStatementsTest.connected;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.turborel.jdbc.TurborelException;
import com.turborel.jdbc.internal.auth.Trust;
import com.turborel.jdbc.internal.codec.Request;
import com.turborel.jdbc.internal.codec.Value;
import com.turborel.jdbc.testing.LiveServer;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/** How the server ends a connection, on a live server ([PROTOCOL The end of a connection]). */
@EnabledIfEnvironmentVariable(named = LiveServer.VARIABLE, matches = ".+")
class LiveEndingTest {
    private static byte[] frames(Request... requests) throws TurborelException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (Request each : requests) {
            out.writeBytes(each.encode());
        }
        return out.toByteArray();
    }

    /**
     * Verifies: [PROTOCOL The end of a connection] after a Terminate the server ends the
     * connection, the requests pipelined behind it not run: the client reads the end of the stream,
     * nothing after it, and no failure ([PROTOCOL Terminate 'X']).
     */
    @Test
    void aTerminateWithRequestsBehindIt() throws TurborelException, IOException {
        Connection c = connected();
        c.writeEncoded(frames(
                new Request.Terminate(),
                new Request.Query("VALUES 1", false, List.of(), false),
                new Request.Query("VALUES 2", false, List.of(), false)));
        assertEquals(0, c.wire().rest(1 << 16).length, "nothing after the Terminate");
        c.close();
    }

    /**
     * Verifies: [PROTOCOL The end of a connection] a request that fails the connection, a CopyData
     * with no copy under way, with requests pipelined behind it: the client reads the server's
     * Error before the end of the stream and gives it, not a failure of its own; each request after
     * it fails as lost by that Error.
     */
    @Test
    void aFatalErrorWithRequestsBehindIt() throws TurborelException, IOException {
        Connection c = connected();
        c.writeEncoded(frames(
                new Request.CopyData(List.of(List.of(Value.NULL))),
                new Request.Query("VALUES 1", false, List.of(), false),
                new Request.Query("VALUES 2", false, List.of(), false)));
        TurborelException failed =
                assertThrows(TurborelException.class, () -> c.statements().queryReply());
        assertTrue(c.isLost());
        assertTrue(
                String.valueOf(failed.getMessage()).contains("CopyData"), "the server's own: " + failed.getMessage());
        assertEquals(-919, failed.sqlcode());
        TurborelException after =
                assertThrows(TurborelException.class, () -> c.statements().query("VALUES 3"));
        assertEquals(failed.getMessage(), after.getMessage(), "each request after it lost by that Error");
        c.close();
    }

    /**
     * Verifies: [PROTOCOL A refusal before Hello] a connection past SERVER.MAX_CONNECTIONS is
     * refused before its Hello is read, by one Error read before the end of the stream (SQLSTATE
     * 08004), its Hello in flight or not.
     */
    @Test
    void aRefusalPastTheConnections() throws TurborelException, IOException {
        try (Connection owner = connected()) {
            owner.setAutocommit(true);
            owner.statements().query("SET DATABASE SERVER.MAX_CONNECTIONS = 1");
            try {
                TurborelException refused = assertThrows(
                        TurborelException.class,
                        () -> Connect.local(LiveServer.get().socket(), "ann", new Trust()));
                assertEquals("08004", refused.getSQLState(), refused.getMessage());
            } finally {
                owner.statements().query("SET DATABASE SERVER.MAX_CONNECTIONS TO DEFAULT");
            }
        }
    }

    /**
     * Verifies: [PROTOCOL The end of a connection] a server that takes TCP over TLS alone refuses a
     * client in the clear before its Hello with one Error, read before the end of the stream and
     * given (SQLSTATE 08004); over TLS it is served ([PROTOCOL A refusal before Hello]).
     */
    @Test
    void aTlsOnlyServerRefusesAClientInTheClear() throws TurborelException, IOException {
        LiveServer tls = LiveServer.tlsOnly();
        TurborelException refused = assertThrows(
                TurborelException.class, () -> Connect.tcp(LiveServer.HOST, tls.port(), "ann", new Trust()));
        assertEquals("08004", refused.getSQLState(), refused.getMessage());
        try (Connection secured = Connect.tls(
                LiveServer.HOST,
                tls.port(),
                "localhost",
                com.turborel.jdbc.internal.tls.TlsConfig.trusting(
                        tls.certificates().authority()),
                new Login("ann", new Trust()))) {
            assertEquals("ANN", secured.authorization());
        }
    }
}
