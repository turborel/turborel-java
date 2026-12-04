package com.turborel.jdbc.internal.session;

import com.turborel.jdbc.TurborelException;
import com.turborel.jdbc.internal.codec.Reply;
import com.turborel.jdbc.internal.codec.Request;

/**
 * The end of a connection the server closed ([PROTOCOL The end of a connection]): it writes its
 * last reply, the Error of a refusal before or after Hello or of a request that fails the
 * connection, shuts down its side, reads what the client still sends for a while, and closes. So a
 * write that fails, of a Hello the server refused or of requests pipelined behind the one that
 * ended the connection, reads on to the end of the stream and gives the server's Error, not the
 * write's failure, as Turborel's client does ([PROTOCOL A refusal before Hello]).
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
            throw connection.lostBy(ending(connection.wire(), connection.maxBody(), writeFailed));
        }
    }

    /**
     * The failure of a write that could not be made, the server having ended the connection: its
     * Error, of the replies it sent before the end of the stream, if one came; else the write's
     * own failure.
     *
     * @param wire the connection's wire
     * @param maxBody the longest body taken
     * @param writeFailed why the write failed
     * @return the failure to give
     */
    static TurborelException ending(Wire wire, int maxBody, TurborelException writeFailed) {
        try {
            while (true) {
                if (wire.receive(maxBody, false) instanceof Reply.Error error) {
                    return error.failure().toException();
                }
            }
        } catch (TurborelException end) {
            writeFailed.addSuppressed(end);
            return writeFailed;
        }
    }
}
