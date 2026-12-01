package com.bridge.filt3r.core.socks;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;

import org.junit.jupiter.api.Test;

import com.bridge.filt3r.core.http.LinkSocket;

/**
 * The first TLS hello of a connection leaves in two records and two TCP writes while the switch is on, and nothing
 * else is touched. The writes are observed on a recording link, so the test does not depend on packet timing.
 */
class FragmentingDialerTest {

    private static final InetAddress ADDRESS = InetAddress.getLoopbackAddress();

    /** One thing the dialer did to the link: a write, or a flush. */
    private record Event(byte[] bytes, long nanos) { }

    private static final class Recorder implements Dialer {
        final List<Event> events = new ArrayList<>();
        int dials;

        @Override
        public Link dial(InetAddress address, int port, int timeoutMs) {
            dials++;
            return new Link() {
                private final OutputStream out = new OutputStream() {
                    @Override
                    public void write(int b) {
                        events.add(new Event(new byte[] {(byte) b}, System.nanoTime()));
                    }

                    @Override
                    public void write(byte[] b, int off, int len) {
                        events.add(new Event(java.util.Arrays.copyOfRange(b, off, off + len), System.nanoTime()));
                    }

                    @Override
                    public void flush() {
                        events.add(new Event(null, System.nanoTime()));
                    }
                };

                @Override
                public InputStream in() {
                    return new ByteArrayInputStream(new byte[0]);
                }

                @Override
                public OutputStream out() {
                    return out;
                }

                @Override
                public void setReadTimeout(int ms) {
                }

                @Override
                public void shutdownOutput() {
                }

                @Override
                public void close() {
                }
            };
        }

        /** The writes only, in order. */
        List<byte[]> writes() {
            List<byte[]> w = new ArrayList<>();
            for (Event e : events) {
                if (e.bytes != null) {
                    w.add(e.bytes);
                }
            }
            return w;
        }
    }

    /** A handshake record header (type 0x16, version 3.1) with {@code payload} bytes of known content. */
    private static byte[] hello(int payload) {
        byte[] r = new byte[5 + payload];
        r[0] = 0x16;
        r[1] = 0x03;
        r[2] = 0x01;
        r[3] = (byte) (payload >> 8);
        r[4] = (byte) payload;
        for (int i = 0; i < payload; i++) {
            r[5 + i] = (byte) (i % 251 + 1);
        }
        return r;
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        for (byte[] p : parts) {
            b.writeBytes(p);
        }
        return b.toByteArray();
    }

    private static byte[] slice(byte[] a, int from, int to) {
        return java.util.Arrays.copyOfRange(a, from, to);
    }

    private static Link dialTls(Recorder base, boolean on) throws IOException {
        return new FragmentingDialer(base, () -> on).forTls().dial(ADDRESS, 443, 1000);
    }

    @Test
    void theFirstHelloLeavesAsTwoRecordsInTwoWritesWithAPauseBetween() throws IOException {
        Recorder base = new Recorder();
        byte[] hello = hello(120);
        Link link = dialTls(base, true);

        link.out().write(hello);
        link.out().flush();

        // First piece: a record header for 8 bytes, then those 8 bytes (13 bytes in all), flushed.
        byte[] first = concat(new byte[] {0x16, 0x03, 0x01, 0x00, 0x08}, slice(hello, 5, 13));
        // Second piece: a header for the remaining 112 bytes, then them.
        byte[] second = concat(new byte[] {0x16, 0x03, 0x01, 0x00, 112}, slice(hello, 13, 125));
        List<byte[]> writes = base.writes();
        assertEquals(2, writes.size());
        assertArrayEquals(first, writes.get(0));
        assertArrayEquals(second, writes.get(1));
        assertEquals(null, base.events.get(1).bytes, "the first piece is flushed before the pause");
        long gapMs = (base.events.get(2).nanos - base.events.get(1).nanos) / 1_000_000;
        assertTrue(gapMs >= 9, "pause between the pieces was " + gapMs + " ms");
    }

    @Test
    void aHelloWrittenInPartsIsHeldUntilTheRecordIsWholeThenSplit() throws IOException {
        Recorder base = new Recorder();
        byte[] hello = hello(60);
        Link link = dialTls(base, true);

        link.out().write(hello, 0, 5);
        link.out().write(hello, 5, 20);
        assertTrue(base.writes().isEmpty(), "nothing is sent while the record is incomplete");
        link.out().write(hello, 25, 40);

        List<byte[]> writes = base.writes();
        assertEquals(2, writes.size());
        assertEquals(13, writes.get(0).length);
        assertArrayEquals(concat(new byte[] {0x16, 0x03, 0x01, 0x00, 52}, slice(hello, 13, 65)), writes.get(1));
    }

    @Test
    void bytesAfterTheFirstRecordInTheSameWriteFollowTheTwoPieces() throws IOException {
        Recorder base = new Recorder();
        byte[] hello = hello(30);
        byte[] extra = {0x14, 0x03, 0x03, 0x00, 0x01, 0x01};
        Link link = dialTls(base, true);

        link.out().write(concat(hello, extra));

        List<byte[]> writes = base.writes();
        assertEquals(3, writes.size());
        assertEquals(13, writes.get(0).length);
        assertArrayEquals(extra, writes.get(2));
    }

    @Test
    void laterWritesPassUnchanged() throws IOException {
        Recorder base = new Recorder();
        Link link = dialTls(base, true);
        link.out().write(hello(40));
        int before = base.writes().size();

        byte[] app = hello(40); // even a second TLS-looking record is not touched
        link.out().write(app);

        assertEquals(before + 1, base.writes().size());
        assertArrayEquals(app, base.writes().get(before));
    }

    @Test
    void aFirstWriteThatIsNotATlsHandshakeIsSentAtOnceAsItIs() throws IOException {
        Recorder base = new Recorder();
        Link link = dialTls(base, true);
        byte[] http = "GET / HTTP/1.1\r\n\r\n".getBytes(StandardCharsets.US_ASCII);

        link.out().write(http);

        assertEquals(1, base.writes().size());
        assertArrayEquals(http, base.writes().get(0));
        byte[] more = hello(40);
        link.out().write(more);
        assertArrayEquals(more, base.writes().get(1), "a hello that comes second is not the first write");
    }

    @Test
    void aRecordWithEightPayloadBytesOrFewerIsNotSplit() throws IOException {
        Recorder base = new Recorder();
        byte[] hello = hello(8);
        Link link = dialTls(base, true);

        link.out().write(hello);

        assertEquals(1, base.writes().size());
        assertArrayEquals(hello, base.writes().get(0));
    }

    @Test
    void anIncompleteRecordIsSentUnchangedWhenTheCallerFlushes() throws IOException {
        Recorder base = new Recorder();
        byte[] part = slice(hello(100), 0, 40);
        Link link = dialTls(base, true);

        link.out().write(part);
        link.out().flush();

        assertEquals(1, base.writes().size());
        assertArrayEquals(part, base.writes().get(0));
        byte[] rest = {1, 2, 3};
        link.out().write(rest);
        assertArrayEquals(rest, base.writes().get(1), "the rest passes as it is");
    }

    @Test
    void withTheSwitchOffTheLinkIsTheBaseLinkAndNothingChanges() throws IOException {
        Recorder base = new Recorder();
        byte[] hello = hello(120);
        Link link = dialTls(base, false);

        link.out().write(hello);

        assertEquals(1, base.writes().size());
        assertArrayEquals(hello, base.writes().get(0));
    }

    @Test
    void theSwitchIsReadAtEachDialSoAChangeAppliesToTheNextConnection() throws IOException {
        Recorder base = new Recorder();
        AtomicBoolean on = new AtomicBoolean(false);
        Dialer tls = new FragmentingDialer(base, on::get).forTls();
        byte[] hello = hello(120);

        Link plain = tls.dial(ADDRESS, 443, 1000);
        on.set(true);
        Link split = tls.dial(ADDRESS, 443, 1000);
        plain.out().write(hello); // opened while off: stays plain
        int plainWrites = base.writes().size();
        split.out().write(hello);

        assertEquals(1, plainWrites);
        assertEquals(3, base.writes().size());
    }

    @Test
    void thePlainDialIsNeverSplitEvenWhenTheSwitchIsOn() throws IOException {
        Recorder base = new Recorder();
        byte[] hello = hello(120);

        new FragmentingDialer(base, () -> true).dial(ADDRESS, 443, 1000).out().write(hello);

        assertEquals(1, base.writes().size());
        assertArrayEquals(hello, base.writes().get(0));
    }

    @Test
    void aDialerWithNoTlsViewReturnsItself() {
        Dialer plain = (a, p, t) -> null;
        assertSame(plain, plain.forTls());
    }

    // ---- a real TLS handshake: the server must accept the two-record hello ----

    @Test
    void aRealTlsServerCompletesTheHandshakeOverTheSplitHello() throws Exception {
        Path keystore = Files.createTempFile("frag-test", ".p12");
        Files.delete(keystore);
        keystore.toFile().deleteOnExit();
        String keytool = Path.of(System.getProperty("java.home"), "bin", "keytool").toString();
        Process p = new ProcessBuilder(keytool, "-genkeypair", "-alias", "frag", "-keyalg", "RSA", "-keysize", "2048",
                "-validity", "3650", "-dname", "CN=frag.test", "-ext", "SAN=dns:frag.test", "-storetype", "PKCS12",
                "-keystore", keystore.toString(), "-storepass", "changeit", "-keypass", "changeit")
                .redirectErrorStream(true).start();
        String output = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        if (p.waitFor() != 0) {
            throw new IllegalStateException("keytool failed: " + output);
        }
        KeyStore ks = KeyStore.getInstance("PKCS12");
        try (InputStream in = Files.newInputStream(keystore)) {
            ks.load(in, "changeit".toCharArray());
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, "changeit".toCharArray());
        SSLContext serverContext = SSLContext.getInstance("TLS");
        serverContext.init(kmf.getKeyManagers(), null, null);
        TrustManagerFactory tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        tmf.init(ks);
        SSLContext clientContext = SSLContext.getInstance("TLS");
        clientContext.init(null, tmf.getTrustManagers(), null);
        SSLSocketFactory clientFactory = clientContext.getSocketFactory();

        try (SSLServerSocket server = (SSLServerSocket) serverContext.getServerSocketFactory()
                .createServerSocket(0, 5, ADDRESS)) {
            CompletableFuture<String> served = new CompletableFuture<>();
            Thread t = new Thread(() -> {
                try (SSLSocket s = (SSLSocket) server.accept()) {
                    byte[] buf = new byte[2];
                    s.getInputStream().readNBytes(buf, 0, 2);
                    s.getOutputStream().write(("echo:" + new String(buf, StandardCharsets.US_ASCII))
                            .getBytes(StandardCharsets.US_ASCII));
                    s.getOutputStream().flush();
                    served.complete(s.getSession().getProtocol());
                } catch (IOException e) {
                    served.completeExceptionally(e);
                }
            });
            t.setDaemon(true);
            t.start();

            Dialer direct = new DirectDialer(socket -> true);
            Link link = new FragmentingDialer(direct, () -> true).forTls()
                    .dial(ADDRESS, server.getLocalPort(), 5000);
            try (LinkSocket plain = new LinkSocket(link, ADDRESS, server.getLocalPort())) {
                plain.setSoTimeout(5000);
                SSLSocket tls = plain.startTls(clientFactory, "frag.test", server.getLocalPort());
                tls.getOutputStream().write("hi".getBytes(StandardCharsets.US_ASCII));
                tls.getOutputStream().flush();
                assertEquals("echo:hi", new String(tls.getInputStream().readNBytes(7), StandardCharsets.US_ASCII));
            }
            assertTrue(served.get(5, TimeUnit.SECONDS).startsWith("TLS"));
        }
    }
}
