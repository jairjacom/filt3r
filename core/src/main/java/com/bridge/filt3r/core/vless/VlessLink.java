package com.bridge.filt3r.core.vless;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

import javax.net.ssl.SSLSocket;

import com.bridge.filt3r.core.http.WebSocketConnection;
import com.bridge.filt3r.core.socks.Link;

/**
 * The stream after the VLESS request. The server answers with a version byte and an addons length (then
 * the addons) only when it has data for us, so the answer header is read and dropped on the first
 * read, never while connecting. Over WebSocket the same bytes travel inside binary frames.
 */
final class VlessLink implements Link {

    private final SSLSocket tls;
    private final WebSocketConnection ws; // null on plain TCP
    private final InputStream in;
    private final OutputStream out;

    /** @param ws the upgraded WebSocket on top of {@code tls}, or null to use the TLS stream directly */
    VlessLink(SSLSocket tls, WebSocketConnection ws) throws IOException {
        this.tls = tls;
        this.ws = ws;
        this.in = new ResponseHeaderSkipper(ws == null ? tls.getInputStream() : ws.in());
        this.out = ws == null ? tls.getOutputStream() : ws.out();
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

    @Override
    public void shutdownOutput() throws IOException {
        if (ws != null) {
            // WebSocket has no half-close: a Close frame would end both directions and cut the reply short
            tls.getOutputStream().flush();
            return;
        }
        try {
            tls.shutdownOutput();
        } catch (UnsupportedOperationException e) {
            tls.getOutputStream().flush(); // some TLS stacks cannot half-close; the other side ends the stream
        }
    }

    /**
     * No Close frame here: a writer blocked on a full send buffer holds the WebSocket write lock, and closing
     * must still reach {@code tls.close()} to wake it.
     */
    @Override
    public void close() throws IOException {
        tls.close();
    }

    /** Reads version (must be 0) and addons length, skips the addons, then passes the payload through. */
    static final class ResponseHeaderSkipper extends InputStream {

        private final InputStream source;
        private boolean headerDone;

        ResponseHeaderSkipper(InputStream source) {
            this.source = source;
        }

        @Override
        public int read() throws IOException {
            byte[] one = new byte[1];
            return read(one, 0, 1) < 0 ? -1 : one[0] & 0xFF;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            if (!headerDone) {
                if (len == 0) {
                    return 0;
                }
                if (!readHeader()) {
                    return -1; // the server closed before answering
                }
                headerDone = true;
            }
            return source.read(b, off, len);
        }

        @Override
        public int available() throws IOException {
            return headerDone ? source.available() : 0;
        }

        @Override
        public void close() throws IOException {
            source.close();
        }

        /** @return false if the stream ended before any header byte */
        private boolean readHeader() throws IOException {
            int version = source.read();
            if (version < 0) {
                return false;
            }
            if (version != 0) {
                throw new IOException("vless: unexpected reply version");
            }
            int addons = source.read();
            if (addons < 0) {
                throw new EOFException("vless: reply header cut short");
            }
            for (int left = addons; left > 0;) {
                long skipped = source.skip(left);
                if (skipped <= 0) {
                    if (source.read() < 0) {
                        throw new EOFException("vless: reply header cut short");
                    }
                    skipped = 1;
                }
                left -= (int) skipped;
            }
            return true;
        }
    }
}
