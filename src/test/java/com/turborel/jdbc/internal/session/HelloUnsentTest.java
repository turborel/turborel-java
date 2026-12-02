package com.turborel.jdbc.internal.session;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.turborel.jdbc.TurborelException;
import com.turborel.jdbc.internal.auth.Trust;
import com.turborel.jdbc.internal.codec.Writer;
import com.turborel.jdbc.internal.transport.Duplex;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.time.Duration;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/**
 * Hello that cannot be written, to a server that sent its Error before reading Hello and closed:
 * the server's first frame read, and its Error the failure given.
 */
class HelloUnsentTest {
    /** The message the refusing server sends, which the failure gives exactly. */
    private static final String HELD = "the database is held: the account is suspended, call support";

    /** A stream to a server that closed: each write fails, and its reads give the bytes it sent first. */
    private static final class Closed implements Duplex {
        private final InputStream in;
        private boolean closed;

        Closed(byte[] sent) {
            this.in = new ByteArrayInputStream(sent);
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
                    throw new IOException("the server closed the connection");
                }
            };
        }

        @Override
        public void bound(@Nullable Duration within) {
            // Nothing waits on bytes given in advance.
        }

        @Override
        public void close() {
            closed = true;
        }
    }

    private static TurborelException opening(Closed stream) {
        return assertThrows(TurborelException.class, () -> Connection.open(stream, "ann", new Trust(), Offer.none()));
    }

    /**
     * Verifies: [PROTOCOL Opening a connection] a server's Error sent before it read Hello, Hello
     * then unwritable, is the failure given, its SQLSTATE 08T01 and its message exactly the
     * server's; with no Error first, the failure to write Hello is given (SQLSTATE 08006); the
     * stream is closed either way.
     */
    @Test
    void anErrorSentBeforeHelloIsGivenWhenHelloCannotBeWritten() throws TurborelException {
        Writer refusal =
                new Writer().bits32(-919).string("08T01").string(HELD).flag(false).flag(false).flag(false);
        Closed refused = new Closed(Script.frame('E', refusal));
        TurborelException failure = opening(refused);
        assertEquals("08T01", failure.getSQLState());
        assertEquals(-919, failure.getErrorCode());
        assertEquals(HELD, failure.getMessage());
        assertEquals(1, failure.getSuppressed().length, "the failure to write Hello kept with it");
        assertTrue(refused.closed);
        for (byte[] first : List.of(new byte[0], Script.ready(List.of()))) {
            Closed silent = new Closed(first);
            TurborelException unsent = opening(silent);
            assertEquals("08006", unsent.getSQLState());
            assertTrue(String.valueOf(unsent.getMessage()).contains("cannot send"), unsent.getMessage());
            assertTrue(silent.closed);
        }
    }
}
