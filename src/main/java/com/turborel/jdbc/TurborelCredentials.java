package com.turborel.jdbc;

import com.turborel.jdbc.internal.tls.Credentials;
import com.turborel.jdbc.internal.tls.TlsConfig;
import java.security.KeyStore;
import java.sql.SQLException;
import java.util.List;

/**
 * A client certificate chain and key held in memory *(extension)*, which a {@link
 * TurborelDataSource} presents in place of the files of {@code tls_certificate} and {@code
 * tls_key}, for the mechanism {@code certificate} ([CLIENT A certificate held in memory]): read
 * from a key store, as the platform's keychain or a PKCS #12 file loaded into memory gives one, or
 * from PEM or DER, never written to a file, and named by no setting or URL. Its key is checked to
 * be the first certificate's. {@link #replace} renews it for the connections made after, as of a
 * certificate that lives a short while (RULES.md D17).
 */
public final class TurborelCredentials {
    private final Credentials held;

    private TurborelCredentials(Credentials held) {
        this.held = held;
    }

    /**
     * The credentials of a key entry of a key store, its chain the client's own certificate first.
     *
     * @param store the store, loaded
     * @param alias the entry's alias
     * @param password the entry's password
     * @return the credentials
     * @throws SQLException SQLSTATE 08001 of an alias of no key entry, a chain of no certificate,
     *     or a key not the first certificate's
     */
    public static TurborelCredentials of(KeyStore store, String alias, char[] password) throws SQLException {
        return new TurborelCredentials(new Credentials(TlsConfig.Identity.fromKeyStore(store, alias, password)));
    }

    /**
     * The credentials of a certificate chain and key as PEM, the key PKCS #8, PKCS #1 or SEC 1.
     *
     * @param chain the chain's PEM, the client's own certificate first
     * @param key the key's PEM
     * @return the credentials
     * @throws SQLException SQLSTATE 08001 as {@link #of(KeyStore, String, char[])}'s, or of text
     *     that cannot be read
     */
    public static TurborelCredentials fromPem(String chain, String key) throws SQLException {
        return new TurborelCredentials(new Credentials(TlsConfig.Identity.fromPem(chain, key)));
    }

    /**
     * The credentials of certificates and a key as DER, the key PKCS #8, PKCS #1 or SEC 1.
     *
     * @param chain each certificate's DER, the client's own first
     * @param key the key's DER
     * @return the credentials
     * @throws SQLException SQLSTATE 08001 as {@link #fromPem}'s
     */
    public static TurborelCredentials fromDer(List<byte[]> chain, byte[] key) throws SQLException {
        return new TurborelCredentials(new Credentials(TlsConfig.Identity.fromDer(chain, key)));
    }

    /**
     * Puts the key entry of a key store in place, for the connections made after; those made go
     * on with the identity they presented.
     *
     * @param store the store, loaded
     * @param alias the entry's alias
     * @param password the entry's password
     * @throws SQLException SQLSTATE 08001 as {@link #of(KeyStore, String, char[])}'s, the
     *     identity in place kept
     */
    public void replace(KeyStore store, String alias, char[] password) throws SQLException {
        held.replace(TlsConfig.Identity.fromKeyStore(store, alias, password));
    }

    /** What the settings present. */
    Credentials held() {
        return held;
    }

    /** Names no part of the identity: its key is never shown. */
    @Override
    public String toString() {
        return held.toString();
    }
}
