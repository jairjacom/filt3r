package com.bridge.filt3r.core.http;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

/**
 * A download server can say anything. Every way a response can be wrong must reach the caller as an IOException,
 * because the callers (the subscription update thread, Update now) catch nothing else and a runtime exception ends
 * the whole app process, VPN included.
 */
class HttpsFetcherHostileResponseTest {

    private static final URI URL = URI.create("https://example.test/list");

    /** Answers one connection with the given bytes after reading the request header, then closes. */
    private static final class OneShotServer implements AutoCloseable {
        final ServerSocket server;
        final Thread thread;

        OneShotServer(String response) throws IOException {
            server = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
            thread = new Thread(() -> {
                try (Socket s = server.accept()) {
                    InputStream in = s.getInputStream();
                    int state = 0;
                    while (state < 4) {
                        int c = in.read();
                        if (c < 0) {
                            return;
                        }
                        state = (c == '\r' && (state == 0 || state == 2)) ? state + 1
                                : (c == '\n' && (state == 1 || state == 3)) ? state + 1
                                : (c == '\r') ? 1 : 0;
                    }
                    s.getOutputStream().write(response.getBytes(StandardCharsets.ISO_8859_1));
                    s.getOutputStream().flush();
                } catch (IOException e) {
                    // the client went away
                }
            }, "one-shot-server");
            thread.setDaemon(true);
            thread.start();
        }

        /** The body of the answer, read through the same code a download uses. */
        byte[] body() throws IOException {
            try (Socket client = new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort())) {
                client.setSoTimeout(5_000);
                HttpsFetcher.Opened o = HttpsFetcher.request(client, URL, null, () -> { });
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[64];
                int n;
                while ((n = o.body.read(buf)) >= 0) {
                    out.write(buf, 0, n);
                }
                return out.toByteArray();
            }
        }

        @Override
        public void close() throws IOException {
            server.close();
        }
    }

    @Test
    void aChunkedBodyIsDecoded() throws Exception {
        try (OneShotServer s = new OneShotServer(
                "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n0\r\n\r\n")) {
            assertEquals("hello", new String(s.body(), StandardCharsets.UTF_8));
        }
    }

    @Test
    void aNegativeChunkSizeEndsAsAnIOException() throws Exception {
        try (OneShotServer s = new OneShotServer(
                "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n-1\r\nabc\r\n")) {
            assertThrows(IOException.class, s::body);
        }
    }

    @Test
    void aMalformedRedirectLocationEndsAsAnIOException() {
        assertThrows(IOException.class, () -> HttpsFetcher.redirectTarget(URL, "http://[not an address"));
    }

    @Test
    void aRelativeRedirectLocationIsFollowedFromTheCurrentUrl() throws Exception {
        assertEquals("https://example.test/other", HttpsFetcher.redirectTarget(URL, "/other"));
    }
}
