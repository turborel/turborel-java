package com.turborel.jdbc.internal.session;

/**
 * What keeps a late Cancel from cancelling another statement ([PROTOCOL Cancel 'Z'], RULES.md
 * D25). Cancel names only the session's key, so it cancels whatever statement the session runs as
 * it arrives. The gate notes the statement the program runs, by a generation, and each Cancel in
 * flight: a Cancel of a generation is sent only while that generation runs, and the connection
 * sends no request, whatever it is, until every Cancel in flight has been applied, which the
 * server's close of the cancelling connection says. A Cancel that arrives as its statement has
 * ended finds the session idle, which the server ignores, never the next statement.
 */
public final class CancelGate {
    /** A claim of any generation, as a Cancel the program sends itself. */
    public static final long ANY = -1;

    private long generation;
    private long running;
    private Object owner = this;
    private int inFlight;

    /**
     * Notes a statement of {@code by} begun, giving its generation.
     *
     * @param by what runs it, as a JDBC statement
     * @return its generation
     */
    public synchronized long begin(Object by) {
        running = ++generation;
        owner = by;
        return running;
    }

    /**
     * Notes the statement of {@code generation} ended.
     *
     * @param ended its generation
     */
    public synchronized void end(long ended) {
        if (running == ended) {
            running = 0;
            owner = this;
        }
    }

    /**
     * The generation of the statement {@code by} runs now, 0 if it runs none.
     *
     * @param by what may run one
     * @return its generation, or 0
     */
    @SuppressWarnings("ReferenceEquality") // the very object that began it, whatever its equals says
    public synchronized long runningOf(Object by) {
        return owner == by ? running : 0;
    }

    /** Claims a Cancel of {@code wanted}, or of {@link #ANY}: whether that generation runs, the Cancel then in flight. */
    synchronized boolean claim(long wanted) {
        if (wanted != ANY && (wanted == 0 || running != wanted)) {
            return false;
        }
        inFlight++;
        return true;
    }

    /** Notes a Cancel applied, or given up. */
    synchronized void release() {
        inFlight--;
        notifyAll();
    }

    /** Waits until no Cancel is in flight, as a request is about to be sent; an interrupt kept for later. */
    synchronized void settle() {
        boolean interrupted = false;
        while (inFlight > 0) {
            try {
                wait();
            } catch (InterruptedException e) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }
}
