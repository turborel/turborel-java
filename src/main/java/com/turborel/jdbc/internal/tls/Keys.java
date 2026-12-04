package com.turborel.jdbc.internal.tls;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.PrivateKey;
import java.security.PublicKey;
import java.security.Signature;
import java.security.interfaces.RSAKey;

/** Whether a private key is the key of a certificate's public key. */
final class Keys {
    /** What is signed by the private key and verified by the public key, to prove they pair. */
    private static final byte[] PROOF = "turborel: the key of the certificate".getBytes(StandardCharsets.US_ASCII);

    private Keys() {}

    /**
     * Whether {@code key} is the private key of {@code certified}: of RSA, of the same modulus; of
     * another algorithm, a signature it makes verified by the public key.
     *
     * @param key the private key
     * @param certified the certificate's public key
     * @return whether they pair
     */
    static boolean pair(PrivateKey key, PublicKey certified) {
        if (key instanceof RSAKey rsa && certified instanceof RSAKey publicRsa) {
            return rsa.getModulus().equals(publicRsa.getModulus());
        }
        String algorithm = switch (key.getAlgorithm()) {
            case "EC" -> "SHA256withECDSA";
            case "Ed25519", "Ed448", "EdDSA" -> key.getAlgorithm();
            default -> null;
        };
        if (algorithm == null || !key.getAlgorithm().equals(certified.getAlgorithm())) {
            return false;
        }
        try {
            Signature signing = Signature.getInstance(algorithm);
            signing.initSign(key);
            signing.update(PROOF);
            byte[] signed = signing.sign();
            Signature verifying = Signature.getInstance(algorithm);
            verifying.initVerify(certified);
            verifying.update(PROOF);
            return verifying.verify(signed);
        } catch (GeneralSecurityException notAPair) {
            return false;
        }
    }
}
