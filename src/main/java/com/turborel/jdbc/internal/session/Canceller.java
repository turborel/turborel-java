package com.turborel.jdbc.internal.session;

import com.turborel.jdbc.TurborelException;
import com.turborel.jdbc.internal.codec.CancelKey;
import com.turborel.jdbc.internal.codec.Request;
import com.turborel.jdbc.internal.transport.Duplex;
import com.turborel.jdbc.internal.transport.Io;
import com.turborel.jdbc.internal.transport.Target;
import com.turborel.jdbc.internal.transport.Timeouts;
import java.io.IOException;
import java.io.OutputStream;
import java.time.Duration;

/**
 * What cancels the statement a connection runs, from any thread ([PROTOCOL Cancel 'Z'], [CLIENT
 * Running statements]): a new connection to the same server, made as the first was, whose first
 * and only message is Cancel with the key the first's Ready gave. The statement fails with SQLCODE
 * -920, SQLSTATE TB920; a cancel as nothing runs does nothing. As Turborel's {@code
 * client/src/cancel.rs}. It never shows its key.
 */
public final class Canceller {
    /** The most a cancel reads of the server before it closes: nothing is expected. */
    private static final int MOST_READ = 1;

    private final Target target;
    private final CancelKey key;
    private final CancelGate gate;

    /** The key it cancels by, which no one else is shown: for the session's tests to compare. */
    CancelKey key() {
        return key;
    }

    Canceller(Target target, CancelKey key, CancelGate gate) {
        this.target = target;
        this.key = key;
        this.gate = gate;
    }

    /**
     * Cancels the statement of {@code generation} if its connection runs it still, as a timeout or
     * a JDBC statement's {@code cancel} does: sent only then, and the connection sending no request
     * until it is applied, so it never cancels another statement (RULES.md D25).
     *
     * @param generation what {@link CancelGate#begin} gave
     * @return whether a Cancel was sent
     * @throws TurborelException as {@link #cancel}
     */
    public boolean cancelIf(long generation) throws TurborelException {
        return claimed(generation, Timeouts.CANCEL_WITHIN);
    }

    /**
     * Cancels the statement its connection runs, if one runs, giving up after 10 seconds.
     *
     * @throws TurborelException a connection failure if the server cannot be reached, or does not
     *     answer in time
     */
    public void cancel() throws TurborelException {
        cancelWithin(Timeouts.CANCEL_WITHIN);
    }

    /**
     * Cancels as {@link #cancel} does, waiting at most {@code limit} for each step.
     *
     * @param limit the longest each step waits
     * @throws TurborelException as {@link #cancel}
     */
    public void cancelWithin(Duration limit) throws TurborelException {
        claimed(CancelGate.ANY, limit);
    }

    /** Sends a Cancel if the gate grants {@code generation}, the connection's requests held until it is applied. */
    private boolean claimed(long generation, Duration limit) throws TurborelException {
        if (!gate.claim(generation)) {
            return false;
        }
        try {
            sent(limit);
            return true;
        } finally {
            gate.release();
        }
    }

    /** Sends the Cancel and waits for the server to close the connection, as it has applied it. */
    private void sent(Duration limit) throws TurborelException {
        Duplex duplex = target.opened(limit).duplex();
        try {
            OutputStream out = duplex.output();
            out.write(new Request.Cancel(key).encode());
            out.flush();
            // The server closes the connection, saying nothing.
            byte[] said = duplex.input().readNBytes(MOST_READ);
            while (said.length > 0) {
                said = duplex.input().readNBytes(MOST_READ);
            }
        } catch (IOException e) {
            throw Io.failed("cancel", e);
        } finally {
            duplex.close();
        }
    }

    /** Never the key. */
    @Override
    public String toString() {
        return "Canceller(..)";
    }
}
