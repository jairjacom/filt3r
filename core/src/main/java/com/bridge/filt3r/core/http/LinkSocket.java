package com.bridge.filt3r.core.http;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.security.cert.CertPathValidatorException;
import java.security.cert.CertPathValidatorException.BasicReason;
import java.security.cert.CertificateException;
import java.security.cert.CertificateExpiredException;
import java.security.cert.CertificateNotYetValidException;

import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

import com.bridge.filt3r.core.socks.Link;

/** Presents a {@link Link} as a connected Socket, so TLS can run over a connection carried through a node. */
public final class LinkSocket extends Socket {

    private final Link link;
    private final InetAddress address;
    private final int port;
    private boolean closed;
    private int timeoutMs;

    public LinkSocket(Link link, InetAddress address, int port) {
        this.link = link;
        this.address = address;
        this.port = port;
    }

    /**
     * Starts TLS over this connection. The certificate must match {@code serverName}. The caller
     * runs the handshake and closes this socket on failure.
     */
    public SSLSocket secure(SSLSocketFactory factory, String serverName, int serverPort) throws IOException {
        SSLSocket tls = (SSLSocket) factory.createSocket(this, serverName, serverPort, true);
        SSLParameters parameters = tls.getSSLParameters();
        parameters.setEndpointIdentificationAlgorithm("HTTPS");
        tls.setSSLParameters(parameters);
        return tls;
    }

    /**
     * {@link #secure} plus the handshake, for a node's dialer. A server certificate that fails the check
     * throws {@link NodeCertificateException}; any other handshake failure stays a plain IOException. The
     * caller closes this socket on failure.
     */
    public SSLSocket startTls(SSLSocketFactory factory, String serverName, int serverPort) throws IOException {
        SSLSocket tls = secure(factory, serverName, serverPort);
        try {
            tls.startHandshake();
        } catch (SSLHandshakeException | SSLPeerUnverifiedException e) {
            if (isPermanentCertificateFailure(e)) {
                throw new NodeCertificateException(e);
            }
            throw e;
        }
        return tls;
    }

    /**
     * TLS to the server plus, when {@code wsPath} is not null, the WebSocket upgrade: the transport VLESS and VMess
     * share. The caller then writes its protocol request with {@link Tunnel#sendRequest} and closes this socket on
     * failure.
     *
     * @param timeoutMs the limit for connecting and for the TLS and upgrade handshakes
     * @param wsHost    the Host header of the upgrade request (ignored without WebSocket)
     * @param wsPath    the request path of the upgrade, or null for plain TLS
     */
    public Tunnel openTunnel(int timeoutMs, SSLSocketFactory factory, String serverName, int serverPort, String wsHost,
            String wsPath) throws IOException {
        setSoTimeout(timeoutMs);
        SSLSocket tls = startTls(factory, serverName, serverPort);
        WebSocketConnection ws = wsPath == null
                ? null : WebSocketConnection.open(tls.getInputStream(), tls.getOutputStream(), wsHost, wsPath);
        return new Tunnel(tls, ws);
    }

    /** An open TLS connection to a node, with the WebSocket on top of it when the node uses one. */
    public record Tunnel(SSLSocket tls, WebSocketConnection ws) {

        /** Sends the protocol's request header (inside a binary frame over WebSocket) and lifts the handshake timeout. */
        public void sendRequest(byte[] request) throws IOException {
            OutputStream out = ws == null ? tls.getOutputStream() : ws.out();
            out.write(request);
            out.flush();
            tls.setSoTimeout(0);
        }
    }

    /**
     * Whether a failed handshake is a certificate that will not get better soon: a name that does not match or a
     * chain that is not trusted. A certificate that is expired or not yet valid (a wrong phone clock) is not, so
     * it takes the ordinary three strikes and the node comes back when the clock is right. Never accepts anything:
     * the handshake has failed either way (ADR 0007).
     */
    static boolean isPermanentCertificateFailure(Throwable e) {
        boolean certificate = false;
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof CertificateExpiredException || t instanceof CertificateNotYetValidException) {
                return false;
            }
            if (t instanceof CertPathValidatorException cpv && (cpv.getReason() == BasicReason.EXPIRED
                    || cpv.getReason() == BasicReason.NOT_YET_VALID)) {
                return false;
            }
            certificate |= t instanceof CertificateException || t instanceof SSLPeerUnverifiedException;
        }
        return certificate;
    }

    /** For a failing connect: closes without hiding the error that is already being thrown. */
    public void closeQuietly() {
        try {
            close();
        } catch (IOException ignored) {
            // already failing
        }
    }

    @Override
    public InputStream getInputStream() throws IOException {
        return link.in();
    }

    @Override
    public OutputStream getOutputStream() throws IOException {
        return link.out();
    }

    @Override
    public synchronized void setSoTimeout(int timeout) throws java.net.SocketException {
        try {
            link.setReadTimeout(timeout);
        } catch (IOException e) {
            throw new java.net.SocketException(e.getMessage());
        }
        timeoutMs = timeout;
    }

    @Override
    public synchronized int getSoTimeout() {
        return timeoutMs;
    }

    @Override
    public void shutdownOutput() throws IOException {
        link.shutdownOutput();
    }

    @Override
    public synchronized void close() throws IOException {
        closed = true;
        link.close();
    }

    @Override
    public boolean isConnected() {
        return true;
    }

    @Override
    public synchronized boolean isClosed() {
        return closed;
    }

    @Override
    public InetAddress getInetAddress() {
        return address;
    }

    @Override
    public int getPort() {
        return port;
    }

    @Override
    public void setTcpNoDelay(boolean on) {
        // the link's own socket already has it set
    }

    @Override
    public void setKeepAlive(boolean on) {
        // not meaningful for a carried connection
    }
}
