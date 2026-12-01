package com.bridge.filt3r.core.socks;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.util.function.BooleanSupplier;

/**
 * Wraps the direct dialer so that a TLS connection made over it can hide its server name from a filter
 * that reads only the first packet or the first record.
 * <p>
 * {@link #dial} is the plain base dialer. {@link #forTls()} is the same dialer for callers whose first write is
 * a TLS ClientHello: while the switch is on, it rewrites that first write in two layers, so the server name
 * sits in neither the first TLS record nor the first TCP segment:
 * <ol>
 * <li>TLS record layer: the handshake record becomes two records, the first with {@value #FIRST_PAYLOAD} bytes
 * of payload. Five bytes are added to the stream; a server reassembles the message.</li>
 * <li>TCP layer: the first record ({@value #FIRST_PIECE} bytes) is written and flushed, then
 * {@value #PAUSE_MS} ms later the rest follows, so the two leave as separate segments.</li>
 * </ol>
 * Only the first write of a connection is touched, and only if it starts a TLS handshake record
 * ({@code 0x16 0x03}); every later write and any other first write passes through unchanged. A record too short to split
 * or one that is not complete when the caller flushes is also sent as it is.
 * <p>
 * Evidence: TCP segmentation with the name outside the first segment and TLS record fragmentation both
 * circumvent the Great Firewall (Niere, Univ. Paderborn 2023, https://upb-syssec.github.io/blog/2023/record-fragmentation/),
 * and TCP segmentation bypasses the Russian TSPU (Xue et al., IMC 2022, https://ensa.fi/papers/tspu-imc22.pdf).
 * A filter that reassembles packets and records still sees the name.
 */
public final class FragmentingDialer implements Dialer {

    /** Payload bytes in the first of the two handshake records. */
    static final int FIRST_PAYLOAD = 8;
    /** Pause between the two pieces so they leave as separate TCP segments. */
    static final int PAUSE_MS = 10;
    private static final int RECORD_HEADER = 5;
    /** Bytes of the first piece: one record header plus {@link #FIRST_PAYLOAD}. */
    static final int FIRST_PIECE = RECORD_HEADER + FIRST_PAYLOAD;
    private static final int HANDSHAKE_RECORD = 0x16;
    private static final int TLS_MAJOR_VERSION = 0x03;
    /** The largest payload a TLS record may carry; a header that claims more is not a hello. */
    private static final int MAX_PAYLOAD = 16384;

    private final Dialer base;
    private final Dialer tls;

    /** @param enabled read at each new TLS connection, so a change applies from the next one */
    public FragmentingDialer(Dialer base, BooleanSupplier enabled) {
        this.base = base;
        this.tls = new TlsView(base, enabled);
    }

    @Override
    public Link dial(InetAddress address, int port, int timeoutMs) throws IOException {
        return base.dial(address, port, timeoutMs);
    }

    @Override
    public String exitId() {
        return base.exitId();
    }

    @Override
    public Dialer forTls() {
        return tls;
    }

    private static final class TlsView implements Dialer {

        private final Dialer base;
        private final BooleanSupplier enabled;

        TlsView(Dialer base, BooleanSupplier enabled) {
            this.base = base;
            this.enabled = enabled;
        }

        @Override
        public Link dial(InetAddress address, int port, int timeoutMs) throws IOException {
            boolean split = enabled.getAsBoolean();
            Link link = base.dial(address, port, timeoutMs);
            if (!split) {
                return link;
            }
            try {
                return new SplitLink(link, new FirstRecordSplitter(link.out()));
            } catch (IOException | RuntimeException e) {
                try {
                    link.close();
                } catch (IOException ignored) {
                    // nothing to do
                }
                throw e;
            }
        }

        @Override
        public String exitId() {
            return base.exitId();
        }

        @Override
        public Dialer forTls() {
            return this;
        }
    }

    /** The link with its write side replaced; reading and closing are the wrapped link's. */
    private static final class SplitLink implements Link {

        private final Link link;
        private final OutputStream out;

        SplitLink(Link link, OutputStream out) {
            this.link = link;
            this.out = out;
        }

        @Override
        public java.io.InputStream in() throws IOException {
            return link.in();
        }

        @Override
        public OutputStream out() {
            return out;
        }

        @Override
        public void setReadTimeout(int ms) throws IOException {
            link.setReadTimeout(ms);
        }

        @Override
        public void shutdownOutput() throws IOException {
            link.shutdownOutput();
        }

        @Override
        public void close() throws IOException {
            link.close();
        }
    }

    /** Holds the start of the stream until the first TLS record is whole, sends it in two pieces, then passes everything on. */
    private static final class FirstRecordSplitter extends OutputStream {

        private final OutputStream out;
        private final ByteArrayOutputStream pending = new ByteArrayOutputStream();
        private boolean passThrough;

        FirstRecordSplitter(OutputStream out) {
            this.out = out;
        }

        @Override
        public void write(int b) throws IOException {
            write(new byte[] {(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            if (passThrough) {
                out.write(b, off, len);
                return;
            }
            pending.write(b, off, len);
            byte[] p = pending.toByteArray();
            if ((p.length >= 1 && (p[0] & 0xFF) != HANDSHAKE_RECORD) || (p.length >= 2 && (p[1] & 0xFF) != TLS_MAJOR_VERSION)) {
                release(p);
                return;
            }
            if (p.length < RECORD_HEADER) {
                return;
            }
            int payload = ((p[3] & 0xFF) << 8) | (p[4] & 0xFF);
            if (payload <= FIRST_PAYLOAD || payload > MAX_PAYLOAD) {
                release(p);
                return;
            }
            int record = RECORD_HEADER + payload;
            if (p.length < record) {
                return; // wait for the rest of the record
            }
            passThrough = true;
            sendSplit(p, record);
        }

        private void sendSplit(byte[] p, int record) throws IOException {
            int rest = record - FIRST_PIECE;
            byte[] first = new byte[FIRST_PIECE];
            System.arraycopy(p, 0, first, 0, 3); // type and version
            first[3] = 0;
            first[4] = FIRST_PAYLOAD;
            System.arraycopy(p, RECORD_HEADER, first, RECORD_HEADER, FIRST_PAYLOAD);
            byte[] second = new byte[RECORD_HEADER + rest];
            System.arraycopy(p, 0, second, 0, 3);
            second[3] = (byte) (rest >> 8);
            second[4] = (byte) rest;
            System.arraycopy(p, FIRST_PIECE, second, RECORD_HEADER, rest);
            out.write(first);
            out.flush();
            try {
                Thread.sleep(PAUSE_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("interrupted between the two hello pieces");
            }
            out.write(second);
            if (p.length > record) {
                out.write(p, record, p.length - record);
            }
        }

        /** Gives up splitting: sends what is held as it is and passes everything after it. */
        private void release(byte[] p) throws IOException {
            passThrough = true;
            if (p.length > 0) {
                out.write(p);
            }
        }

        @Override
        public void flush() throws IOException {
            if (!passThrough) {
                release(pending.toByteArray()); // an incomplete first record is not held back
            }
            out.flush();
        }

        @Override
        public void close() throws IOException {
            out.close();
        }
    }
}
