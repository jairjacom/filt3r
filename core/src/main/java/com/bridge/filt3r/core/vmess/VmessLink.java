package com.bridge.filt3r.core.vmess;

import static com.bridge.filt3r.core.vmess.VmessSession.MAX_CHUNK;
import static com.bridge.filt3r.core.vmess.VmessSession.TAG;
import static com.bridge.filt3r.core.vmess.VmessSession.readFully;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketException;

import javax.net.ssl.SSLSocket;

import com.bridge.filt3r.core.http.WebSocketConnection;
import com.bridge.filt3r.core.socks.Link;

/**
 * The stream after the VMess request header: data both ways as sealed chunks. The server's reply header comes
 * with its first data, so it is read and checked on the first read, never while connecting. A chunk whose
 * sealed length is just the tag ends that direction.
 */
final class VmessLink implements Link {

    private final SSLSocket tls;
    private final WebSocketConnection ws; // null on plain TCP
    private final ChunkInput in;
    private final ChunkOutput out;

    /** @param ws the upgraded WebSocket on top of {@code tls}, or null to use the TLS stream directly */
    VmessLink(SSLSocket tls, WebSocketConnection ws, VmessSession session) throws IOException {
        this.tls = tls;
        this.ws = ws;
        this.in = new ChunkInput(ws == null ? tls.getInputStream() : ws.in(), session);
        this.out = new ChunkOutput(ws == null ? tls.getOutputStream() : ws.out(), session.requestChunks());
    }

    @Override
    public InputStream in() {
        return in;
    }

    @Override
    public OutputStream out() {
        return out;
    }

    @Override
    public void setReadTimeout(int ms) throws IOException {
        tls.setSoTimeout(ms);
    }

    /** Sends the end-of-data chunk, then half-closes TLS where the stack can (never over WebSocket: it has none). */
    @Override
    public void shutdownOutput() throws IOException {
        out.finish();
        if (ws != null) {
            return; // a Close frame would end both directions and cut the reply short
        }
        try {
            tls.shutdownOutput();
        } catch (UnsupportedOperationException | SocketException e) {
            // some TLS stacks cannot half-close, and a server that already closed has shut our side too:
            // either way the end chunk is out and the other side ends the stream
        }
    }

    @Override
    public void close() throws IOException {
        tls.close();
    }

    /** Writes each call as one or more chunks. */
    static final class ChunkOutput extends OutputStream {

        private final OutputStream sink;
        private final VmessSession.ChunkCipher cipher;
        private boolean finished;

        ChunkOutput(OutputStream sink, VmessSession.ChunkCipher cipher) {
            this.sink = sink;
            this.cipher = cipher;
        }

        @Override
        public void write(int b) throws IOException {
            write(new byte[] {(byte) b}, 0, 1);
        }

        @Override
        public synchronized void write(byte[] b, int off, int len) throws IOException {
            if (finished) {
                throw new IOException("vmess: write after end of data");
            }
            while (len > 0) {
                int n = Math.min(len, MAX_CHUNK - TAG);
                writeChunk(b, off, n);
                off += n;
                len -= n;
            }
        }

        @Override
        public void flush() throws IOException {
            sink.flush();
        }

        /** The empty chunk that tells the server no more data comes. Idempotent. */
        synchronized void finish() throws IOException {
            if (!finished) {
                writeChunk(new byte[0], 0, 0);
                finished = true;
            }
            sink.flush();
        }

        private void writeChunk(byte[] plain, int off, int len) throws IOException {
            int sealedLength = len + TAG;
            byte[] frame = new byte[2 + sealedLength];
            frame[0] = (byte) (sealedLength >> 8);
            frame[1] = (byte) sealedLength;
            cipher.sealInto(plain, off, len, frame, 2);
            sink.write(frame);
        }
    }

    /** Reads the reply header once, then the chunks. A stream that ends between chunks reads as end of data. */
    static final class ChunkInput extends InputStream {

        private final InputStream source;
        private final VmessSession session;
        private VmessSession.ChunkCipher cipher;
        private byte[] sealed; // allocated with the first chunk and reused, so an idle connection costs nothing
        private byte[] plain;
        private int limit;
        private int pos;
        private boolean ended;

        ChunkInput(InputStream source, VmessSession session) {
            this.source = source;
            this.session = session;
        }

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
            while (pos >= limit) {
                if (ended || !nextChunk()) {
                    return -1;
                }
            }
            int n = Math.min(len, limit - pos);
            System.arraycopy(plain, pos, b, off, n);
            pos += n;
            return n;
        }

        @Override
        public int available() {
            return limit - pos;
        }

        @Override
        public void close() throws IOException {
            source.close();
        }

        /** @return false at the end of the data */
        private boolean nextChunk() throws IOException {
            if (cipher == null) {
                if (!session.readResponseHeader(source)) {
                    ended = true; // the server closed before answering
                    return false;
                }
                cipher = session.responseChunks();
            }
            int hi = source.read();
            if (hi < 0) {
                ended = true;
                return false;
            }
            int lo = source.read();
            if (lo < 0) {
                throw new EOFException("vmess: chunk length cut short");
            }
            int size = (hi << 8) | lo;
            if (size < TAG || size > MAX_CHUNK) {
                throw new IOException("vmess: bad chunk length");
            }
            if (sealed == null) {
                sealed = new byte[MAX_CHUNK];
                plain = new byte[MAX_CHUNK - TAG];
            }
            readFully(source, sealed, 0, size);
            limit = cipher.openInto(sealed, 0, size, plain);
            pos = 0;
            if (limit == 0) {
                ended = true;
                return false;
            }
            return true;
        }
    }
}
