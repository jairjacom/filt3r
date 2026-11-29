package com.bridge.filt3r.core.vless;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.DataInputStream;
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
import java.security.MessageDigest;
import java.util.Base64;
import java.util.concurrent.CompletableFuture;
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

import com.bridge.filt3r.core.socks.Dialer;
import com.bridge.filt3r.core.socks.Link;
import com.bridge.filt3r.core.socks.SocketLink;
import com.bridge.filt3r.core.util.IpLiteral;

/**
 * The VLESS dialer against a local TLS server. The server's certificate is generated once per run
 * with the JDK's keytool: self-signed for "vless.test", never stored in the repository.
 */
class VlessDialerTest {

    private static final char[] STORE_PASSWORD = "changeit".toCharArray();
    private static final String UUID_TEXT = "b831381d-6324-4d53-ad4f-8cda48b30811";
    /** The same id as raw bytes, written out by hand so the test does not use the code under test. */
    private static final byte[] UUID_BYTES = {(byte) 0xb8, 0x31, 0x38, 0x1d, 0x63, 0x24, 0x4d, 0x53,
            (byte) 0xad, 0x4f, (byte) 0x8c, (byte) 0xda, 0x48, (byte) 0xb3, 0x08, 0x11};
    private static Path keystoreFile;

    @BeforeAll
    static void makeTestCertificate() throws Exception {
        keystoreFile = Files.createTempFile("vless-test", ".p12");
        Files.delete(keystoreFile); // keytool creates it
        keystoreFile.toFile().deleteOnExit();
        String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        Process p = new ProcessBuilder(keytool, "-genkeypair", "-alias", "vless", "-keyalg", "RSA",
                "-keysize", "2048", "-validity", "3650", "-dname", "CN=vless.test", "-ext", "SAN=dns:vless.test",
                "-storetype", "PKCS12", "-keystore", keystoreFile.toString(), "-storepass", new String(STORE_PASSWORD),
                "-keypass", new String(STORE_PASSWORD)).redirectErrorStream(true).start();
        String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (p.waitFor() != 0) {
            throw new IllegalStateException("keytool failed: " + output);
        }
    }

    private SSLServerSocket tlsServer;
    private ServerSocket plainServer;

    @AfterEach
    void stopServers() throws IOException {
        if (tlsServer != null) {
            tlsServer.close();
        }
        if (plainServer != null) {
            plainServer.close();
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

    private static SSLSocketFactory platformDefault() {
        return (SSLSocketFactory) SSLSocketFactory.getDefault();
    }

    /**
     * Starts the server. The future yields the request header the server read (everything before the
     * payload). After the payload "hello" the server sends {@code reply} and then "echo:hello".
     */
    private CompletableFuture<byte[]> startVlessServer(byte[] reply) throws Exception {
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(keystore(), STORE_PASSWORD);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(kmf.getKeyManagers(), null, null);
        tlsServer = (SSLServerSocket) context.getServerSocketFactory()
                .createServerSocket(0, 5, InetAddress.getLoopbackAddress());

        CompletableFuture<byte[]> header = new CompletableFuture<>();
        Thread t = new Thread(() -> {
            try (SSLSocket s = (SSLSocket) tlsServer.accept()) {
                DataInputStream in = new DataInputStream(s.getInputStream());
                byte[] start = new byte[22]; // version, uuid, addons length, command, port, address type
                in.readFully(start);
                byte[] address = new byte[start[21] == 1 ? 4 : 16];
                in.readFully(address);
                byte[] all = new byte[start.length + address.length];
                System.arraycopy(start, 0, all, 0, start.length);
                System.arraycopy(address, 0, all, start.length, address.length);
                header.complete(all);
                byte[] payload = new byte[5];
                in.readFully(payload);
                OutputStream out = s.getOutputStream();
                out.write(reply);
                out.write(("echo:" + new String(payload, StandardCharsets.US_ASCII)).getBytes(StandardCharsets.US_ASCII));
                out.flush();
            } catch (IOException e) {
                header.completeExceptionally(e); // the client refused the certificate, for instance
            }
        });
        t.setDaemon(true);
        t.start();
        return header;
    }

    private static Dialer loopbackTransport() {
        return (address, port, timeoutMs) -> {
            Socket s = new Socket();
            s.connect(new java.net.InetSocketAddress(address, port), timeoutMs);
            return new SocketLink(s);
        };
    }

    private record WsSeen(String head, byte[] vlessHeader, String payload) {
    }

    /** A client frame's payload, unmasked. Only the 7-bit and 16-bit length forms are needed here. */
    private static byte[] readClientFrame(DataInputStream in) throws IOException {
        in.readUnsignedByte();
        int length = in.readUnsignedByte() & 0x7F;
        if (length == 126) {
            length = in.readUnsignedShort();
        }
        byte[] mask = new byte[4];
        in.readFully(mask);
        byte[] payload = new byte[length];
        in.readFully(payload);
        for (int i = 0; i < length; i++) {
            payload[i] ^= mask[i & 3];
        }
        return payload;
    }

    private static byte[] serverFrame(byte[] payload) {
        byte[] frame = new byte[2 + payload.length];
        frame[0] = (byte) 0x82;
        frame[1] = (byte) payload.length;
        System.arraycopy(payload, 0, frame, 2, payload.length);
        return frame;
    }

    /** A VLESS server behind WebSocket: upgrade, then one request frame, one payload frame, and a split reply. */
    private CompletableFuture<WsSeen> startVlessWebSocketServer() throws Exception {
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(keystore(), STORE_PASSWORD);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(kmf.getKeyManagers(), null, null);
        tlsServer = (SSLServerSocket) context.getServerSocketFactory()
                .createServerSocket(0, 5, InetAddress.getLoopbackAddress());

        CompletableFuture<WsSeen> seen = new CompletableFuture<>();
        Thread t = new Thread(() -> {
            try (SSLSocket s = (SSLSocket) tlsServer.accept()) {
                DataInputStream in = new DataInputStream(s.getInputStream());
                StringBuilder head = new StringBuilder();
                while (!head.toString().endsWith("\r\n\r\n")) {
                    head.append((char) in.readUnsignedByte());
                }
                String key = null;
                for (String line : head.toString().split("\r\n")) {
                    if (line.startsWith("Sec-WebSocket-Key: ")) {
                        key = line.substring("Sec-WebSocket-Key: ".length());
                    }
                }
                String accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                        .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)));
                OutputStream out = s.getOutputStream();
                out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                        + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                out.flush();
                byte[] vlessHeader = readClientFrame(in);
                String payload = new String(readClientFrame(in), StandardCharsets.US_ASCII);
                seen.complete(new WsSeen(head.toString(), vlessHeader, payload));
                out.write(serverFrame(new byte[] {0, 0})); // the reply header alone in its own frame
                out.write(serverFrame(("echo:" + payload).getBytes(StandardCharsets.US_ASCII)));
                out.flush();
                in.read(); // keep the connection until the client is done
            } catch (Exception e) {
                seen.completeExceptionally(e);
            }
        });
        t.setDaemon(true);
        t.start();
        return seen;
    }

    @Test
    void overWebSocketTheRequestAndPayloadTravelInFramesAndTheReplyHeaderIsStillSkipped() throws Exception {
        CompletableFuture<WsSeen> seen = startVlessWebSocketServer();
        VlessNode node = VlessNode.parse("vless://" + UUID_TEXT + "@127.0.0.1:" + tlsServer.getLocalPort()
                + "?security=tls&sni=vless.test&type=ws&path=%2Fvl%3Fq%3D1");
        Dialer dialer = new VlessDialer(node, loopbackTransport(), trustingTestCertificate());

        try (Link link = dialer.dial(IpLiteral.parse("93.184.216.34"), 443, 5000)) {
            link.out().write("hello".getBytes(StandardCharsets.US_ASCII));
            link.out().flush();
            assertEquals("echo:hello", read(link, 10));
        }

        WsSeen got = seen.get(5, TimeUnit.SECONDS);
        assertTrue(got.head().startsWith("GET /vl?q=1 HTTP/1.1\r\n"), got.head());
        assertTrue(got.head().contains("\r\nHost: vless.test\r\n"), got.head()); // no host= given: the server name
        byte[] expected = new byte[26];
        System.arraycopy(UUID_BYTES, 0, expected, 1, 16);
        byte[] tail = {0, 1, 0x01, (byte) 0xBB, 1, 93, (byte) 184, (byte) 216, 34};
        System.arraycopy(tail, 0, expected, 17, tail.length);
        assertArrayEquals(expected, got.vlessHeader());
        assertEquals("hello", got.payload());
    }

    @Test
    void aWebSocketHostHeaderFromTheLinkIsSentInsteadOfTheServerName() throws Exception {
        CompletableFuture<WsSeen> seen = startVlessWebSocketServer();
        VlessNode node = VlessNode.parse("vless://" + UUID_TEXT + "@127.0.0.1:" + tlsServer.getLocalPort()
                + "?security=tls&sni=vless.test&type=ws&host=front.example.org");
        Dialer dialer = new VlessDialer(node, loopbackTransport(), trustingTestCertificate());

        try (Link link = dialer.dial(IpLiteral.parse("93.184.216.34"), 443, 5000)) {
            link.out().write("hello".getBytes(StandardCharsets.US_ASCII));
            link.out().flush();
            read(link, 10);
        }

        WsSeen got = seen.get(5, TimeUnit.SECONDS);
        assertTrue(got.head().startsWith("GET / HTTP/1.1\r\n"), got.head());
        assertTrue(got.head().contains("\r\nHost: front.example.org\r\n"), got.head());
    }

    private static VlessNode node(int port, String serverName) {
        return VlessNode.parse("vless://" + UUID_TEXT + "@127.0.0.1:" + port + "?security=tls&sni=" + serverName);
    }

    private static String read(Link link, int n) throws IOException {
        byte[] bytes = new byte[n];
        new DataInputStream(link.in()).readFully(bytes);
        return new String(bytes, StandardCharsets.US_ASCII);
    }

    @Test
    void anIpv4DestinationIsRequestedWithTheVlessHeaderAndPayloadFlowsBothWays() throws Exception {
        CompletableFuture<byte[]> header = startVlessServer(new byte[] {0, 0});
        Dialer dialer = new VlessDialer(node(tlsServer.getLocalPort(), "vless.test"), loopbackTransport(),
                trustingTestCertificate());

        try (Link link = dialer.dial(IpLiteral.parse("93.184.216.34"), 443, 5000)) {
            link.out().write("hello".getBytes(StandardCharsets.US_ASCII));
            link.out().flush();
            assertEquals("echo:hello", read(link, 10));
        }

        byte[] expected = new byte[26];
        System.arraycopy(UUID_BYTES, 0, expected, 1, 16); // version 0 first, then the id
        byte[] tail = {0, 1, 0x01, (byte) 0xBB, 1, 93, (byte) 184, (byte) 216, 34}; // no addons, TCP, port 443, IPv4
        System.arraycopy(tail, 0, expected, 17, tail.length);
        assertArrayEquals(expected, header.get(5, TimeUnit.SECONDS));
    }

    @Test
    void anIpv6DestinationUsesAddressTypeThree() throws Exception {
        CompletableFuture<byte[]> header = startVlessServer(new byte[] {0, 0});
        Dialer dialer = new VlessDialer(node(tlsServer.getLocalPort(), "vless.test"), loopbackTransport(),
                trustingTestCertificate());

        try (Link link = dialer.dial(IpLiteral.parse("2001:db8::1"), 8080, 5000)) {
            link.out().write("hello".getBytes(StandardCharsets.US_ASCII));
            link.out().flush();
            read(link, 10);
        }

        byte[] all = header.get(5, TimeUnit.SECONDS);
        assertEquals(38, all.length);
        assertEquals(0, all[0]); // version
        assertEquals(0, all[17]); // no addons
        assertEquals(1, all[18]); // TCP command
        assertEquals(0x1F, all[19] & 0xFF); // port 8080 = 0x1F90
        assertEquals(0x90, all[20] & 0xFF);
        assertEquals(3, all[21]); // IPv6
        byte[] address = new byte[16];
        System.arraycopy(all, 22, address, 0, 16);
        assertArrayEquals(new byte[] {0x20, 0x01, 0x0d, (byte) 0xb8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1}, address);
    }

    @Test
    void theReplyHeaderAndItsAddonsAreDroppedBeforeThePayload() throws Exception {
        startVlessServer(new byte[] {0, 3, 'a', 'b', 'c'});
        Dialer dialer = new VlessDialer(node(tlsServer.getLocalPort(), "vless.test"), loopbackTransport(),
                trustingTestCertificate());

        try (Link link = dialer.dial(IpLiteral.parse("93.184.216.34"), 443, 5000)) {
            link.out().write("hello".getBytes(StandardCharsets.US_ASCII));
            link.out().flush();
            assertEquals("echo:hello", read(link, 10));
        }
    }

    @Test
    void aReplyWithAnotherVersionFailsTheReadButNotAsACertificateFailure() throws Exception {
        startVlessServer(new byte[] {1, 0});
        Dialer dialer = new VlessDialer(node(tlsServer.getLocalPort(), "vless.test"), loopbackTransport(),
                trustingTestCertificate());

        try (Link link = dialer.dial(IpLiteral.parse("93.184.216.34"), 443, 5000)) {
            link.out().write("hello".getBytes(StandardCharsets.US_ASCII));
            link.out().flush();
            IOException e = assertThrows(IOException.class, () -> link.in().read());
            assertFalse(e instanceof VlessCertificateException);
        }
    }

    @Test
    void aCertificateTheClientDoesNotTrustIsRefusedAsACertificateFailure() throws Exception {
        startVlessServer(new byte[] {0, 0});
        Dialer dialer = new VlessDialer(node(tlsServer.getLocalPort(), "vless.test"), loopbackTransport(),
                platformDefault());

        assertThrows(VlessCertificateException.class, () -> dialer.dial(IpLiteral.parse("93.184.216.34"), 443, 5000));
    }

    @Test
    void aCertificateForAnotherServerNameIsRefusedAsACertificateFailure() throws Exception {
        startVlessServer(new byte[] {0, 0});
        Dialer dialer = new VlessDialer(node(tlsServer.getLocalPort(), "other.test"), loopbackTransport(),
                trustingTestCertificate());

        assertThrows(VlessCertificateException.class, () -> dialer.dial(IpLiteral.parse("93.184.216.34"), 443, 5000));
    }

    @Test
    void aServerThatDoesNotSpeakTlsFailsAsAnOrdinaryConnectionFailure() throws Exception {
        plainServer = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
        Thread t = new Thread(() -> {
            try (Socket s = plainServer.accept()) {
                s.getOutputStream().write("HTTP/1.1 400 Bad Request\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
            } catch (IOException ignored) {
                // test ends
            }
        });
        t.setDaemon(true);
        t.start();
        Dialer dialer = new VlessDialer(node(plainServer.getLocalPort(), "vless.test"), loopbackTransport(),
                trustingTestCertificate());

        IOException e = assertThrows(IOException.class,
                () -> dialer.dial(IpLiteral.parse("93.184.216.34"), 443, 5000));
        assertFalse(e instanceof VlessCertificateException);
    }
}
