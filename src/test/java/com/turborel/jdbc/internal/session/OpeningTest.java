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
}
