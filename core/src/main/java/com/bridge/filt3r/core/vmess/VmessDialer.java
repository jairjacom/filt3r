package com.bridge.filt3r.core.vmess;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.util.Random;
import java.util.function.LongSupplier;

import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

import com.bridge.filt3r.core.http.LinkSocket;
import com.bridge.filt3r.core.http.WebSocketConnection;
import com.bridge.filt3r.core.nodes.NodeText;
import com.bridge.filt3r.core.socks.Dialer;
import com.bridge.filt3r.core.socks.Link;

/**
 * Reaches destinations through one VMess AEAD server: TLS to the server (certificate checked against the node's
 * server name), optionally a WebSocket upgrade, then the VMess request, then the data as chunks (inside binary
 * frames over WebSocket). No Mux, legacy authentication not built.
 * The request asks for the standard chunk stream and nothing else (no metadata masking, no padding, no authenticated
 * length), which every VMess AEAD server accepts.
 * Wire format: https://www.v2fly.org/en_US/developer/protocols/vmess.html (see {@link VmessSession}). The server
 * rejects a request whose clock is more than 90 seconds off, which shows up as a failed node test.
 */
public final class VmessDialer implements Dialer {

    private final byte[] cmdKey;
    private final VmessCipher cipher;
    private final String serverName;
    private final InetAddress serverAddress;
    private final int serverPort;
    private final Dialer transport;
    private final boolean webSocket;
    private final String wsHost;
    private final String wsPath;
    private final SSLSocketFactory tlsFactory;
    private final Random random;
    private final LongSupplier epochSeconds;

    /**
     * @param transport  opens the plain TCP connection to the server (outside the VPN)
     * @param tlsFactory the app passes the platform default; only tests pass another one (which is why
     *                   this constructor is not public: nothing outside the package can turn the check off)
     */
    VmessDialer(VmessNode node, Dialer transport, SSLSocketFactory tlsFactory) throws IOException {
        this(node, transport, tlsFactory, new SecureRandom(), () -> System.currentTimeMillis() / 1000);
    }

    VmessDialer(VmessNode node, Dialer transport, SSLSocketFactory tlsFactory, Random random,
            LongSupplier epochSeconds) throws IOException {
        this.cmdKey = VmessKdf.cmdKey(NodeText.uuidBytes(node.uuid));
        this.cipher = node.cipher;
        this.serverName = node.serverName;
        this.serverAddress = node.address();
        this.serverPort = node.port;
        this.transport = transport;
        this.webSocket = node.webSocket;
        this.wsHost = node.wsHost.isEmpty() ? node.serverName : node.wsHost;
        this.wsPath = node.wsPath;
        this.tlsFactory = tlsFactory;
        this.random = random;
        this.epochSeconds = epochSeconds;
    }

    /** @throws VmessCertificateException if the server's certificate fails the check (never fixes itself) */
    @Override
    public Link dial(InetAddress address, int port, int timeoutMs) throws IOException {
        Link raw = transport.dial(serverAddress, serverPort, timeoutMs);
        LinkSocket plain = new LinkSocket(raw, serverAddress, serverPort);
        try {
            plain.setSoTimeout(timeoutMs);
            SSLSocket tls = plain.secure(tlsFactory, serverName, serverPort);
            handshake(tls);
            WebSocketConnection ws = webSocket
                    ? WebSocketConnection.open(tls.getInputStream(), tls.getOutputStream(), wsHost, wsPath) : null;
            VmessSession session = new VmessSession(cmdKey, cipher, random);
            OutputStream out = ws == null ? tls.getOutputStream() : ws.out();
            out.write(session.requestHeader(address, port, epochSeconds.getAsLong()));
            out.flush();
            tls.setSoTimeout(0);
            return new VmessLink(tls, ws, session);
        } catch (IOException e) {
            closeQuietly(plain);
            throw e;
        }
    }

    private static void handshake(SSLSocket tls) throws IOException {
        try {
            tls.startHandshake();
        } catch (SSLHandshakeException | SSLPeerUnverifiedException e) {
            if (e instanceof SSLPeerUnverifiedException || failedOnCertificate(e)) {
                throw new VmessCertificateException(e);
            }
            throw e;
        }
    }

    private static boolean failedOnCertificate(Throwable e) {
        for (Throwable t = e; t != null; t = t.getCause()) {
            if (t instanceof CertificateException) {
                return true;
            }
        }
        return false;
    }

    private static void closeQuietly(LinkSocket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // already failing
        }
    }
}
