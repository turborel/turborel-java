package com.turborel.jdbc.internal.settings;

import com.turborel.jdbc.TurborelException;
import com.turborel.jdbc.internal.codec.Broken;
import com.turborel.jdbc.internal.tls.Credentials;
import com.turborel.jdbc.internal.tls.Pem;
import com.turborel.jdbc.internal.tls.Roots;
import com.turborel.jdbc.internal.tls.TlsConfig;
import java.nio.file.Path;
import java.security.KeyStore;
import org.jspecify.annotations.Nullable;

/**
 * TLS by mode ([CLIENT TLS by mode]): the client's TLS for each {@link TlsMode}. {@code prefer}
 * and {@code require} encrypt and check that the server holds the key of the certificate it
 * presents, but not who signed it, so they keep out an eavesdropper and not a server in the
 * middle; {@code verify-ca} checks the certificate against the authorities trusted, not its name;
 * {@code verify-full} checks both. Each presents the client's certificate if one is given. As
 * Turborel's {@code client/src/tls/modes.rs}.
 */
final class Modes {
    private Modes() {}

    /**
     * The client's TLS of {@code mode}, trusting and presenting what {@code files} name: none of
     * {@link TlsMode#DISABLE}.
     *
     * @param mode the mode
     * @param files the files
     * @param held a certificate chain and key held in memory, presented in place of the files, or
     *     none
     * @return the TLS, or none
     * @throws TurborelException a connection failure if a file cannot be read, {@code verify-ca} or
     *     {@code verify-full} is asked for with no authority trusted, or the JDK cannot make it
     */
    static @Nullable TlsConfig config(TlsMode mode, TlsFiles files, @Nullable Credentials held)
            throws TurborelException {
        return switch (mode) {
            case DISABLE -> null;
            case PREFER, REQUIRE -> TlsConfig.unchecked(identity(files, held));
            case VERIFY_CA -> TlsConfig.of(trusted(files, mode), identity(files, held), false);
            case VERIFY_FULL -> TlsConfig.of(trusted(files, mode), identity(files, held), true);
        };
    }

    /**
     * The authorities {@code files} trust; none named, a refusal that says how to go on, as the
     * default {@code verify-full} refuses one (RULES.md D19), in Turborel's client's words.
     */
    private static KeyStore trusted(TlsFiles files, TlsMode mode) throws TurborelException {
        if (files.roots() == null && !files.systemRoots()) {
            throw Broken.connection("[DESIGN] no certificate authority is trusted, and tls_mode " + mode.word()
                    + " verifies the server's certificate: name the PEM file of the authority that signed it by"
                    + " tls_roots (the turborel command's --tls FILE), or trust the platform's by tls_system_roots"
                    + " (--tls-system-roots), or choose a weaker tls_mode knowingly (--tls-mode), as require, which"
                    + " encrypts without verifying, or disable, which is plain TCP");
        }
        return Roots.of(files.roots(), files.systemRoots(), System::getenv);
    }

    /** The identity held in memory, else the one {@code files} name: none if they name no certificate. */
    private static TlsConfig.@Nullable Identity identity(TlsFiles files, @Nullable Credentials held)
            throws TurborelException {
        if (held != null) {
            return held.identity();
        }
        Path chain = files.certificate();
        if (chain == null) {
            return null;
        }
        Path key = files.key();
        if (key == null) {
            throw Broken.connection(
                    "[CLIENT TLS by mode] a client certificate is presented with its key, and none is named");
        }
        return new TlsConfig.Identity(Pem.certificates(chain), Pem.privateKey(key));
    }
}
