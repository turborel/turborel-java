package com.turborel.jdbc.internal.session;

import com.turborel.jdbc.TurborelException;
import com.turborel.jdbc.internal.codec.Reply;
import com.turborel.jdbc.internal.codec.Request;

/**
 * A server's refusal of a connection before its Hello ([PROTOCOL A refusal before Hello]): one
 * past SERVER.MAX_CONNECTIONS is sent one Error, with no tail, and closed, so a Hello written after
 * may fail to be written. The client then reads the one frame and gives its Error, as Turborel's
 * client does.
 */
final class Refusal {
    private Refusal() {}

    /**
     * Sends a connection's Hello; one that cannot be written loses the connection, with the
     * server's Error if it sent one before it closed.
     *
     * @param connection the connection
     * @param hello its Hello
     * @throws TurborelException the failure that lost the connection
     */
    static void hello(Connection connection, Request hello) throws TurborelException {
        try {
            connection.wire().write(hello.encode(), null);
        } catch (TurborelException writeFailed) {
            throw connection.lostBy(beforeHello(connection.wire(), connection.maxBody(), writeFailed));
        }
    }

    /**
     * The failure of a Hello that could not be written: the server's Error, if it sent one before
     * it closed, else the write's own failure.
     *
     * @param wire the connection's wire
     * @param maxBody the longest body taken
     * @param writeFailed why the Hello could not be written
     * @return the failure to give
     */
    static TurborelException beforeHello(Wire wire, int maxBody, TurborelException writeFailed) {
        try {
            if (wire.receive(maxBody, false) instanceof Reply.Error error) {
                return error.failure().toException();
            }
        } catch (TurborelException none) {
            writeFailed.addSuppressed(none);
        }
        return writeFailed;
    }
}
