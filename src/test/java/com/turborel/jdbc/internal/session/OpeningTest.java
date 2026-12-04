package com.turborel.jdbc.internal.session;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.turborel.jdbc.TurborelException;
import com.turborel.jdbc.internal.auth.Trust;
import com.turborel.jdbc.internal.codec.Octets;
import com.turborel.jdbc.internal.codec.Reply;
import com.turborel.jdbc.internal.codec.Request;
import com.turborel.jdbc.internal.transport.Duplex;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Duration;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** Opening a connection: what comes before Ready, and a refusal before Hello ([PROTOCOL Opening a connection]). */
class OpeningTest {
    /** A stream the server closed, which nothing can be written to. */
    private static final class Broken extends OutputStream {
        @Override
        public void write(int b) throws IOException {
            throw new IOException("Broken pipe");
        }
    }

    /** A stream the server closed after one Error, so the Hello cannot be written. */
    private static final class Closed implements Duplex {
        private final InputStream in;

        Closed(byte[] said) {
            in = new ByteArrayInputStream(said);
        }

        @Override
        public InputStream input() {
            return in;
        }

        @Override
        public OutputStream output() {
            return new Broken();
        }

        @Override
        public void bound(@Nullable Duration within) {
            // Nothing waits on bytes given in advance.
        }

        @Override
        public void close() {
            // Nothing to close.
        }
    }

    /**
     * Verifies: [PROTOCOL A refusal before Hello] a server past its connections sends one Error
     * and closes, so the Hello cannot be written: the client reads the one frame and gives its
     * Error (SQLSTATE 08004); where none came, the write's own failure (08006).
     */
    @Test
    void aRefusalBeforeHelloIsGivenItsError() {
        TurborelException refused = assertThrows(
                TurborelException.class,
                () -> Connection.open(new Closed(Script.error(-919, "08004")), "ann", new Trust(), Offer.none()));
        assertEquals("08004", refused.getSQLState(), refused.getMessage());
        TurborelException gone = assertThrows(
                TurborelException.class,
                () -> Connection.open(new Closed(new byte[0]), "ann", new Trust(), Offer.none()));
        assertEquals("08006", gone.getSQLState(), gone.getMessage());
    }

    /**
     * Verifies: [PROTOCOL Opening a connection] a Notice before Ready, as 01T03 of the user's
     * default role passed over, is kept as any Notice is; Hello names the database (tag 21) and
     * the role (tag 22) the offer names ([PROTOCOL Hello 'H']).
     */
    @Test
    void aNoticeBeforeReadyIsKeptAndHelloNamesTheDatabaseAndRole() throws TurborelException {
        Script stream = new Script(
                Script.cat(Scripted.notice("01T03", "the default role CLERK is passed over"), Script.ready(List.of())));
        Offer offer = Offer.none().database("SALES").role("AUDITOR");
        Connection c = Connection.open(stream, "ann", new Trust(), offer);
        List<Reply.Notice> notices = c.takeNotices();
        assertEquals(1, notices.size());
        assertEquals("01T03", notices.get(0).sqlstate());
        assertArrayEquals(
                new Request.Hello("ann", "trust", Octets.EMPTY, List.of(), List.of(), "SALES", "AUDITOR").encode(),
                stream.written());
        assertTrue(offer.compressed().database() != null
                && "AUDITOR".equals(offer.attribute("a", "b").role()));
    }

    /** A stream that takes its first write, as the Hello, and fails every one after. */
    private static final class Half implements Duplex {
        private final InputStream in;
        private int writes;

        Half(byte[] said) {
            in = new ByteArrayInputStream(said);
        }

        @Override
        public InputStream input() {
            return in;
        }

        @Override
        public OutputStream output() {
            return new OutputStream() {
                @Override
                public void write(int b) throws IOException {
                    write(new byte[] {(byte) b}, 0, 1);
                }

                @Override
                public void write(byte[] b, int off, int len) throws IOException {
                    if (writes++ > 0) {
                        throw new IOException("Broken pipe");
                    }
                }
            };
        }

        @Override
        public void bound(@Nullable Duration within) {
            // Nothing waits on bytes given in advance.
        }

        @Override
        public void close() {
            // Nothing to close.
        }
    }

    /**
     * Verifies: [PROTOCOL The end of a connection] a request that cannot be written, the server
     * having ended the connection, reads on past the replies before the end and gives the server's
     * Error, as of a request that failed the connection with others pipelined behind it.
     */
    @Test
    void aWriteThatFailsGivesTheServersError() throws TurborelException {
        Connection c = Connection.open(
                new Half(Script.cat(Script.ready(List.of()), Script.complete(), Script.error(-919, "08006"))),
                "ann",
                new Trust(),
                Offer.none());
        TurborelException ended =
                assertThrows(TurborelException.class, () -> c.statements().query("VALUES 1"));
        assertEquals("refused", ended.getMessage(), "the server's Error, not the write's failure");
        assertTrue(c.isLost());
    }

    /**
     * Verifies: [PROTOCOL A refusal before Hello] a server that takes TCP over TLS alone refuses a
     * client in the clear with one Error before it reads the Hello, ending the connection as it
     * ends every one: the client reads the Error before the end and gives it.
     */
    @Test
    void aTlsOnlyServerRefusesAClientInTheClear() throws IOException, InterruptedException {
        try (java.net.ServerSocket server =
                new java.net.ServerSocket(0, 1, java.net.InetAddress.getLoopbackAddress())) {
            Thread refusing = new Thread(() -> {
                try {
                    java.net.Socket accepted = server.accept();
                    accepted.getOutputStream().write(Script.error(-919, "08004"));
                    com.turborel.jdbc.testing.Ending.end(accepted);
                } catch (IOException | TurborelException ended) {
                    // The test ended the server.
                }
            });
            refusing.start();
            TurborelException refused = assertThrows(
                    TurborelException.class,
                    () -> Connect.tcp(
                            server.getInetAddress().getHostAddress(), server.getLocalPort(), "ann", new Trust()));
            assertEquals("08004", refused.getSQLState(), refused.getMessage());
            refusing.join();
        }
    }
}
