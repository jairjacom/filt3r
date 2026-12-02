package com.bridge.filt3r.core.http;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The WebSocket client's framing, control frames and upgrade handshake, with hand-built server frames. */
class WebSocketConnectionTest {

    private record Frame(int opcode, boolean fin, byte[] payload) {
    }

    /** A server frame: never masked. */
    private static byte[] serverFrame(int opcode, boolean fin, byte[] payload) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write((fin ? 0x80 : 0) | opcode);
        if (payload.length < 126) {
            out.write(payload.length);
        } else if (payload.length <= 0xFFFF) {
            out.write(126);
            out.write(payload.length >> 8);
            out.write(payload.length);
        } else {
            out.write(127);
            for (int shift = 56; shift >= 0; shift -= 8) {
                out.write((int) ((long) payload.length >> shift));
            }
        }
        out.writeBytes(payload);
        return out.toByteArray();
    }

    /** The frames a client wrote; every one must be masked, as RFC 6455 requires. */
    private static List<Frame> clientFrames(byte[] written) {
        List<Frame> frames = new ArrayList<>();
        int p = 0;
        while (p < written.length) {
            int b0 = written[p++] & 0xFF;
            int b1 = written[p++] & 0xFF;
            assertTrue((b1 & 0x80) != 0, "client frames must be masked");
            int length = b1 & 0x7F;
            if (length == 126) {
                length = ((written[p] & 0xFF) << 8) | (written[p + 1] & 0xFF);
                p += 2;
            }
            byte[] mask = {written[p], written[p + 1], written[p + 2], written[p + 3]};
            p += 4;
            byte[] payload = new byte[length];
            for (int i = 0; i < length; i++) {
                payload[i] = (byte) (written[p + i] ^ mask[i & 3]);
            }
            p += length;
            frames.add(new Frame(b0 & 0x0F, (b0 & 0x80) != 0, payload));
        }
        return frames;
    }

    private static byte[] pattern(int length) {
        byte[] b = new byte[length];
        for (int i = 0; i < length; i++) {
            b[i] = (byte) (i * 31 + 7);
        }
        return b;
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] part : parts) {
            out.writeBytes(part);
        }
        return out.toByteArray();
    }

    @Test
    void writtenBytesLeaveAsMaskedBinaryFramesOfEveryLengthForm() throws Exception {
        for (int length : new int[] {1, 125, 126, 16384}) {
            ByteArrayOutputStream wire = new ByteArrayOutputStream();
            WebSocketConnection ws = WebSocketConnection.onUpgraded(new ByteArrayInputStream(new byte[0]), wire);

            ws.out().write(pattern(length));

            List<Frame> frames = clientFrames(wire.toByteArray());
            assertEquals(1, frames.size(), "length " + length);
            assertEquals(2, frames.get(0).opcode());
            assertTrue(frames.get(0).fin());
            assertArrayEquals(pattern(length), frames.get(0).payload());
        }
    }

    @Test
    void aLargeWriteIsSplitIntoFramesThatJoinBackToTheSameBytes() throws Exception {
        ByteArrayOutputStream wire = new ByteArrayOutputStream();
        WebSocketConnection ws = WebSocketConnection.onUpgraded(new ByteArrayInputStream(new byte[0]), wire);

        ws.out().write(pattern(40000));

        ByteArrayOutputStream joined = new ByteArrayOutputStream();
        List<Frame> frames = clientFrames(wire.toByteArray());
        assertTrue(frames.size() > 1);
        for (Frame f : frames) {
            assertEquals(2, f.opcode());
            joined.writeBytes(f.payload());
        }
        assertArrayEquals(pattern(40000), joined.toByteArray());
    }

    @Test
    void theMaskChangesFromFrameToFrame() throws Exception {
        ByteArrayOutputStream wire = new ByteArrayOutputStream();
        WebSocketConnection ws = WebSocketConnection.onUpgraded(new ByteArrayInputStream(new byte[0]), wire);

        for (int i = 0; i < 8; i++) {
            ws.out().write(new byte[] {0, 0, 0, 0});
        }

        byte[] bytes = wire.toByteArray(); // 2 header bytes, 4 mask bytes, 4 payload bytes each: payload = mask
        java.util.Set<Integer> masks = new java.util.HashSet<>();
        for (int i = 0; i < 8; i++) {
            int at = i * 10 + 2;
            masks.add(((bytes[at] & 0xFF) << 24) | ((bytes[at + 1] & 0xFF) << 16) | ((bytes[at + 2] & 0xFF) << 8)
                    | (bytes[at + 3] & 0xFF));
        }
        assertTrue(masks.size() > 1, "a fixed mask would defeat the point of masking");
    }

    @Test
    void dataFramesOfEveryLengthFormAreReadBack() throws Exception {
        for (int length : new int[] {1, 125, 126, 65535, 65536}) {
            byte[] frame = serverFrame(2, true, pattern(length));
            WebSocketConnection ws = WebSocketConnection.onUpgraded(new ByteArrayInputStream(frame),
                    new ByteArrayOutputStream());

            byte[] got = ws.in().readNBytes(length);

            assertArrayEquals(pattern(length), got, "length " + length);
            assertEquals(-1, ws.in().read(), "length " + length);
        }
    }

    @Test
    void fragmentsJoinPingIsAnsweredAndCloseEndsTheStream() throws Exception {
        byte[] wire = concat(
                serverFrame(2, false, "ab".getBytes(StandardCharsets.US_ASCII)),
                serverFrame(9, true, "xyz".getBytes(StandardCharsets.US_ASCII)),
                serverFrame(0, true, "cd".getBytes(StandardCharsets.US_ASCII)),
                serverFrame(10, true, new byte[0]), // an unasked pong is ignored
                serverFrame(1, true, "!".getBytes(StandardCharsets.US_ASCII)), // text frames carry data too
                serverFrame(8, true, new byte[] {0x03, (byte) 0xE8}),
                serverFrame(2, true, "never".getBytes(StandardCharsets.US_ASCII)));
        ByteArrayOutputStream sent = new ByteArrayOutputStream();
        WebSocketConnection ws = WebSocketConnection.onUpgraded(new ByteArrayInputStream(wire), sent);

        byte[] all = ws.in().readAllBytes();

        assertEquals("abcd!", new String(all, StandardCharsets.US_ASCII));
        List<Frame> replies = clientFrames(sent.toByteArray());
        assertEquals(2, replies.size());
        assertEquals(10, replies.get(0).opcode()); // pong with the ping's payload
        assertEquals("xyz", new String(replies.get(0).payload(), StandardCharsets.US_ASCII));
        assertEquals(8, replies.get(1).opcode()); // our close echo
        assertEquals(-1, ws.in().read());
        assertThrows(IOException.class, () -> ws.out().write(1)); // nothing is sent after close
    }

    @Test
    void closingBetweenFramesIsAnEndOfStreamButCuttingAFrameIsAnError() throws Exception {
        byte[] whole = serverFrame(2, true, "hello".getBytes(StandardCharsets.US_ASCII));
        WebSocketConnection ended = WebSocketConnection.onUpgraded(new ByteArrayInputStream(whole),
                new ByteArrayOutputStream());
        assertEquals("hello", new String(ended.in().readAllBytes(), StandardCharsets.US_ASCII));

        byte[] cut = java.util.Arrays.copyOf(whole, whole.length - 2);
        WebSocketConnection broken = WebSocketConnection.onUpgraded(new ByteArrayInputStream(cut),
                new ByteArrayOutputStream());
        assertThrows(EOFException.class, () -> broken.in().readAllBytes());
    }

    @Test
    void extensionBitsOrAnUnknownOpcodeAreRefused() {
        byte[] rsv = serverFrame(2, true, new byte[] {1});
        rsv[0] |= 0x40;
        assertThrows(IOException.class, () -> WebSocketConnection.onUpgraded(new ByteArrayInputStream(rsv),
                new ByteArrayOutputStream()).in().read());

        byte[] unknown = serverFrame(3, true, new byte[] {1});
        assertThrows(IOException.class, () -> WebSocketConnection.onUpgraded(new ByteArrayInputStream(unknown),
                new ByteArrayOutputStream()).in().read());
    }

    @Test
    void aMaskedServerFrameIsStillReadCorrectly() throws Exception {
        byte[] mask = {1, 2, 3, 4};
        byte[] payload = "hello".getBytes(StandardCharsets.US_ASCII);
        byte[] masked = new byte[payload.length];
        for (int i = 0; i < payload.length; i++) {
            masked[i] = (byte) (payload[i] ^ mask[i & 3]);
        }
        byte[] wire = concat(new byte[] {(byte) 0x82, (byte) (0x80 | payload.length)}, mask, masked);

        WebSocketConnection ws = WebSocketConnection.onUpgraded(new ByteArrayInputStream(wire),
                new ByteArrayOutputStream());

        // read in two small steps: the mask index must carry over between reads
        byte[] first = new byte[3];
        assertEquals(3, ws.in().read(first));
        assertEquals("hel", new String(first, StandardCharsets.US_ASCII));
        assertEquals("lo", new String(ws.in().readNBytes(2), StandardCharsets.US_ASCII));
    }

    // ---- upgrade handshake against a loopback server ----

    private ServerSocket server;

    @AfterEach
    void stopServer() throws IOException {
        if (server != null) {
            server.close();
        }
    }

    /** Accepts one connection, reads the upgrade request, answers with {@code answer(key)}; the future yields the request text. */
    private CompletableFuture<String> serve(java.util.function.Function<String, byte[]> answer) throws IOException {
        server = new ServerSocket(0, 5, InetAddress.getLoopbackAddress());
        CompletableFuture<String> request = new CompletableFuture<>();
        Thread t = new Thread(() -> {
            try (Socket s = server.accept()) {
                InputStream in = s.getInputStream();
                ByteArrayOutputStream head = new ByteArrayOutputStream();
                while (!head.toString(StandardCharsets.ISO_8859_1).endsWith("\r\n\r\n")) {
                    int b = in.read();
                    if (b < 0) {
                        throw new EOFException();
                    }
                    head.write(b);
                }
                String text = head.toString(StandardCharsets.ISO_8859_1);
                request.complete(text);
                String key = null;
                for (String line : text.split("\r\n")) {
                    if (line.startsWith("Sec-WebSocket-Key: ")) {
                        key = line.substring("Sec-WebSocket-Key: ".length());
                    }
                }
                s.getOutputStream().write(answer.apply(key));
                s.getOutputStream().flush();
                in.read(); // keep the socket until the client is done
            } catch (IOException e) {
                request.completeExceptionally(e);
            }
        });
        t.setDaemon(true);
        t.start();
        return request;
    }

    private static byte[] upgradeAnswer(String accept) {
        return ("HTTP/1.1 101 Switching Protocols\r\nupgrade: websocket\r\nconnection: Upgrade\r\n"
                + "sec-websocket-accept: " + accept + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII);
    }

    @Test
    void theUpgradeRequestIsWellFormedAndAFrameRightAfterTheAnswerIsNotLost() throws Exception {
        CompletableFuture<String> request = serve(key -> concat(
                upgradeAnswer(WebSocketConnection.expectedAccept(key)),
                serverFrame(2, true, "first".getBytes(StandardCharsets.US_ASCII))));

        try (Socket s = new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort())) {
            WebSocketConnection ws = WebSocketConnection.open(s.getInputStream(), s.getOutputStream(),
                    "cdn.example.org", "/p?x=1");

            assertEquals("first", new String(ws.in().readNBytes(5), StandardCharsets.US_ASCII));
        }

        String text = request.get(5, TimeUnit.SECONDS);
        assertTrue(text.startsWith("GET /p?x=1 HTTP/1.1\r\n"), text);
        assertTrue(text.contains("\r\nHost: cdn.example.org\r\n"), text);
        assertTrue(text.contains("\r\nUpgrade: websocket\r\n"), text);
        assertTrue(text.contains("\r\nConnection: Upgrade\r\n"), text);
        assertTrue(text.contains("\r\nSec-WebSocket-Version: 13\r\n"), text);
        assertTrue(text.endsWith("\r\n\r\n"), text);
    }

    @Test
    void theAcceptValueMatchesTheExampleInRfc6455() {
        assertEquals("s3pPLMBiTxaQ9kYGzzhZRbK+xOo=", WebSocketConnection.expectedAccept("dGhlIHNhbXBsZSBub25jZQ=="));
    }

    @Test
    void aWrongAcceptValueIsRefused() throws Exception {
        serve(key -> upgradeAnswer(WebSocketConnection.expectedAccept("another key")));

        try (Socket s = new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort())) {
            assertThrows(IOException.class, () -> WebSocketConnection.open(s.getInputStream(), s.getOutputStream(),
                    "h.example.org", "/"));
        }
    }

    @Test
    void anAnswerOtherThanSwitchingProtocolsIsRefused() throws Exception {
        serve(key -> "HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".getBytes(StandardCharsets.US_ASCII));

        try (Socket s = new Socket(InetAddress.getLoopbackAddress(), server.getLocalPort())) {
            assertThrows(IOException.class, () -> WebSocketConnection.open(s.getInputStream(), s.getOutputStream(),
                    "h.example.org", "/"));
        }
    }

    /** A sink whose first write blocks until {@code release}: a peer that stopped reading. */
    private static final class StuckSink extends java.io.OutputStream {
        final java.util.concurrent.CountDownLatch entered = new java.util.concurrent.CountDownLatch(1);
        final java.util.concurrent.CountDownLatch release = new java.util.concurrent.CountDownLatch(1);
        private final ByteArrayOutputStream written = new ByteArrayOutputStream(); // what got through after the release

        @Override
        public void write(int b) throws IOException {
            write(new byte[] {(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            entered.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                throw new IOException(e);
            }
            synchronized (written) {
                written.write(b, off, len);
            }
        }

        byte[] written() {
            synchronized (written) {
                return written.toByteArray();
            }
        }
    }

    /** Starts a writer that sticks inside the sink, holding the write lock; returns once it is stuck. */
    private static Thread stickAWriter(WebSocketConnection ws, StuckSink sink) throws InterruptedException {
        Thread writer = new Thread(() -> {
            try {
                ws.out().write(pattern(5));
            } catch (IOException ignored) {
                // released at the end of the test
            }
        });
        writer.setDaemon(true);
        writer.start();
        assertTrue(sink.entered.await(5, TimeUnit.SECONDS));
        return writer;
    }

    @Test
    void aPongDoesNotBlockTheReaderBehindAStuckWriter() throws Exception {
        StuckSink sink = new StuckSink();
        byte[] incoming = concat(serverFrame(9, true, "ping".getBytes(StandardCharsets.US_ASCII)),
                serverFrame(2, true, pattern(10)));
        WebSocketConnection ws = WebSocketConnection.onUpgraded(new ByteArrayInputStream(incoming), sink);
        Thread writer = stickAWriter(ws, sink);
        try {
            byte[] got = CompletableFuture.supplyAsync(() -> {
                try {
                    return ws.in().readNBytes(10);
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            }).get(3, TimeUnit.SECONDS);
            assertArrayEquals(pattern(10), got);
        } finally {
            sink.release.countDown();
            writer.join(5000);
        }
    }

    @Test
    void aPongHeldBackBehindAStuckWriterIsSentOnceTheWriteIsThrough() throws Exception {
        StuckSink sink = new StuckSink();
        byte[] incoming = concat(serverFrame(9, true, "one".getBytes(StandardCharsets.US_ASCII)),
                serverFrame(9, true, "two".getBytes(StandardCharsets.US_ASCII)),
                serverFrame(2, true, pattern(10)));
        WebSocketConnection ws = WebSocketConnection.onUpgraded(new ByteArrayInputStream(incoming), sink);
        Thread writer = stickAWriter(ws, sink);
        try {
            byte[] got = CompletableFuture.supplyAsync(() -> {
                try {
                    return ws.in().readNBytes(10);
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            }).get(3, TimeUnit.SECONDS);
            assertArrayEquals(pattern(10), got);
        } finally {
            sink.release.countDown();
            writer.join(5000);
        }

        List<Frame> frames = clientFrames(sink.written());
        assertEquals(2, frames.size(), "the write, then one pong (the latest ping wins)");
        assertEquals(2, frames.get(0).opcode());
        assertEquals(10, frames.get(1).opcode());
        assertArrayEquals("two".getBytes(StandardCharsets.US_ASCII), frames.get(1).payload());
    }

    @Test
    void aCloseReplyDoesNotBlockTheReaderBehindAStuckWriter() throws Exception {
        StuckSink sink = new StuckSink();
        WebSocketConnection ws = WebSocketConnection.onUpgraded(
                new ByteArrayInputStream(serverFrame(8, true, new byte[] {0x03, (byte) 0xE8})), sink);
        Thread writer = stickAWriter(ws, sink);
        try {
            int end = CompletableFuture.supplyAsync(() -> {
                try {
                    return ws.in().read();
                } catch (IOException e) {
                    throw new IllegalStateException(e);
                }
            }).get(3, TimeUnit.SECONDS);
            assertEquals(-1, end);
        } finally {
            sink.release.countDown();
            writer.join(5000);
        }
    }
}
