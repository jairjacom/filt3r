package com.bridge.filt3r.core.trojan;

import static com.bridge.filt3r.core.nodes.NodeText.decodeUrl;
import static com.bridge.filt3r.core.nodes.NodeText.encodeUrl;

import java.io.IOException;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import javax.net.ssl.SSLSocketFactory;

import com.bridge.filt3r.core.nodes.Node;
import com.bridge.filt3r.core.nodes.NodeText;
import com.bridge.filt3r.core.socks.Dialer;
import com.bridge.filt3r.core.trojan.TrojanRejectedException.Reason;
import com.bridge.filt3r.core.util.IpLiteral;
import com.bridge.filt3r.core.util.Text;

/**
 * One Trojan server over plain TLS on TCP, parsed from a {@code trojan://} link. Only nodes that
 * can be checked are accepted (ADR 0007): an IP address host, a server name for the certificate
 * check, no request to skip that check, no other transport. Never log or print this object's fields.
 */
public final class TrojanNode extends Node {

    private static final int MAX_LINK = 2048;
    private static final int MAX_NAME = 100;
    private static final Pattern SERVER_NAME = Pattern.compile("[A-Za-z0-9]([A-Za-z0-9.-]{0,251}[A-Za-z0-9])?");

    public final String password;
    /** The name the certificate is checked against, and sent as SNI. */
    public final String serverName;

    private TrojanNode(String password, String host, int port, String serverName, String name) {
        super(host, port, name);
        this.password = password;
        this.serverName = serverName;
    }

    /**
     * Reads {@code trojan://password@host:port?sni=name#display-name}. A refusal is reported in this
     * order: other transport, insecure certificate, host name, no server name.
     *
     * @throws TrojanRejectedException  if the link is well formed but not usable under ADR 0007
     * @throws IllegalArgumentException if the link is malformed or too long
     */
    public static TrojanNode parse(String uri) {
        String s = uri.trim();
        if (s.length() > MAX_LINK) {
            throw new IllegalArgumentException("link too long");
        }
        if (!s.regionMatches(true, 0, "trojan://", 0, 9)) {
            throw new IllegalArgumentException("not a trojan:// URL");
        }
        s = s.substring(9);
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
            throw new IllegalArgumentException("missing password@");
        }
        String password = decodeUrl(s.substring(0, at));
        String hostPort = s.substring(at + 1);
        NodeText.HostPort endpoint = NodeText.parseHostPort(hostPort);
        String host = endpoint.host();
        int port = endpoint.port();

        return of(password, host, port, query, name);
    }

    /**
     * The same checks as {@link #parse}, for fields that did not come from a link (a Clash proxy).
     *
     * @param query link option names in lower case: sni, peer, type, network, security, headertype, flow,
     *              plugin, allowinsecure, insecure, skip-cert-verify
     * @throws TrojanRejectedException  if the node is not usable under ADR 0007
     * @throws IllegalArgumentException if the password, host or port is missing or invalid
     */
    public static TrojanNode of(String password, String host, int port, Map<String, String> query, String name) {
        if (password == null || password.isEmpty() || host == null || host.isEmpty() || port < 1 || port > 65535) {
            throw new IllegalArgumentException("missing password or host, or bad port");
        }
        if (usesOtherTransport(query)) {
            throw new TrojanRejectedException(Reason.OTHER_TRANSPORT);
        }
        if (skipsCertificateCheck(query)) {
            throw new TrojanRejectedException(Reason.INSECURE_CERTIFICATE);
        }
        if (IpLiteral.parse(host) == null) {
            throw new TrojanRejectedException(Reason.HOST_NAME);
        }
        String serverName = query.getOrDefault("sni", "");
        if (serverName.isEmpty()) {
            serverName = query.getOrDefault("peer", "");
        }
        if (!SERVER_NAME.matcher(serverName).matches() || IpLiteral.parse(serverName) != null) {
            throw new TrojanRejectedException(Reason.NO_SERVER_NAME);
        }
        return new TrojanNode(password, host, port, serverName, cleanName(name == null ? "" : name));
    }

    @Override
    public Protocol protocol() {
        return Protocol.TROJAN;
    }

    @Override
    public String toUri() {
        return "trojan://" + encodeUrl(password) + "@" + NodeText.linkHost(host) + ":" + port + "?sni="
                + encodeUrl(serverName) + "#" + encodeUrl(name);
    }

    @Override
    public Dialer dialer(Dialer transport) throws IOException {
        return new TrojanDialer(this, transport, (SSLSocketFactory) SSLSocketFactory.getDefault());
    }

    @Override
    public Node withHost(String newHost) {
        return new TrojanNode(password, newHost, port, serverName, name);
    }

    @Override
    public Node withName(String newName) {
        return new TrojanNode(password, host, port, serverName, cleanName(newName));
    }

    private static void readQuery(String text, Map<String, String> into) {
        for (String pair : text.split("&")) {
            int eq = pair.indexOf('=');
            String key = (eq < 0 ? pair : pair.substring(0, eq)).toLowerCase(Locale.ROOT);
            String value = eq < 0 ? "" : decodeUrl(pair.substring(eq + 1));
            if (!key.isEmpty()) {
                into.put(key, value);
            }
        }
    }

    private static boolean usesOtherTransport(Map<String, String> q) {
        return isSetAndNot(q.get("type"), "tcp") || isSetAndNot(q.get("network"), "tcp")
                || isSetAndNot(q.get("security"), "tls") || isSetAndNot(q.get("headertype"), "none")
                || !q.getOrDefault("flow", "").isEmpty() || !q.getOrDefault("plugin", "").isEmpty();
    }

    private static boolean isSetAndNot(String value, String allowed) {
        return value != null && !value.isEmpty() && !value.equalsIgnoreCase(allowed);
    }

    private static boolean skipsCertificateCheck(Map<String, String> q) {
        return isTrue(q.get("allowinsecure")) || isTrue(q.get("insecure")) || isTrue(q.get("skip-cert-verify"));
    }

    private static boolean isTrue(String value) {
        return "1".equals(value) || "true".equalsIgnoreCase(value);
    }

    /** Display text comes from outside: drop control and bidi/format characters and cap the length. */
    private static String cleanName(String text) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < text.length();) {
            int c = text.codePointAt(i);
            i += Character.charCount(c);
            if (Character.isISOControl(c) || Character.getType(c) == Character.FORMAT) {
                continue;
            }
            if (out.length() + Character.charCount(c) > MAX_NAME) {
                break; // never cut a character in half
            }
            out.appendCodePoint(c);
        }
        return out.toString();
    }
}
