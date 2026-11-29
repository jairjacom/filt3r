package com.bridge.filt3r.core.vless;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

import javax.net.ssl.SSLSocket;

import com.bridge.filt3r.core.socks.Link;

/**
 * The stream after the VLESS request. The server answers with a version byte and an addons length
 * (then the addons) only when it has data for us, so the answer header is read and dropped on the first
 * read, never while connecting.
 */
final class VlessLink implements Link {

    private final SSLSocket tls;
    private final InputStream in;

    VlessLink(SSLSocket tls) throws IOException {
        this.tls = tls;
        this.in = new ResponseHeaderSkipper(tls.getInputStream());
    }

    @Override
    public InputStream in() {
        return in;
    }

    @Override
    public OutputStream out() throws IOException {
        return tls.getOutputStream();
    }

    @Override
    public void setReadTimeout(int ms) throws IOException {
        tls.setSoTimeout(ms);
    }

    @Override
    public void shutdownOutput() throws IOException {
        try {
            tls.shutdownOutput();
        } catch (UnsupportedOperationException e) {
            tls.getOutputStream().flush(); // some TLS stacks cannot half-close; the other side ends the stream
        }
    }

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
