package com.bridge.filt3r.core.vmess;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.Base64;
import java.util.Random;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.bridge.filt3r.core.nodes.PermanentNodeException;
import com.bridge.filt3r.core.socks.Dialer;
import com.bridge.filt3r.core.socks.Link;
import com.bridge.filt3r.core.socks.SocketLink;

/**
 * The VMess dialer against a local TLS server speaking the server half of VMess ({@link VmessTestServer}). The
 * certificate is generated once per run with the JDK's keytool: self-signed for "vmess.test", never stored in
 * the repository.
 */
class VmessDialerTest {

    private static final char[] STORE_PASSWORD = "changeit".toCharArray();
    private static final String UUID_TEXT = "b831381d-6324-4d53-ad4f-8cda48b30811";
    private static final byte[] CMD_KEY = VmessKdf.cmdKey(new byte[] {(byte) 0xb8, 0x31, 0x38, 0x1d, 0x63, 0x24, 0x4d,
            0x53, (byte) 0xad, 0x4f, (byte) 0x8c, (byte) 0xda, 0x48, (byte) 0xb3, 0x08, 0x11});
    private static final long NOW = 1_700_000_000L;
    private static Path keystoreFile;

    @BeforeAll
    static void makeTestCertificate() throws Exception {
        keystoreFile = Files.createTempFile("vmess-test", ".p12");
        Files.delete(keystoreFile); // keytool creates it
        keystoreFile.toFile().deleteOnExit();
        String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        Process p = new ProcessBuilder(keytool, "-genkeypair", "-alias", "vmess", "-keyalg", "RSA",
                "-keysize", "2048", "-validity", "3650", "-dname", "CN=vmess.test", "-ext", "SAN=dns:vmess.test",
                "-storetype", "PKCS12", "-keystore", keystoreFile.toString(), "-storepass", new String(STORE_PASSWORD),
                "-keypass", new String(STORE_PASSWORD)).redirectErrorStream(true).start();
        String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (p.waitFor() != 0) {
            throw new IllegalStateException("keytool failed: " + output);
        }
    }

    private SSLServerSocket tlsServer;

    @AfterEach
    void stopServer() throws IOException {
        if (tlsServer != null) {
            tlsServer.close();
        }
    }

    private static KeyStore keystore() throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(keystoreFile)) {
            ks.load(in, STORE_PASSWORD);
        }
        return ks;
    }

    private static SSLSocketFactory trustingTestCertificate() throws Exception {
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(keystore());
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(null, tmf.getTrustManagers(), null);
        return context.getSocketFactory();
    }

    private static Dialer loopbackTransport() {
        return (address, port, timeoutMs) -> {
            Socket s = new Socket();
            s.connect(new java.net.InetSocketAddress(address, port), timeoutMs);
            return new SocketLink(s);
        };
    }

    private record Seen(VmessTestServer.Request request, String payload) {
    }

    /**
     * Starts the server. It reads the request and one chunk, answers with a reply header whose check byte is
     * shifted by {@code checkByteShift}, then "echo:" plus the payload, then the end chunk. The second future
     * completes when the client's end-of-data chunk has arrived.
     */
    private CompletableFuture<Seen> startServer(VmessCipher cipher, int checkByteShift,
            CompletableFuture<Boolean> clientEnded) throws Exception {
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(keystore(), STORE_PASSWORD);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(kmf.getKeyManagers(), null, null);
        tlsServer = (SSLServerSocket) context.getServerSocketFactory()
                .createServerSocket(0, 5, InetAddress.getLoopbackAddress());

        CompletableFuture<Seen> seen = new CompletableFuture<>();
        Thread t = new Thread(() -> {
            try (SSLSocket s = (SSLSocket) tlsServer.accept()) {
                InputStream in = s.getInputStream();
                VmessTestServer.Request r = VmessTestServer.readRequest(in, CMD_KEY);
                VmessSession.ChunkCipher requests = VmessTestServer.requestChunks(r, cipher);
                String payload = new String(VmessTestServer.readChunk(in, requests), StandardCharsets.US_ASCII);
                seen.complete(new Seen(r, payload));
                OutputStream out = s.getOutputStream();
                out.write(VmessTestServer.responseHeader(r, (r.responseV() + checkByteShift) & 0xFF));
                VmessSession.ChunkCipher replies = VmessTestServer.responseChunks(r, cipher);
                VmessTestServer.writeChunk(out, replies, ("echo:" + payload).getBytes(StandardCharsets.US_ASCII));
                VmessTestServer.writeChunk(out, replies, new byte[0]);
                out.flush();
                clientEnded.complete(VmessTestServer.readChunk(in, requests).length == 0);
            } catch (IOException e) {
                seen.completeExceptionally(e); // the client refused the certificate, for instance
                clientEnded.complete(false);
            }
        });
        t.setDaemon(true);
        t.start();
        return seen;
    }

    private VmessNode nodeFor(String cipher) {
        String json = "{\"ps\":\"t\",\"add\":\"127.0.0.1\",\"port\":\"" + tlsServer.getLocalPort() + "\",\"id\":\""
                + UUID_TEXT + "\",\"aid\":\"0\",\"scy\":\"" + cipher
                + "\",\"net\":\"tcp\",\"tls\":\"tls\",\"sni\":\"vmess.test\"}";
        return VmessNode.parse("vmess://" + Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8)));
    }

    private VmessDialer dialer(VmessNode node, SSLSocketFactory tls) throws IOException {
        return new VmessDialer(node, loopbackTransport(), tls, new Random(5), () -> NOW);
    }

    @Test
    void sendsTheRequestAndReadsTheEchoForBothCiphers() throws Exception {
        for (VmessCipher cipher : VmessCipher.values()) {
            stopServer();
            CompletableFuture<Boolean> ended = new CompletableFuture<>();
            CompletableFuture<Seen> seen = startServer(cipher, 0, ended);
            VmessNode node = nodeFor(cipher.linkName);
            Link link = dialer(node, trustingTestCertificate()).dial(InetAddress.getByName("203.0.113.9"), 8443, 5000);

            link.out().write("hello".getBytes(StandardCharsets.US_ASCII));
            link.out().flush();
            link.setReadTimeout(5000);
            assertEquals("echo:hello", new String(link.in().readAllBytes(), StandardCharsets.US_ASCII), cipher.linkName);
            link.shutdownOutput();

            VmessTestServer.Request r = seen.get(5, TimeUnit.SECONDS).request();
            assertEquals("hello", seen.get().payload());
            assertEquals(8443, r.port());
            assertArrayEquals(new byte[] {(byte) 203, 0, 113, 9}, r.address());
            assertEquals(NOW, r.timestamp());
            assertEquals(cipher.securityId, r.security());
            assertEquals(true, ended.get(5, TimeUnit.SECONDS), "the end chunk reached the server");
            link.close();
        }
    }

    @Test
    void aCertificateThatFailsTheCheckBlacklistsTheNode() throws Exception {
        CompletableFuture<Seen> seen = startServer(VmessCipher.AES_128_GCM, 0, new CompletableFuture<>());
        VmessDialer d = dialer(nodeFor("auto"), (SSLSocketFactory) SSLSocketFactory.getDefault());

        assertThrows(VmessCertificateException.class, () -> d.dial(InetAddress.getByName("203.0.113.9"), 80, 5000));
        assertThrows(ExecutionException.class, () -> seen.get(5, TimeUnit.SECONDS));
    }

    @Test
    void aReplyThatIsNotForUsFailsTheReadButNeverBlacklists() throws Exception {
        startServer(VmessCipher.AES_128_GCM, 1, new CompletableFuture<>());
        Link link = dialer(nodeFor("auto"), trustingTestCertificate()).dial(InetAddress.getByName("203.0.113.9"), 80, 5000);
        link.out().write("hello".getBytes(StandardCharsets.US_ASCII));
        link.out().flush();
        link.setReadTimeout(5000);

        IOException e = assertThrows(IOException.class, () -> link.in().read());

        assertFalse(e instanceof PermanentNodeException);
        link.close();
    }

    @Test
    void aServerThatIsNotListeningFailsTheDial() throws Exception {
        ServerSocket closed = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
        int port = closed.getLocalPort();
        closed.close();
        tlsServer = null;
        String json = "{\"add\":\"127.0.0.1\",\"port\":\"" + port + "\",\"id\":\"" + UUID_TEXT
                + "\",\"net\":\"tcp\",\"tls\":\"tls\",\"sni\":\"vmess.test\"}";
        VmessNode node = VmessNode.parse("vmess://" + Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8)));

        assertThrows(IOException.class,
                () -> dialer(node, trustingTestCertificate()).dial(InetAddress.getByName("203.0.113.9"), 80, 2000));
    }
}
