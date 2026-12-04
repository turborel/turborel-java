package com.turborel.jdbc.internal.tls;

import java.util.concurrent.atomic.AtomicReference;

/**
 * A client certificate chain and key held in memory, which settings present in place of {@code
 * tls_certificate} and {@code tls_key} ([CLIENT A certificate held in memory]): never written to a
 * file, nor named by any setting, URI, service file or environment variable. Shared by whatever
 * holds it, so {@link #replace} puts a renewed identity in place for every connection made after,
 * those made going on with the one they presented. As Turborel's {@code tls::identity::Credentials}.
 */
public final class Credentials {
    private final AtomicReference<TlsConfig.Identity> identity;

    /**
     * Credentials of {@code identity}.
     *
     * @param identity the identity, checked as it was made
     */
    public Credentials(TlsConfig.Identity identity) {
        this.identity = new AtomicReference<>(identity);
    }

    /**
     * The identity a connection made now presents.
     *
     * @return the identity
     */
    public TlsConfig.Identity identity() {
        return identity.get();
    }

    /**
     * Puts another identity in place, for the connections made after.
     *
     * @param renewed the identity
     */
    public void replace(TlsConfig.Identity renewed) {
        identity.set(renewed);
    }

    /** Names no part of the identity: its key is never shown. */
    @Override
    public String toString() {
        return "Credentials[identity held in memory]";
    }
}
