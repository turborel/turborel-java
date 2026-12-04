package com.turborel.jdbc.testing;

import java.io.IOException;
import java.io.InputStream;
import java.net.Socket;

/**
 * How the tests' fake servers end a connection, as Turborel's server does ([PROTOCOL The end of a
 * connection]): after its last reply, it shuts down its side, reads and throws away what the
 * client still sends, until the client closes, 64 KiB are read or one second passes, and closes.
 */
public final class Ending {
    /** The most a server reads of what a client still sends. */
    private static final int MOST = 64 * 1024;

    /** How long it reads, in milliseconds. */
    private static final int WITHIN_MS = 1000;

    private Ending() {}

    /**
     * Ends {@code accepted} after its last reply: its side shut down, the client's bytes read
     * for a while, and closed.
     *
     * @param accepted the connection
     */
    public static void end(Socket accepted) {
        try (accepted) {
            accepted.shutdownOutput();
            accepted.setSoTimeout(WITHIN_MS);
            InputStream in = accepted.getInputStream();
            byte[] buffer = new byte[MOST];
            int read = 0;
            int n = 0;
            while (read < MOST && n >= 0) {
                n = in.read(buffer, read, MOST - read);
                read += Math.max(n, 0);
            }
        } catch (IOException over) {
            // The client closed, reset, or kept sending past the second: the socket is closed.
        }
    }
}
