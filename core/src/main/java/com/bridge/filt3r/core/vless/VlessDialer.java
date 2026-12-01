package com.bridge.filt3r.core.vless;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.security.cert.CertificateException;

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
 * Reaches destinations through one VLESS server: TLS to the server (certificate checked against the
 * node's server name), optionally a WebSocket upgrade, then the VLESS request, then the plain byte
 * stream (inside binary frames over WebSocket). TCP only, no flow, no Mux.
 * Wire format (version 0): https://xray-internals.hidandelion.com/protocols/vless.html
 * Request: version 0, 16 UUID bytes, addons length 0, command 1 (TCP), port (2 bytes big-endian), address
 * type (1 IPv4, 2 domain, 3 IPv6), address. Reply: version 0, addons length, addons, then payload.
 */
public final class VlessDialer implements Dialer {

    private static final int VERSION = 0;
    private static final int NO_ADDONS = 0;
    private static final int CMD_TCP = 1;
    private static final int ATYP_IPV4 = 1;
    private static final int ATYP_IPV6 = 3;

    private final byte[] uuid;
    private final String serverName;
    private final InetAddress serverAddress;
    private final int serverPort;
    private final Dialer transport;
    private final SSLSocketFactory tlsFactory;
    private final boolean webSocket;
    private final String wsHost;
    private final String wsPath;

    /**
     * @param transport  opens the plain TCP connection to the server (outside the VPN)
     * @param tlsFactory the app passes the platform default; only tests pass another one (which is why
     *                   this constructor is not public: nothing outside the package can turn the check off)
     */
    VlessDialer(VlessNode node, Dialer transport, SSLSocketFactory tlsFactory) throws IOException {
        this.uuid = NodeText.uuidBytes(node.uuid);
        this.serverName = node.serverName;
        this.serverAddress = node.address();
        this.serverPort = node.port;
        this.transport = transport;
        this.tlsFactory = tlsFactory;
        this.webSocket = node.webSocket;
        this.wsHost = node.wsHost.isEmpty() ? node.serverName : node.wsHost;
        this.wsPath = node.wsPath;
    }

    /** @throws VlessCertificateException if the server's certificate fails the check (never fixes itself) */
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
            OutputStream out = ws == null ? tls.getOutputStream() : ws.out();
            out.write(request(address, port));
            out.flush();
            tls.setSoTimeout(0);
            return new VlessLink(tls, ws);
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
                throw new VlessCertificateException(e);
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

    /** The request header; the payload follows as the stream. The destination is always an IP address. */
    private byte[] request(InetAddress address, int port) {
        byte[] ip = address.getAddress();
        ByteArrayOutputStream out = new ByteArrayOutputStream(40);
        out.write(VERSION);
        out.writeBytes(uuid);
        out.write(NO_ADDONS);
        out.write(CMD_TCP);
        out.write(port >> 8);
        out.write(port);
        out.write(ip.length == 4 ? ATYP_IPV4 : ATYP_IPV6);
        out.writeBytes(ip);
        return out.toByteArray();
    }

    private static void closeQuietly(LinkSocket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // already failing
        }
    }
}
