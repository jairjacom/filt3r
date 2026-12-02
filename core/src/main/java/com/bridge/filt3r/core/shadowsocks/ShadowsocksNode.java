package com.bridge.filt3r.core.shadowsocks;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static com.bridge.filt3r.core.nodes.NodeText.decodeUrl;

import com.bridge.filt3r.core.nodes.MalformedLinkException;
import com.bridge.filt3r.core.nodes.Node;
import com.bridge.filt3r.core.nodes.NodeText;
import com.bridge.filt3r.core.nodes.NodeUri;
import com.bridge.filt3r.core.socks.Dialer;
import com.bridge.filt3r.core.util.Text;

/** One Shadowsocks server, parsed from an {@code ss://} URL. Never log or print this object's fields. */
public final class ShadowsocksNode extends Node {

    public final AeadSuite suite;
    public final String password;

    private ShadowsocksNode(AeadSuite suite, String password, String host, int port, String name) {
        super(host, port, name);
        this.suite = suite;
        this.password = password;
    }

    /**
     * Accepts SIP002 ({@code ss://base64(method:password)@host:port#name} or with a percent-encoded
     * plain userinfo) and the legacy form {@code ss://base64(method:password@host:port)#name}.
     * Plugins are not supported.
     *
     * @throws MalformedLinkException if the URL is malformed or uses an unsupported method
     */
    public static ShadowsocksNode parse(String uri) {
        String s = uri.trim();
        if (s.length() > NodeUri.MAX_LINK) {
            throw new MalformedLinkException(MalformedLinkException.Reason.TOO_LONG);
        }
        if (!s.regionMatches(true, 0, "ss://", 0, 5)) {
            throw new MalformedLinkException(MalformedLinkException.Reason.NOT_A_LINK);
        }
        s = s.substring(5);
        String name = "";
        int hash = s.indexOf('#');
        if (hash >= 0) {
            name = decodeUrl(s.substring(hash + 1));
            s = s.substring(0, hash);
        }
        if (s.contains("?")) {
            throw new MalformedLinkException(MalformedLinkException.Reason.PLUGIN);
        }
        s = Text.trimTrailing(s, '/');

        String userinfo;
        String hostPort;
        int at = s.lastIndexOf('@');
        if (at >= 0) {
            userinfo = s.substring(0, at);
            hostPort = s.substring(at + 1);
            if (!userinfo.contains(":")) {
                userinfo = decodeBase64(userinfo);
            } else {
                userinfo = decodeUrl(userinfo);
            }
        } else {
            String whole = decodeBase64(s);
            int at2 = whole.lastIndexOf('@');
            if (at2 < 0) {
                throw new MalformedLinkException(MalformedLinkException.Reason.BAD_ADDRESS);
            }
            userinfo = whole.substring(0, at2);
            hostPort = whole.substring(at2 + 1);
        }

        int colon = userinfo.indexOf(':');
        if (colon < 0) {
            throw new MalformedLinkException(MalformedLinkException.Reason.MISSING_CREDENTIAL);
        }
        String method = userinfo.substring(0, colon);
        String password = userinfo.substring(colon + 1);

        NodeText.HostPort endpoint = NodeText.parseHostPort(hostPort);
        return of(method, password, endpoint.host(), endpoint.port(), name);
    }

    /** @throws MalformedLinkException on an unsupported method, empty password, empty host or bad port */
    public static ShadowsocksNode of(String method, String password, String host, int port, String name) {
        if (password == null || password.isEmpty()) {
            throw new MalformedLinkException(MalformedLinkException.Reason.MISSING_CREDENTIAL);
        }
        if (host == null || host.isEmpty() || port < 1 || port > 65535) {
            throw new MalformedLinkException(MalformedLinkException.Reason.BAD_ADDRESS);
        }
        return NodeText.requireSavable(new ShadowsocksNode(AeadSuite.fromMethod(method), password, host, port,
                NodeText.cleanName(name == null ? "" : name)));
    }

    @Override
    public Protocol protocol() {
        return Protocol.SHADOWSOCKS;
    }

    /** A SIP002 URL that {@link #parse} reads back. Contains the password: store it only in private storage. */
    @Override
    public String toUri() {
        String userinfo = Base64.getUrlEncoder().withoutPadding().encodeToString(
                (suite.methodName + ":" + password).getBytes(StandardCharsets.UTF_8));
        return "ss://" + userinfo + "@" + NodeText.linkHost(host) + ":" + port + "#" + NodeText.encodeUrl(name);
    }

    @Override
    public Dialer dialer(Dialer transport) throws IOException {
        return new ShadowsocksDialer(this, transport);
    }

    @Override
    public Node withHost(String newHost) {
        return of(suite.methodName, password, newHost, port, name);
    }

    @Override
    public Node withName(String newName) {
        return of(suite.methodName, password, host, port, newName);
    }

    private static String decodeBase64(String text) {
        try {
            String t = Text.trimTrailing(text.replace('-', '+').replace('_', '/'), '=');
            return new String(Base64.getDecoder().decode(t), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new MalformedLinkException(MalformedLinkException.Reason.BAD_ENCODING);
        }
    }
}
