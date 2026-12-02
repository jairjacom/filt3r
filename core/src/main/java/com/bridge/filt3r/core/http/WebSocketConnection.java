package com.bridge.filt3r.core.http;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;

/**
 * A WebSocket client (RFC 6455) over an already connected stream, used as a byte pipe: bytes written
 * leave as masked binary frames, data frames received are handed out as one stream. Control frames are
 * handled here (ping is answered with pong, close ends the stream). No extensions, no sub-protocols, no
 * text conversion. Reading and writing may run on different threads; writes are serialised, and the reader never
 * waits behind a stuck writer: a close echo that finds a write in progress is dropped, and a pong is kept (the
 * latest wins) and sent by the writing thread as soon as its write is through.
 */
public final class WebSocketConnection {

    private static final String GUID = "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
    private static final int MAX_RESPONSE_HEAD = 8192;
    private static final int WRITE_CHUNK = 16 * 1024;

    private static final int OP_CONTINUATION = 0;
    private static final int OP_TEXT = 1;
    private static final int OP_BINARY = 2;
    private static final int OP_CLOSE = 8;
    private static final int OP_PING = 9;
    private static final int OP_PONG = 10;

    private static final SecureRandom RANDOM = new SecureRandom();

    private final InputStream source;
    private final OutputStream sink;
    private final ReentrantLock writeLock = new ReentrantLock();
    /** The payload of the latest ping the reader could not answer because a writer held the lock; null if none waits. */
    private final AtomicReference<byte[]> pendingPong = new AtomicReference<>();
    private final AtomicBoolean closeSent = new AtomicBoolean();
    private final Reader reader = new Reader();
    private final Writer writer = new Writer();

    private WebSocketConnection(InputStream source, OutputStream sink) {
        this.source = source;
        this.sink = sink;
    }

    /** Wraps a stream pair that has already completed the upgrade (tests, and {@link #open}). */
    static WebSocketConnection onUpgraded(InputStream source, OutputStream sink) {
        return new WebSocketConnection(source, sink);
    }

    /**
     * Sends the upgrade request and checks the answer: status 101 and the Sec-WebSocket-Accept value for our key.
     *
     * @param host the Host header value; the caller has checked it holds only host name characters
     * @param path the request target, starting with '/'; the caller has checked it holds only printable ASCII
     * @throws IOException if the server does not accept the upgrade
     */
    public static WebSocketConnection open(InputStream source, OutputStream sink, String host, String path)
            throws IOException {
        byte[] keyBytes = new byte[16];
        RANDOM.nextBytes(keyBytes);
        String key = Base64.getEncoder().encodeToString(keyBytes);
        String request = "GET " + path + " HTTP/1.1\r\n"
                + "Host: " + host + "\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Key: " + key + "\r\n"
                + "Sec-WebSocket-Version: 13\r\n\r\n";
        sink.write(request.getBytes(StandardCharsets.US_ASCII));
        sink.flush();

        String head = readHead(source);
        String[] lines = head.split("\r\n");
        String[] status = lines[0].split(" ", 3);
        if (status.length < 2 || !status[0].startsWith("HTTP/1.") || !status[1].equals("101")) {
            throw new IOException("websocket: upgrade refused");
        }
        String accept = null;
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon > 0 && lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT).equals("sec-websocket-accept")) {
                accept = lines[i].substring(colon + 1).trim();
            }
        }
        if (!expectedAccept(key).equals(accept)) {
            throw new IOException("websocket: bad accept key");
        }
        return new WebSocketConnection(source, sink);
    }

    /** The Sec-WebSocket-Accept value for a key: base64(SHA-1(key + GUID)). */
    static String expectedAccept(String key) {
        try {
            byte[] sha = MessageDigest.getInstance("SHA-1").digest((key + GUID).getBytes(StandardCharsets.US_ASCII));
            return Base64.getEncoder().encodeToString(sha);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-1 is part of every Java platform", e);
        }
    }

    /** Reads up to and including the blank line, one byte at a time so no payload byte is consumed. */
    private static String readHead(InputStream in) throws IOException {
        ByteArrayOutputStream head = new ByteArrayOutputStream(256);
        int matched = 0; // how much of CRLFCRLF has just been seen
        while (matched < 4) {
            int b = in.read();
            if (b < 0) {
                throw new EOFException("websocket: connection closed during upgrade");
            }
            if (head.size() >= MAX_RESPONSE_HEAD) {
                throw new IOException("websocket: upgrade answer too long");
            }
            head.write(b);
            matched = b == ((matched & 1) == 0 ? '\r' : '\n') ? matched + 1 : (b == '\r' ? 1 : 0);
        }
        return head.toString(StandardCharsets.ISO_8859_1);
    }

    /** The data bytes of the server's frames. */
    public InputStream in() {
        return reader;
    }

    /** Bytes written here become masked binary frames. */
    public OutputStream out() {
        return writer;
    }

    /** Sends a close frame (status 1000) once. The stream stays open: the server's answer still arrives. */
    void sendClose() throws IOException {
        sendClose(false);
    }

    private void sendClose(boolean dropIfBusy) throws IOException {
        if (closeSent.compareAndSet(false, true)) {
            writeFrame(OP_CLOSE, new byte[] {0x03, (byte) 0xE8}, 0, 2, dropIfBusy);
        }
    }

    private void writeFrame(int opcode, byte[] data, int off, int len) throws IOException {
        writeFrame(opcode, data, off, len, false);
    }

    /**
     * @param dropIfBusy for the close echo sent from the reading thread: another thread is writing, so it is dropped
     *                   instead of making the reader wait behind a peer that stopped reading
     */
    private void writeFrame(int opcode, byte[] data, int off, int len, boolean dropIfBusy) throws IOException {
        byte[] frame = maskedFrame(opcode, data, off, len);
        if (dropIfBusy) {
            if (!writeLock.tryLock()) {
                return;
            }
        } else {
            writeLock.lock();
        }
        try {
            if (opcode == OP_BINARY && closeSent.get()) {
                throw new IOException("websocket: closed"); // checked under the lock, so no data frame follows our Close
            }
            sink.write(frame);
            sink.flush();
        } finally {
            writeLock.unlock();
        }
        if (!dropIfBusy) {
            sendPendingPongQuietly(); // a pong the reader had to leave behind while this thread held the lock
        }
    }

    /**
     * Sends the pong the reader left in {@link #pendingPong}, if the lock is free; never waits for it. Whoever holds the
     * lock calls this again after it unlocks, so a pong set while the lock was busy is not left behind.
     */
    private void sendPendingPong() throws IOException {
        while (pendingPong.get() != null && writeLock.tryLock()) {
            try {
                byte[] payload = pendingPong.getAndSet(null);
                if (payload != null && !closeSent.get()) { // nothing follows our Close frame
                    sink.write(maskedFrame(OP_PONG, payload, 0, payload.length));
                    sink.flush();
                }
            } finally {
                writeLock.unlock();
            }
        }
    }

    /** For a writer: its own data is through, and a failing sink will fail its next write anyway. */
    private void sendPendingPongQuietly() {
        try {
            sendPendingPong();
        } catch (IOException ignored) {
            // the next write reports it
        }
    }

    private static byte[] maskedFrame(int opcode, byte[] data, int off, int len) {
        byte[] mask = new byte[4];
        RANDOM.nextBytes(mask);
        int lengthBytes = len < 126 ? 0 : 2; // a frame never exceeds WRITE_CHUNK, so the 8-byte form is not needed
        byte[] frame = new byte[2 + lengthBytes + 4 + len];
        frame[0] = (byte) (0x80 | opcode);
        int p = 1;
        if (lengthBytes == 0) {
            frame[p++] = (byte) (0x80 | len);
        } else {
            frame[p++] = (byte) (0x80 | 126);
            frame[p++] = (byte) (len >> 8);
            frame[p++] = (byte) len;
        }
        System.arraycopy(mask, 0, frame, p, 4);
        p += 4;
        for (int i = 0; i < len; i++) {
            frame[p + i] = (byte) (data[off + i] ^ mask[i & 3]);
        }
        return frame;
    }

    private final class Writer extends OutputStream {

        @Override
        public void write(int b) throws IOException {
            write(new byte[] {(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            for (int done = 0; done < len; done += WRITE_CHUNK) {
                writeFrame(OP_BINARY, b, off + done, Math.min(WRITE_CHUNK, len - done));
            }
        }

        @Override
        public void flush() throws IOException {
            writeLock.lock();
            try {
                sink.flush();
            } finally {
                writeLock.unlock();
            }
            sendPendingPongQuietly();
        }
    }

    private final class Reader extends InputStream {

        private long remaining; // payload bytes of the current data frame not yet handed out
        private byte[] mask; // only if the server (wrongly) masks its frames
        private long position; // bytes of the current frame already read, for the mask index
        private boolean ended;

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (len == 0) {
                return 0;
            }
            while (remaining == 0) {
                if (ended || !nextFrame()) {
                    ended = true;
                    return -1;
                }
            }
            int n = source.read(b, off, (int) Math.min(len, remaining));
            if (n < 0) {
                throw new EOFException("websocket: frame cut short");
            }
            if (mask != null) {
                for (int i = 0; i < n; i++) {
                    b[off + i] ^= mask[(int) ((position + i) & 3)];
                }
            }
            position += n;
            remaining -= n;
            return n;
        }

        @Override
        public int available() throws IOException {
            return remaining == 0 ? 0 : (int) Math.min(remaining, source.available());
        }

        @Override
        public void close() throws IOException {
            source.close();
        }

        /**
         * Reads frame headers until a data frame with payload is current (returns true) or the stream ends:
         * a close frame, or the connection closing between frames (returns false).
         */
        private boolean nextFrame() throws IOException {
            while (true) {
                int b0 = source.read();
                if (b0 < 0) {
                    return false;
                }
                int b1 = readByte();
                if ((b0 & 0x70) != 0) {
                    throw new IOException("websocket: unexpected extension bits");
                }
                int opcode = b0 & 0x0F;
                boolean masked = (b1 & 0x80) != 0;
                long length = b1 & 0x7F;
                if (length == 126) {
                    length = (readByte() << 8) | readByte();
                } else if (length == 127) {
                    length = 0;
                    for (int i = 0; i < 8; i++) {
                        length = (length << 8) | readByte();
                    }
                    if (length < 0 || length > Integer.MAX_VALUE) {
                        throw new IOException("websocket: frame too long");
                    }
                }
                byte[] frameMask = null;
                if (masked) {
                    frameMask = new byte[4];
                    readFully(frameMask, 4);
                }
                if (opcode >= 8) {
                    if (length > 125 || (b0 & 0x80) == 0) {
                        throw new IOException("websocket: bad control frame");
                    }
                    byte[] payload = new byte[(int) length];
                    readFully(payload, payload.length);
                    if (frameMask != null) {
                        for (int i = 0; i < payload.length; i++) {
                            payload[i] ^= frameMask[i & 3];
                        }
                    }
                    if (opcode == OP_CLOSE) {
                        try {
                            sendClose(true); // echo; the other side may already be gone
                        } catch (IOException ignored) {
                            // closing anyway
                        }
                        return false;
                    }
                    if (opcode == OP_PING) {
                        pendingPong.set(payload); // latest ping wins; an RFC 6455 endpoint must answer, if only late
                        sendPendingPong();
                    }
                    continue; // pong or ping handled
                }
                if (opcode != OP_CONTINUATION && opcode != OP_TEXT && opcode != OP_BINARY) {
                    throw new IOException("websocket: unknown frame type");
                }
                mask = frameMask;
                position = 0;
                remaining = length;
                if (length > 0) {
                    return true;
                }
            }
        }

        private int readByte() throws IOException {
            int b = source.read();
            if (b < 0) {
                throw new EOFException("websocket: frame cut short");
            }
            return b;
        }

        private void readFully(byte[] into, int len) throws IOException {
            for (int done = 0; done < len;) {
                int n = source.read(into, done, len - done);
                if (n < 0) {
                    throw new EOFException("websocket: frame cut short");
                }
                done += n;
            }
        }
    }
}
