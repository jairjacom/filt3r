package com.bridge.filt3r.core.trojan;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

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

import com.bridge.filt3r.core.http.NodeCertificateException;
import com.bridge.filt3r.core.socks.Dialer;
import com.bridge.filt3r.core.socks.Link;
import com.bridge.filt3r.core.socks.SocketLink;
import com.bridge.filt3r.core.util.IpLiteral;

/**
 * The Trojan dialer against a local TLS server. The server's certificate is generated once per run
 * with the JDK's keytool: self-signed for "trojan.test", never stored in the repository.
 */
class TrojanDialerTest {

    private static final char[] STORE_PASSWORD = "changeit".toCharArray();
    private static Path keystoreFile;

    @BeforeAll
    static void makeTestCertificate() throws Exception {
        keystoreFile = Files.createTempFile("trojan-test", ".p12");
        Files.delete(keystoreFile); // keytool creates it
        keystoreFile.toFile().deleteOnExit();
        String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        Process p = new ProcessBuilder(keytool, "-genkeypair", "-alias", "trojan", "-keyalg", "RSA",
                "-keysize", "2048", "-validity", "3650", "-dname", "CN=trojan.test", "-ext", "SAN=dns:trojan.test",
                "-storetype", "PKCS12", "-keystore", keystoreFile.toString(), "-storepass", new String(STORE_PASSWORD),
                "-keypass", new String(STORE_PASSWORD)).redirectErrorStream(true).start();
        String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (p.waitFor() != 0) {
            throw new IllegalStateException("keytool failed: " + output);
        }
    }

    /** SHA-224 of "password", from the Trojan documentation and sha224sum; not computed by the code under test. */
    private static final String PASSWORD_HASH = "d63dc919e201d7bc4c825630d2cf25fdc93d4b2f0d46706d29038d01";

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

    /** Starts the server; the future yields the request header bytes the server read. */
    private CompletableFuture<byte[]> startTrojanServer() throws Exception {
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
                byte[] start = new byte[60]; // hash, CRLF, CMD, ATYP
                in.readFully(start);
                byte[] rest = new byte[(start[59] == 1 ? 4 : 16) + 2 + 2]; // address, port, CRLF
                in.readFully(rest);
                byte[] all = new byte[start.length + rest.length];
                System.arraycopy(start, 0, all, 0, start.length);
                System.arraycopy(rest, 0, all, start.length, rest.length);
                header.complete(all);
                byte[] payload = new byte[5];
                in.readFully(payload);
                OutputStream out = s.getOutputStream();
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

    private Dialer loopbackTransport() {
        return (address, port, timeoutMs) -> {
            Socket s = new Socket();
            s.connect(new java.net.InetSocketAddress(address, port), timeoutMs);
            return new SocketLink(s);
        };
    }

    private TrojanNode node(int port, String serverName) {
        return TrojanNode.parse("trojan://password@127.0.0.1:" + port + "?sni=" + serverName);
    }

    @Test
    void anIpv4DestinationIsRequestedWithTheTrojanHeaderAndPayloadFlowsBothWays() throws Exception {
        CompletableFuture<byte[]> header = startTrojanServer();
        Dialer dialer = new TrojanDialer(node(tlsServer.getLocalPort(), "trojan.test"), loopbackTransport(),
                trustingTestCertificate());

        try (Link link = dialer.dial(IpLiteral.parse("93.184.216.34"), 443, 5000)) {
            link.out().write("hello".getBytes(StandardCharsets.US_ASCII));
            link.out().flush();
            byte[] reply = new byte[10];
            new DataInputStream(link.in()).readFully(reply);
            assertEquals("echo:hello", new String(reply, StandardCharsets.US_ASCII));
        }

        byte[] expected = (PASSWORD_HASH + "\r\n").getBytes(StandardCharsets.US_ASCII);
        byte[] request = {1, 1, 93, (byte) 184, (byte) 216, 34, 0x01, (byte) 0xBB, '\r', '\n'};
        byte[] all = new byte[expected.length + request.length];
        System.arraycopy(expected, 0, all, 0, expected.length);
        System.arraycopy(request, 0, all, expected.length, request.length);
        assertArrayEquals(all, header.get(5, TimeUnit.SECONDS));
    }

    @Test
    void anIpv6DestinationUsesTheIpv6AddressType() throws Exception {
        CompletableFuture<byte[]> header = startTrojanServer();
        Dialer dialer = new TrojanDialer(node(tlsServer.getLocalPort(), "trojan.test"), loopbackTransport(),
                trustingTestCertificate());

        try (Link link = dialer.dial(IpLiteral.parse("2001:db8::1"), 8080, 5000)) {
            link.out().write("hello".getBytes(StandardCharsets.US_ASCII));
            link.out().flush();
            new DataInputStream(link.in()).readFully(new byte[10]);
        }

        byte[] all = header.get(5, TimeUnit.SECONDS);
        assertEquals(80, all.length);
        assertEquals('\r', all[56]); // CRLF ends the hash
        assertEquals('\n', all[57]);
        assertEquals(1, all[58]); // CONNECT
        assertEquals(4, all[59]); // IPv6
        assertEquals(PASSWORD_HASH, new String(all, 0, 56, StandardCharsets.US_ASCII));
        byte[] address = new byte[16];
        System.arraycopy(all, 60, address, 0, 16);
        assertArrayEquals(new byte[] {0x20, 0x01, 0x0d, (byte) 0xb8, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1}, address);
        assertEquals(0x1F, all[76] & 0xFF); // port 8080 = 0x1F90
        assertEquals(0x90, all[77] & 0xFF);
        assertEquals('\r', all[78]);
        assertEquals('\n', all[79]);
    }

    @Test
    void aCertificateTheClientDoesNotTrustIsRefusedAsACertificateFailure() throws Exception {
        startTrojanServer();
        Dialer dialer = new TrojanDialer(node(tlsServer.getLocalPort(), "trojan.test"), loopbackTransport(),
                platformDefault());

        assertThrows(NodeCertificateException.class, () -> dialer.dial(IpLiteral.parse("93.184.216.34"), 443, 5000));
    }

    @Test
    void aCertificateForAnotherServerNameIsRefusedAsACertificateFailure() throws Exception {
        startTrojanServer();
        Dialer dialer = new TrojanDialer(node(tlsServer.getLocalPort(), "other.test"), loopbackTransport(),
                trustingTestCertificate());

        assertThrows(NodeCertificateException.class, () -> dialer.dial(IpLiteral.parse("93.184.216.34"), 443, 5000));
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
        Dialer dialer = new TrojanDialer(node(plainServer.getLocalPort(), "trojan.test"), loopbackTransport(),
                trustingTestCertificate());

        IOException e = assertThrows(IOException.class,
                () -> dialer.dial(IpLiteral.parse("93.184.216.34"), 443, 5000));
        assertFalse(e instanceof NodeCertificateException);
    }
}
