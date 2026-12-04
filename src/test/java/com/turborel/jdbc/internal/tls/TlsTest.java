package com.turborel.jdbc.internal.tls;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.turborel.jdbc.TurborelException;
import com.turborel.jdbc.internal.auth.TlsChannel;
import com.turborel.jdbc.internal.transport.Sockets;
import com.turborel.jdbc.testing.Certificates;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.PrivateKey;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.spec.ECGenParameterSpec;
import java.time.Duration;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** PEM files, trusted authorities and TLS's handshake ([CLIENT Connecting]). */
class TlsTest {
    /** secp256r1's object identifier, 1.2.840.10045.3.1.7. */
    private static final byte[] SECP256R1 = {0x2a, (byte) 0x86, 0x48, (byte) 0xce, 0x3d, 3, 1, 7};

    private static final Duration WITHIN = Duration.ofSeconds(10);

    @TempDir
    static Path dir;

    private static Certificates certificates;

    @BeforeAll
    static void make() throws IOException {
        certificates = Certificates.make(dir.resolve("certs"));
    }

    private static Path pem(String name, String label, byte[] der) throws IOException {
        String body = Base64.getMimeEncoder(64, "\n".getBytes(StandardCharsets.US_ASCII))
                .encodeToString(der);
        return Files.writeString(
                dir.resolve(name),
                "junk before\n-----BEGIN " + label + "-----\n" + body + "\n-----END " + label + "-----\n");
    }

    private static Der.Read read(byte[] der, int tag) {
        Der.Read read = Der.expect(der, tag);
        assertNotNull(read);
        return read;
    }

    /** The body of a PKCS #8 PrivateKeyInfo's privateKey octet string [RFC 5208 §5]. */
    private static byte[] inner(byte[] pkcs8) {
        Der.Read info = Der.expect(pkcs8, Der.SEQUENCE);
        assertNotNull(info);
        Der.Read version = Der.expect(info.body(), 0x02);
        assertNotNull(version);
        Der.Read algorithm = Der.expect(version.rest(), Der.SEQUENCE);
        assertNotNull(algorithm);
        Der.Read key = Der.expect(algorithm.rest(), 0x04);
        assertNotNull(key);
        return key.body();
    }

    /**
     * Verifies: [CLIENT Connecting] a PEM file's certificates are read in order; a file that holds
     * none, or is not there, fails as a connection failure (SQLSTATE 08006).
     */
    @Test
    void certificatesAreRead() throws TurborelException, IOException {
        assertEquals(2, Pem.certificates(certificates.serverChain()).size());
        assertEquals(
                "CN=localhost",
                Pem.certificates(certificates.serverChain())
                        .get(0)
                        .getSubjectX500Principal()
                        .getName());
        assertEquals(
                "08006",
                assertThrows(TurborelException.class, () -> Pem.certificates(certificates.serverKey()))
                        .getSQLState());
        assertEquals(
                "08006",
                assertThrows(TurborelException.class, () -> Pem.certificates(dir.resolve("absent.pem")))
                        .getSQLState());
        Path bad = pem("bad.pem", "CERTIFICATE", new byte[] {1, 2, 3});
        assertEquals(
                "08006",
                assertThrows(TurborelException.class, () -> Pem.certificates(bad))
                        .getSQLState());
    }

    /**
     * Verifies: [CLIENT Connecting] a private key is read as PKCS #8, as PKCS #1 RSA, or as SEC 1
     * EC of a named curve; a file of none, an EC key of no curve, or a key of no algorithm the JDK
     * reads fails.
     */
    @Test
    void privateKeysOfEachForm() throws TurborelException, IOException, GeneralSecurityException {
        assertEquals("EC", Pem.privateKey(certificates.clientKey()).getAlgorithm());

        KeyPairGenerator rsa = KeyPairGenerator.getInstance("RSA");
        rsa.initialize(2048);
        PrivateKey rsaKey = rsa.generateKeyPair().getPrivate();
        PrivateKey readRsa = Pem.privateKey(pem("rsa.pem", "RSA PRIVATE KEY", inner(rsaKey.getEncoded())));
        assertEquals(
                ((RSAPrivateCrtKey) rsaKey).getPrivateExponent(), ((RSAPrivateCrtKey) readRsa).getPrivateExponent());

        KeyPairGenerator ec = KeyPairGenerator.getInstance("EC");
        ec.initialize(new ECGenParameterSpec("secp256r1"));
        ECPrivateKey ecKey = (ECPrivateKey) ec.generateKeyPair().getPrivate();
        byte[] secret = read(
                        read(read(inner(ecKey.getEncoded()), Der.SEQUENCE).body(), 0x02)
                                .rest(),
                        0x04)
                .body();
        byte[] sec1 = Der.tlv(
                Der.SEQUENCE,
                concat(
                        Der.tlv(0x02, new byte[] {1}),
                        Der.tlv(0x04, secret),
                        Der.tlv(0xA0, Der.tlv(Der.OID, SECP256R1))));
        assertEquals(ecKey.getS(), ((ECPrivateKey) Pem.privateKey(pem("ec.pem", "EC PRIVATE KEY", sec1))).getS());

        byte[] noCurve = Der.tlv(Der.SEQUENCE, concat(Der.tlv(0x02, new byte[] {1}), Der.tlv(0x04, secret)));
        for (byte[] cut : new byte[][] {
            Der.tlv(0x04, secret),
            Der.tlv(Der.SEQUENCE, Der.tlv(0x04, secret)),
            Der.tlv(Der.SEQUENCE, Der.tlv(0x02, new byte[] {1})),
        }) {
            Path broken = pem("broken.pem", "EC PRIVATE KEY", cut);
            assertEquals(
                    "08006",
                    assertThrows(TurborelException.class, () -> Pem.privateKey(broken))
                            .getSQLState());
        }
        Path curveless = pem("curveless.pem", "EC PRIVATE KEY", noCurve);
        assertEquals(
                "08006",
                assertThrows(TurborelException.class, () -> Pem.privateKey(curveless))
                        .getSQLState());
        assertEquals(
                "08006",
                assertThrows(TurborelException.class, () -> Pem.privateKey(certificates.authority()))
                        .getSQLState());
        Path junk = pem("junk.pem", "PRIVATE KEY", Der.tlv(Der.SEQUENCE, new byte[] {1}));
        assertEquals(
                "08006",
                assertThrows(TurborelException.class, () -> Pem.privateKey(junk))
                        .getSQLState());
    }

    private static byte[] concat(byte[]... parts) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }

    /**
     * Verifies: [CLIENT Connecting] DER is read by tag and length, short or long form; a wrong
     * tag, a cut body or a length of too many bytes is none; a long body is written in the long
     * form [X.690 §8.1.3].
     */
    @Test
    void derTagsAndLengths() {
        byte[] body = new byte[300];
        byte[] tlv = Der.tlv(Der.SEQUENCE, body);
        assertArrayEquals(new byte[] {0x30, (byte) 0x82, 1, 0x2c}, java.util.Arrays.copyOf(tlv, 4));
        Der.Read read = Der.expect(concat(tlv, new byte[] {9}), Der.SEQUENCE);
        assertNotNull(read);
        assertEquals(300, read.body().length);
        assertArrayEquals(new byte[] {9}, read.rest());
        assertNull(Der.expect(tlv, Der.OID));
        assertNull(Der.expect(new byte[] {0x30}, Der.SEQUENCE));
        assertNull(Der.expect(new byte[] {0x30, 5, 1}, Der.SEQUENCE));
        assertNull(Der.expect(new byte[] {0x30, (byte) 0x80}, Der.SEQUENCE));
        assertNull(Der.expect(new byte[] {0x30, (byte) 0x84, 0, 0, 0, 1, 0}, Der.SEQUENCE));
        assertNull(Der.expect(new byte[] {0x30, (byte) 0x82, 1}, Der.SEQUENCE));
    }

    /**
     * Verifies: [CLIENT Connecting] the authorities trusted are a file's, the platform's, or both;
     * the platform's are SSL_CERT_FILE's and SSL_CERT_DIR's, a list apart by the platform's
     * separator, where either is set, as turborel-client's rustls-native-certs reads them, each
     * that cannot be read passed over; else the JDK's own (RULES.md D13); none trusted fails.
     */
    @Test
    void rootsOfFileAndPlatform() throws TurborelException, IOException, GeneralSecurityException {
        Map<String, String> none = Map.of();
        assertEquals(
                1,
                Collections.list(Roots.of(certificates.authority(), false, none::get)
                                .aliases())
                        .size());
        assertEquals(
                "08006",
                assertThrows(TurborelException.class, () -> Roots.of(null, false, none::get))
                        .getSQLState());
        KeyStore jdk = Roots.of(null, true, none::get);
        assertTrue(jdk.size() > 10, "the JDK's own authorities");
        KeyStore empty = Roots.of(null, true, Map.of(Roots.SSL_CERT_DIR, "")::get);
        assertEquals(jdk.size(), empty.size(), "a directory list of none is unset");
        Map<String, String> emptyFile = Map.of(Roots.SSL_CERT_FILE, "");
        assertEquals(
                "08006",
                assertThrows(TurborelException.class, () -> Roots.of(null, true, emptyFile::get))
                        .getSQLState(),
                "a file named empty is set, and holds none");
        Map<String, String> file =
                Map.of(Roots.SSL_CERT_FILE, certificates.serverChain().toString());
        assertEquals(3, Roots.of(certificates.authority(), true, file::get).size());
        Path certs = Files.createDirectories(dir.resolve("certdir"));
        Files.copy(certificates.authority(), certs.resolve("ca.pem"));
        Files.writeString(certs.resolve("README"), "not a certificate");
        Files.createDirectories(certs.resolve("nested"));
        Map<String, String> directory = Map.of(Roots.SSL_CERT_DIR, certs.toString());
        assertEquals(1, Roots.of(null, true, directory::get).size());
        Map<String, String> absent =
                Map.of(Roots.SSL_CERT_DIR, dir.resolve("absent").toString());
        assertEquals(
                "08006",
                assertThrows(TurborelException.class, () -> Roots.of(null, true, absent::get))
                        .getSQLState());
        String both = dir.resolve("absent") + java.io.File.pathSeparator + certs;
        assertEquals(
                1, Roots.of(null, true, Map.of(Roots.SSL_CERT_DIR, both)::get).size(), "each directory of the list");
        Map<String, String> badFile =
                Map.of(Roots.SSL_CERT_FILE, dir.resolve("absent.pem").toString(), Roots.SSL_CERT_DIR, certs.toString());
        assertEquals(1, Roots.of(null, true, badFile::get).size(), "a file not read is passed over");
    }

    /** A TLS server on loopback, presenting the server's certificate, and what it was given. */
    private static SSLServerSocket server(boolean wantClient) throws TurborelException, IOException {
        TlsConfig config =
                TlsConfig.presenting(certificates.authority(), certificates.serverChain(), certificates.serverKey());
        java.net.ServerSocket made =
                config.context().getServerSocketFactory().createServerSocket(0, 1, InetAddress.getLoopbackAddress());
        if (!(made instanceof SSLServerSocket server)) {
            made.close();
            throw new IOException("the JDK made no TLS server socket");
        }
        server.setNeedClientAuth(wantClient);
        return server;
    }

    private static Thread accepting(SSLServerSocket server, AtomicReference<String> peer) {
        Thread thread = new Thread(() -> {
            try (SSLSocket socket = (SSLSocket) server.accept()) {
                socket.setSoTimeout(10_000);
                socket.startHandshake();
                if (socket.getNeedClientAuth()) {
                    peer.set(socket.getSession().getPeerPrincipal().getName());
                }
                socket.getOutputStream().write(7);
                socket.getOutputStream().flush();
                socket.getInputStream().read();
            } catch (IOException failed) {
                peer.set("failed: " + failed.getMessage());
            }
        });
        thread.start();
        return thread;
    }

    /**
     * Verifies: [CLIENT Connecting] TLS checks the server's certificate against the authorities
     * trusted and against its name, unless the name check is off; the handshake gives the
     * server's certificate to bind to, and tls-exporter's keying material where the JDK exports
     * it; a client certificate is presented as configured.
     */
    @Test
    void theHandshakeChecksAndBinds() throws TurborelException, IOException, InterruptedException {
        try (SSLServerSocket server = server(true)) {
            InetSocketAddress at = new InetSocketAddress(InetAddress.getLoopbackAddress(), server.getLocalPort());
            AtomicReference<String> peer = new AtomicReference<>();
            Thread thread = accepting(server, peer);
            TlsConfig presenting = TlsConfig.presenting(
                    certificates.authority(), certificates.clientChain(), certificates.clientKey());
            assertTrue(presenting.checksName());
            try (SSLSocket socket = Handshake.secured(Sockets.connected(at, WITHIN), "localhost", presenting)) {
                assertEquals(7, socket.getInputStream().read());
                TlsChannel channel = Handshake.channel(socket);
                assertNotNull(channel.certificate());
                assertEquals(
                        Runtime.version().feature() >= 25,
                        channel.exporter() != null,
                        "the JDK exports keying material");
                socket.getOutputStream().write(0);
            }
            thread.join();
            assertEquals("CN=ann", peer.get());
        }
    }

    /**
     * Verifies: [CLIENT Connecting] a server certificate not of the name, or of an authority not
     * trusted, fails the handshake (SQLSTATE 08006); with the name check off, a certificate of
     * another name is taken.
     */
    @Test
    void aWrongNameOrAuthorityFails()
            throws TurborelException, IOException, InterruptedException, GeneralSecurityException {
        try (SSLServerSocket server = server(false)) {
            InetSocketAddress at = new InetSocketAddress(InetAddress.getLoopbackAddress(), server.getLocalPort());
            TlsConfig trusting = TlsConfig.trusting(certificates.authority());
            Thread first = accepting(server, new AtomicReference<>());
            TurborelException wrong = assertThrows(
                    TurborelException.class,
                    () -> Handshake.secured(Sockets.connected(at, WITHIN), "db.example", trusting));
            assertEquals("08006", wrong.getSQLState());
            first.join();

            Thread second = accepting(server, new AtomicReference<>());
            TlsConfig other = TlsConfig.trusting(certificates.clientChain().resolveSibling("client.crt"));
            assertThrows(
                    TurborelException.class,
                    () -> Handshake.secured(Sockets.connected(at, WITHIN), "localhost", other));
            second.join();

            Thread third = accepting(server, new AtomicReference<>());
            javax.net.ssl.TrustManagerFactory factory = javax.net.ssl.TrustManagerFactory.getInstance(
                    javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm());
            factory.init(Roots.of(certificates.authority(), false, Map.<String, String>of()::get));
            TrustManager[] managers = factory.getTrustManagers();
            assertTrue(managers[0] instanceof X509TrustManager);
            TlsConfig unchecked = TlsConfig.of(managers, null, false);
            assertFalse(unchecked.checksName());
            try (SSLSocket socket = Handshake.secured(Sockets.connected(at, WITHIN), "db.example", unchecked)) {
                assertEquals(7, socket.getInputStream().read());
                socket.getOutputStream().write(0);
            }
            third.join();
        }
    }

    /**
     * Verifies: [CLIENT TLS by mode] the TLS of {@code prefer} and {@code require} takes any
     * certificate a server presents, checking no name, and checks no client; the TLS of {@code
     * verify-ca} checks no name.
     */
    @Test
    void preferAndRequireTakeAnyServersCertificate() throws GeneralSecurityException, IOException, TurborelException {
        TlsConfig.Unchecked unchecked = new TlsConfig.Unchecked();
        java.security.cert.X509Certificate[] none = new java.security.cert.X509Certificate[0];
        javax.net.ssl.SSLEngine engine = javax.net.ssl.SSLContext.getDefault().createSSLEngine();
        try (java.net.Socket socket = new java.net.Socket()) {
            unchecked.checkServerTrusted(none, "RSA");
            unchecked.checkServerTrusted(none, "RSA", socket);
            unchecked.checkServerTrusted(none, "RSA", engine);
            assertThrows(
                    java.security.cert.CertificateException.class, () -> unchecked.checkClientTrusted(none, "RSA"));
            assertThrows(
                    java.security.cert.CertificateException.class,
                    () -> unchecked.checkClientTrusted(none, "RSA", socket));
            assertThrows(
                    java.security.cert.CertificateException.class,
                    () -> unchecked.checkClientTrusted(none, "RSA", engine));
        }
        assertEquals(0, unchecked.getAcceptedIssuers().length);
        assertFalse(TlsConfig.unchecked(null).checksName());
        KeyStore empty = KeyStore.getInstance(KeyStore.getDefaultType());
        empty.load(null, new char[0]);
        assertFalse(TlsConfig.of(empty, null, false).checksName());
        assertTrue(TlsConfig.of(empty, null).checksName());
    }

    /**
     * Verifies: [CLIENT A certificate held in memory] an identity is made of a chain and key held
     * in memory, as PEM, DER or a key store's entry, its key checked to be the first certificate's;
     * a key not the certificate's, a chain of no certificate or text of no key is refused with
     * SQLSTATE 08001; neither it nor its credentials show the key; credentials are replaced for the
     * connections made after.
     */
    @Test
    void anIdentityHeldInMemory() throws TurborelException, IOException, GeneralSecurityException {
        String chain = Files.readString(certificates.clientChain());
        String key = Files.readString(certificates.clientKey());
        TlsConfig.Identity pem = TlsConfig.Identity.fromPem(chain, key);
        assertTrue(pem.toString().contains("CN=ann") && !pem.toString().contains("PRIVATE"), pem.toString());
        TlsConfig.Identity der = TlsConfig.Identity.fromDer(
                List.of(pem.chain().get(0).getEncoded()), pem.key().getEncoded());
        assertEquals(pem.chain().get(0), der.chain().get(0));
        KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null, null);
        char[] secret = "s3cret".toCharArray();
        store.setKeyEntry("me", pem.key(), secret, pem.chain().toArray(new java.security.cert.Certificate[0]));
        assertEquals(
                pem.chain(),
                TlsConfig.Identity.fromKeyStore(store, "me", secret).chain());
        String server = Files.readString(certificates.serverKey());
        TurborelException other =
                assertThrows(TurborelException.class, () -> TlsConfig.Identity.fromPem(chain, server));
        assertEquals("08001", other.getSQLState());
        assertTrue(String.valueOf(other.getMessage()).contains("not the key of the certificate of CN=ann"));
        assertEquals(
                "08001",
                assertThrows(TurborelException.class, () -> TlsConfig.Identity.fromPem("", key))
                        .getSQLState());
        assertEquals(
                "08001",
                assertThrows(TurborelException.class, () -> TlsConfig.Identity.fromPem(chain, ""))
                        .getSQLState());
        assertEquals(
                "08001",
                assertThrows(
                                TurborelException.class,
                                () -> TlsConfig.Identity.fromDer(List.of(new byte[] {1}), new byte[] {2}))
                        .getSQLState());
        assertEquals(
                "08001",
                assertThrows(TurborelException.class, () -> TlsConfig.Identity.fromKeyStore(store, "none", secret))
                        .getSQLState());
        Credentials held = new Credentials(pem);
        assertSame(pem, held.identity());
        held.replace(der);
        assertSame(der, held.identity());
        assertFalse(held.toString().contains("PRIVATE"));
    }

    /**
     * Verifies: [CLIENT Versions and key exchange] an offering refuses a version but 1.2 and 1.3,
     * and a list of no group, of a name no group has or of a group twice (SQLSTATE 08001); the
     * groups offered are those asked the JDK has, in their order, where the JDK chooses groups,
     * from JDK 20, and the JDK's own of the default where it does not; a connection takes TLS 1.3
     * alone unless 1.2 is allowed too.
     */
    @Test
    void anOfferingOfVersionsAndGroups() throws TurborelException, GeneralSecurityException {
        for (String[] bad : new String[][] {
            {"1.1", null}, {null, ""}, {null, "X25519,,SECP256R1"}, {null, "P256"}, {null, "x25519,X25519"}
        }) {
            assertEquals(
                    "08001",
                    assertThrows(TurborelException.class, () -> Offering.of(bad[0], bad[1]))
                            .getSQLState());
        }
        assertEquals(Offering.DEFAULT, Offering.of(null, null));
        assertEquals(Offering.DEFAULT, Offering.of("1.3", null));
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, null, null);
        boolean chooses = Runtime.version().feature() >= 20;
        String[] offered = Offering.DEFAULT.namedGroups(context);
        if (chooses) {
            assertTrue(
                    List.of(offered).stream().anyMatch("x25519"::equalsIgnoreCase),
                    List.of(offered).toString());
            String[] two = Offering.of(null, "SECP384R1,X25519").namedGroups(context);
            assertEquals("secp384r1", two[0].toLowerCase(java.util.Locale.ROOT), "in the order asked");
        } else {
            assertEquals(0, offered.length, "the JDK's own groups");
            assertEquals(
                    "08001",
                    assertThrows(
                                    TurborelException.class,
                                    () -> Offering.of(null, "X25519").namedGroups(context))
                            .getSQLState());
        }
        SSLParameters parameters = new SSLParameters();
        Offering.DEFAULT.apply(parameters, offered);
        assertArrayEquals(new String[] {"TLSv1.3"}, parameters.getProtocols());
        Offering.of("1.2", null).apply(parameters, offered);
        assertArrayEquals(new String[] {"TLSv1.3", "TLSv1.2"}, parameters.getProtocols());
        assertTrue(TlsConfig.unchecked(null)
                .offering(Offering.of("1.2", null))
                .offering()
                .withTls12());
    }

    /**
     * Verifies: [CLIENT Versions and key exchange] of the groups asked, those the JDK enables are
     * offered in the order asked, by JSSE's names; none of them enabled, the offering is refused
     * (SQLSTATE 08001); a JDK that chooses no groups takes the default list alone.
     */
    @Test
    void theGroupsOfferedAreThoseTheJdkHas() throws TurborelException {
        String[] enabled = {"x25519", "secp256r1", "secp384r1", "X25519MLKEM768"};
        assertArrayEquals(
                new String[] {"X25519MLKEM768", "x25519", "secp256r1", "secp384r1"}, Offering.DEFAULT.select(enabled));
        assertArrayEquals(
                new String[] {"secp384r1", "x25519"},
                Offering.of(null, "SECP384R1,X25519").select(enabled));
        assertEquals(
                "08001",
                assertThrows(
                                TurborelException.class,
                                () -> Offering.of(null, "MLKEM1024").select(enabled))
                        .getSQLState());
        assertEquals(0, Offering.DEFAULT.byDefault().length);
        assertEquals(
                "08001",
                assertThrows(
                                TurborelException.class,
                                () -> Offering.of(null, "X25519").byDefault())
                        .getSQLState());
    }

    /**
     * Verifies: [CLIENT A certificate held in memory] a key is its certificate's where they pair: of
     * RSA by the modulus, of EC and Ed25519 by a signature verified; a key of another pair, or of
     * another algorithm, is not.
     */
    @Test
    void aKeyPairsWithItsCertificatesKey() throws GeneralSecurityException {
        KeyPairGenerator rsa = KeyPairGenerator.getInstance("RSA");
        rsa.initialize(1024);
        java.security.KeyPair r1 = rsa.generateKeyPair();
        java.security.KeyPair r2 = rsa.generateKeyPair();
        KeyPairGenerator ec = KeyPairGenerator.getInstance("EC");
        ec.initialize(new ECGenParameterSpec("secp256r1"));
        java.security.KeyPair e1 = ec.generateKeyPair();
        java.security.KeyPair e2 = ec.generateKeyPair();
        KeyPairGenerator ed = KeyPairGenerator.getInstance("Ed25519");
        java.security.KeyPair d1 = ed.generateKeyPair();
        assertTrue(Keys.pair(r1.getPrivate(), r1.getPublic()));
        assertFalse(Keys.pair(r1.getPrivate(), r2.getPublic()));
        assertTrue(Keys.pair(e1.getPrivate(), e1.getPublic()));
        assertFalse(Keys.pair(e1.getPrivate(), e2.getPublic()));
        assertTrue(Keys.pair(d1.getPrivate(), d1.getPublic()));
        assertFalse(Keys.pair(e1.getPrivate(), r1.getPublic()), "of another algorithm");
        assertFalse(Keys.pair(r1.getPrivate(), e1.getPublic()), "an RSA key and a key not of RSA");
        java.security.KeyPair dh = KeyPairGenerator.getInstance("DH").generateKeyPair();
        assertFalse(Keys.pair(dh.getPrivate(), dh.getPublic()), "an algorithm no certificate signs by");
    }

    /**
     * Verifies: [CLIENT TLS by mode] a handshake that failed says what to do: a certificate that
     * does not verify, trust its authority by {@code tls_roots} or choose a weaker mode knowingly; a
     * server that answered with no TLS or ended the handshake, connect over plain TCP knowingly;
     * another failure, nothing more.
     */
    @Test
    void aFailedHandshakeSaysWhatToDo() {
        javax.net.ssl.SSLHandshakeException certificate =
                new javax.net.ssl.SSLHandshakeException("PKIX path building failed");
        certificate.initCause(new java.security.cert.CertificateException("no path"));
        assertTrue(Handshake.advice(certificate)
                .contains("does not verify: trust the authority that signed it by tls_roots"));
        assertTrue(Handshake.advice(new java.io.EOFException()).contains("the server offers no TLS here"));
        assertTrue(Handshake.advice(new javax.net.ssl.SSLException("Unsupported or unrecognized SSL message"))
                .contains("tls_mode disable or prefer"));
        assertEquals("", Handshake.advice(new javax.net.ssl.SSLHandshakeException("no cipher suites in common")));
    }
}
