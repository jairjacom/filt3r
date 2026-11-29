package com.bridge.filt3r.core.vless;

import static com.bridge.filt3r.core.nodes.NodeText.cleanName;
import static com.bridge.filt3r.core.nodes.NodeText.decodeUrl;
import static com.bridge.filt3r.core.nodes.NodeText.encodeUrl;
import static com.bridge.filt3r.core.nodes.NodeText.isSetAndNot;
import static com.bridge.filt3r.core.nodes.NodeText.isTrue;
import static com.bridge.filt3r.core.nodes.NodeText.readQuery;

import java.io.IOException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import javax.net.ssl.SSLSocketFactory;

import com.bridge.filt3r.core.nodes.Node;
import com.bridge.filt3r.core.nodes.NodeText;
import com.bridge.filt3r.core.socks.Dialer;
import com.bridge.filt3r.core.util.IpLiteral;
import com.bridge.filt3r.core.util.Text;
import com.bridge.filt3r.core.vless.VlessRejectedException.Reason;

/**
 * One VLESS server over TLS on TCP, parsed from a {@code vless://} link. Only nodes that can be
 * checked are accepted (.scratch/vless/spec.md): TLS, an IP address host, a server name for the
 * certificate check, no request to skip that check, no flow, no other transport. Never log or print
 * this object's fields.
 */
public final class VlessNode extends Node {

    private static final int MAX_LINK = 2048;
    private static final Pattern SERVER_NAME = Pattern.compile("[A-Za-z0-9]([A-Za-z0-9.-]{0,251}[A-Za-z0-9])?");
    private static final Pattern UUID = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    /** The user id in lower case, canonical 8-4-4-4-12 form. */
    public final String uuid;
    /** The name the certificate is checked against, and sent as SNI. */
    public final String serverName;

    private VlessNode(String uuid, String host, int port, String serverName, String name) {
        super(host, port, name);
        this.uuid = uuid;
        this.serverName = serverName;
    }

    /**
     * Reads {@code vless://uuid@host:port?security=tls&sni=name#display-name}. A refusal is reported in
     * this order: other transport, no TLS, flow, encryption, insecure certificate, host name, no server name.
     *
     * @throws VlessRejectedException   if the link is well formed but not usable
     * @throws IllegalArgumentException if the link is malformed or too long
     */
    public static VlessNode parse(String uri) {
        String s = uri.trim();
        if (s.length() > MAX_LINK) {
            throw new IllegalArgumentException("link too long");
        }
        if (!s.regionMatches(true, 0, "vless://", 0, 8)) {
            throw new IllegalArgumentException("not a vless:// URL");
        }
        s = s.substring(8);
        String name = "";
        int hash = s.indexOf('#');
        if (hash >= 0) {
            name = decodeUrl(s.substring(hash + 1));
            s = s.substring(0, hash);
        }
        Map<String, String> query = new HashMap<>();
        int question = s.indexOf('?');
        if (question >= 0) {
            readQuery(s.substring(question + 1), query);
            s = s.substring(0, question);
        }
        s = Text.trimTrailing(s, '/');

        int at = s.lastIndexOf('@');
        if (at <= 0) {
            throw new IllegalArgumentException("missing uuid@");
        }
        String uuid = decodeUrl(s.substring(0, at));
        NodeText.HostPort endpoint = NodeText.parseHostPort(s.substring(at + 1));
        return of(uuid, endpoint.host(), endpoint.port(), query, name);
    }

    /**
     * The same checks as {@link #parse}, for fields that did not come from a link (a Clash proxy).
     *
     * @param query link option names in lower case: type, network, security, headertype, flow, encryption,
     *              plugin, sni, peer, host, allowinsecure, insecure, skip-cert-verify
     * @throws VlessRejectedException   if the node is not usable
     * @throws IllegalArgumentException if the uuid, host or port is missing or invalid
     */
    public static VlessNode of(String uuid, String host, int port, Map<String, String> query, String name) {
        if (uuid == null || !UUID.matcher(uuid).matches() || host == null || host.isEmpty() || port < 1
                || port > 65535) {
            throw new IllegalArgumentException("bad uuid or host, or bad port");
        }
        String security = query.getOrDefault("security", "").toLowerCase(Locale.ROOT);
        if (usesOtherTransport(query, security)) {
            throw new VlessRejectedException(Reason.OTHER_TRANSPORT);
        }
        if (!security.equals("tls")) {
            throw new VlessRejectedException(Reason.NO_TLS);
        }
        if (!query.getOrDefault("flow", "").isEmpty()) {
            throw new VlessRejectedException(Reason.FLOW);
        }
        if (isSetAndNot(query.get("encryption"), "none")) {
            throw new VlessRejectedException(Reason.ENCRYPTION);
        }
        if (isTrue(query.get("allowinsecure")) || isTrue(query.get("insecure"))
                || isTrue(query.get("skip-cert-verify"))) {
            throw new VlessRejectedException(Reason.INSECURE_CERTIFICATE);
        }
        if (IpLiteral.parse(host) == null) {
            throw new VlessRejectedException(Reason.HOST_NAME);
        }
        String serverName = query.getOrDefault("sni", "");
        if (serverName.isEmpty()) {
            serverName = query.getOrDefault("peer", "");
        }
        if (serverName.isEmpty()) {
            serverName = query.getOrDefault("host", "");
        }
        if (!SERVER_NAME.matcher(serverName).matches() || IpLiteral.parse(serverName) != null) {
            throw new VlessRejectedException(Reason.NO_SERVER_NAME);
        }
        return new VlessNode(uuid.toLowerCase(Locale.ROOT), host, port, serverName,
                cleanName(name == null ? "" : name));
    }

    @Override
    public Protocol protocol() {
        return Protocol.VLESS;
    }

    @Override
    public String toUri() {
        return "vless://" + uuid + "@" + NodeText.linkHost(host) + ":" + port
                + "?encryption=none&security=tls&type=tcp&sni=" + encodeUrl(serverName) + "#" + encodeUrl(name);
    }

    @Override
    public Dialer dialer(Dialer transport) throws IOException {
        return new VlessDialer(this, transport, (SSLSocketFactory) SSLSocketFactory.getDefault());
    }

    @Override
    public Node withHost(String newHost) {
        return new VlessNode(uuid, newHost, port, serverName, name);
    }

    @Override
    public Node withName(String newName) {
        return new VlessNode(uuid, host, port, serverName, cleanName(newName));
    }

    /** The 16 raw bytes of the uuid, as sent in the request header. */
    byte[] uuidBytes() {
        String hex = uuid.replace("-", "");
        byte[] out = new byte[16];
        for (int i = 0; i < 16; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        }
        return out;
    }

    /** Anything but TCP framing under TLS: another network, an HTTP camouflage header, Reality, a plugin. */
    private static boolean usesOtherTransport(Map<String, String> q, String security) {
        return isSetAndNot(q.get("type"), "tcp") && isSetAndNot(q.get("type"), "raw")
                || isSetAndNot(q.get("network"), "tcp") && isSetAndNot(q.get("network"), "raw")
                || isSetAndNot(q.get("headertype"), "none")
                || !q.getOrDefault("plugin", "").isEmpty()
                || !(security.isEmpty() || security.equals("none") || security.equals("tls"));
    }
}
