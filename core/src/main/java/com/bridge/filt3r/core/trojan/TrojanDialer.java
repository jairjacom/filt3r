package com.bridge.filt3r.core.trojan;

import java.io.IOException;
import java.io.ByteArrayOutputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.cert.CertificateException;

import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

import com.bridge.filt3r.core.http.LinkSocket;
import com.bridge.filt3r.core.socks.Dialer;
import com.bridge.filt3r.core.socks.Link;

/**
 * Reaches destinations through one Trojan server: TLS to the server (certificate checked against
 * the node's server name), then the Trojan request, then the plain byte stream. TCP only.
 * Protocol: https://github.com/trojan-gfw/trojan/blob/master/docs/protocol.md
 */
public final class TrojanDialer implements Dialer {

    private static final int CMD_CONNECT = 1;
    private static final int ATYP_IPV4 = 1;
    private static final int ATYP_IPV6 = 4;

    private final byte[] passwordHash;
    private final String serverName;
    private final InetAddress serverAddress;
    private final int serverPort;
    private final Dialer transport;
    private final SSLSocketFactory tlsFactory;

    /**
     * @param transport  opens the plain TCP connection to the server (outside the VPN)
     * @param tlsFactory the app passes the platform default; only tests pass another one
     */
    public TrojanDialer(TrojanNode node, Dialer transport, SSLSocketFactory tlsFactory) throws IOException {
        this.passwordHash = hexSha224(node.password);
        this.serverName = node.serverName;
        this.serverAddress = node.address();
        this.serverPort = node.port;
        this.transport = transport;
        this.tlsFactory = tlsFactory;
    }

    /** @throws TrojanCertificateException if the server's certificate fails the check (never fixes itself) */
    @Override
    public Link dial(InetAddress address, int port, int timeoutMs) throws IOException {
        Link raw = transport.dial(serverAddress, serverPort, timeoutMs);
        LinkSocket plain = new LinkSocket(raw, serverAddress, serverPort);
        try {
            plain.setSoTimeout(timeoutMs);
            SSLSocket tls = (SSLSocket) tlsFactory.createSocket(plain, serverName, serverPort, true);
            SSLParameters parameters = tls.getSSLParameters();
            parameters.setEndpointIdentificationAlgorithm("HTTPS"); // certificate must match the server name
            tls.setSSLParameters(parameters);
            handshake(tls);
            OutputStream out = tls.getOutputStream();
            out.write(request(address, port));
            out.flush();
            tls.setSoTimeout(0);
            return new TrojanLink(tls);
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
                throw new TrojanCertificateException(e);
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

    /** hex(SHA224(password)), CRLF, CONNECT request, CRLF. The payload follows as the stream. */
    private byte[] request(InetAddress address, int port) {
        byte[] ip = address.getAddress();
        ByteArrayOutputStream out = new ByteArrayOutputStream(80);
        out.writeBytes(passwordHash);
        out.writeBytes(new byte[] {'\r', '\n', CMD_CONNECT, (byte) (ip.length == 4 ? ATYP_IPV4 : ATYP_IPV6)});
        out.writeBytes(ip);
        out.writeBytes(new byte[] {(byte) (port >> 8), (byte) port, '\r', '\n'});
        return out.toByteArray();
    }

    private static byte[] hexSha224(String password) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-224").digest(password.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(56);
            for (byte b : digest) {
                hex.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return hex.toString().getBytes(StandardCharsets.US_ASCII);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-224 is part of every Java platform", e);
        }
    }

    private static void closeQuietly(LinkSocket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // already failing
        }
    }
}
