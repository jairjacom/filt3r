package com.bridge.filt3r.core.vmess;

import static com.bridge.filt3r.core.nodes.NodeText.cleanName;
import static com.bridge.filt3r.core.nodes.NodeText.isSetAndNot;
import static com.bridge.filt3r.core.nodes.NodeText.skipsCertificateCheck;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

import javax.net.ssl.SSLSocketFactory;

import com.bridge.filt3r.core.nodes.MalformedLinkException;
import com.bridge.filt3r.core.nodes.Node;
import com.bridge.filt3r.core.nodes.NodeText;
import com.bridge.filt3r.core.nodes.NodeUri;
import com.bridge.filt3r.core.nodes.WebSocketOptions;
import com.bridge.filt3r.core.socks.Dialer;
import com.bridge.filt3r.core.subscription.MiniJson;
import com.bridge.filt3r.core.util.IpLiteral;
import com.bridge.filt3r.core.vmess.VmessRejectedException.Reason;

/**
 * One VMess AEAD server over TLS on TCP or WebSocket, parsed from a {@code vmess://} link (base64 of a JSON object). Only nodes
 * that can be checked are accepted (.scratch/vmess/spec.md): TLS, an IP address host, a server name for the
 * certificate check, no request to skip that check, alterId 0, a cipher we speak. Never log or print this
 * object's fields.
 */
public final class VmessNode extends Node {

    /** The user id in lower case, canonical 8-4-4-4-12 form. */
    public final String uuid;
    /** The name the certificate is checked against, and sent as SNI. */
    public final String serverName;
    /** The data cipher; "auto" in a link is AES-128-GCM. */
    public final VmessCipher cipher;
    /** True for WebSocket, false for plain TCP under TLS. */
    public final boolean webSocket;
    /** The WebSocket Host header, or empty to send the server name. Always empty on TCP. */
    public final String wsHost;
    /** The WebSocket request path, starting with '/'. Empty on TCP. */
    public final String wsPath;

    /** True when the link named a TLS fingerprint (fp=): read and dropped. Not in {@link #toUri}: a node read back from a cache or backup has this false. */
    public final boolean ignoredFingerprint;
    /** True when the link named ALPN protocols other than http/1.1: read and dropped. Not in {@link #toUri}, like the fingerprint flag. */
    public final boolean ignoredAlpn;

    private VmessNode(String uuid, String host, int port, String serverName, VmessCipher cipher, boolean webSocket,
            String wsHost, String wsPath, String name, boolean ignoredFingerprint, boolean ignoredAlpn) {
        super(host, port, name);
        this.uuid = uuid;
        this.serverName = serverName;
        this.cipher = cipher;
        this.webSocket = webSocket;
        this.wsHost = wsHost;
        this.wsPath = wsPath;
        this.ignoredFingerprint = ignoredFingerprint;
        this.ignoredAlpn = ignoredAlpn;
    }

    /**
     * Reads {@code vmess://BASE64} where the text is a JSON object with ps, add, port, id, aid, scy, net, type, host,
     * path, tls, sni, alpn and fp. A refusal is reported in this order: other transport, no TLS, alterId, cipher,
     * early data, insecure certificate, host name, no server name.
     *
     * @throws VmessRejectedException   if the link is well formed but not usable
     * @throws MalformedLinkException   if the link is malformed or too long
     */
    public static VmessNode parse(String uri) {
        String s = uri.trim();
        if (s.length() > NodeUri.MAX_LINK) {
            throw new MalformedLinkException(MalformedLinkException.Reason.TOO_LONG);
        }
        if (!s.regionMatches(true, 0, "vmess://", 0, 8)) {
            throw new MalformedLinkException(MalformedLinkException.Reason.NOT_A_LINK);
        }
        s = s.substring(8);
        int hash = s.indexOf('#');
        if (hash >= 0) {
            s = s.substring(0, hash);
        }
        Map<String, String> fields = fieldsOf(decodeBase64(s));
        Map<String, String> options = new HashMap<>();
        options.put("net", fields.getOrDefault("net", ""));
        options.put("headertype", fields.getOrDefault("type", ""));
        options.put("tls", fields.getOrDefault("tls", ""));
        for (String key : new String[] {"scy", "aid", "sni", "host", "path", "alpn", "fp", "insecure", "allowinsecure"}) {
            if (fields.containsKey(key)) {
                options.put(key, fields.get(key));
            }
        }
        int port;
        try {
            port = Integer.parseInt(fields.getOrDefault("port", "").trim());
        } catch (NumberFormatException e) {
            throw new MalformedLinkException(MalformedLinkException.Reason.BAD_ADDRESS);
        }
        return of(fields.get("id"), fields.get("add"), port, options, fields.getOrDefault("ps", ""));
    }

    /** The link's JSON object as text fields with lower-case names. */
    private static Map<String, String> fieldsOf(String json) {
        Object parsed;
        try {
            parsed = MiniJson.parse(json);
        } catch (IllegalArgumentException e) {
            throw new MalformedLinkException(MalformedLinkException.Reason.BAD_ENCODING);
        }
        if (!(parsed instanceof Map)) {
            throw new MalformedLinkException(MalformedLinkException.Reason.BAD_ENCODING);
        }
        Map<String, String> fields = new HashMap<>();
        for (Map.Entry<?, ?> e : ((Map<?, ?>) parsed).entrySet()) {
            fields.put(String.valueOf(e.getKey()).toLowerCase(Locale.ROOT), text(e.getValue()));
        }
        return fields;
    }

    /**
     * The same checks as {@link #parse}, for fields that did not come from a link (a Clash proxy).
     *
     * @param options link option names in lower case: net (tcp, raw, ws or another network), headertype, tls ("tls" or
     *                "true"), scy (cipher), aid (alterId), sni, host, path, ed and max-early-data (only checked), alpn, fp (the last two are only counted
     *                as ignored), insecure, allowinsecure, skip-cert-verify
     * @throws VmessRejectedException   if the node is not usable
     * @throws MalformedLinkException   if the uuid, host or port is missing or invalid
     */
    public static VmessNode of(String uuid, String host, int port, Map<String, String> options, String name) {
        if (!NodeText.isUuid(uuid)) {
            throw new MalformedLinkException(MalformedLinkException.Reason.BAD_CREDENTIAL);
        }
        if (host == null || host.isEmpty() || port < 1 || port > 65535) {
            throw new MalformedLinkException(MalformedLinkException.Reason.BAD_ADDRESS);
        }
        VmessCipher cipher = refuseUnusable(host, options);
        String serverName = serverNameOf(options);
        boolean webSocket = options.getOrDefault("net", "").equalsIgnoreCase("ws");
        String wsHost = webSocket ? WebSocketOptions.host(options.get("host")) : "";
        String wsPath = webSocket ? WebSocketOptions.path(options.get("path")) : "";
        boolean ignoredFingerprint = !options.getOrDefault("fp", "").isEmpty();
        boolean ignoredAlpn = NodeText.namesUnusedAlpn(options.getOrDefault("alpn", ""));
        VmessNode node = new VmessNode(uuid.toLowerCase(Locale.ROOT), host, port, serverName, cipher, webSocket, wsHost,
                wsPath, cleanName(name == null ? "" : name), ignoredFingerprint, ignoredAlpn);
        // The saved link must read back: backups and the node list refuse anything over the cap.
        if (node.toUri().length() > NodeUri.MAX_LINK) {
            throw new MalformedLinkException(MalformedLinkException.Reason.TOO_LONG);
        }
        return node;
    }

    /** Throws the first refusal that applies, in the documented order, up to the host name; returns the cipher. */
    private static VmessCipher refuseUnusable(String host, Map<String, String> options) {
        if (usesOtherTransport(options)) {
            throw new VmessRejectedException(Reason.OTHER_TRANSPORT);
        }
        String tls = options.getOrDefault("tls", "").toLowerCase(Locale.ROOT);
        if (!(tls.equals("tls") || tls.equals("true"))) {
            throw new VmessRejectedException(Reason.NO_TLS);
        }
        String alterId = options.getOrDefault("aid", "").trim();
        if (!(alterId.isEmpty() || alterId.equals("0"))) {
            throw new VmessRejectedException(Reason.ALTER_ID);
        }
        VmessCipher cipher = VmessCipher.fromLinkName(options.get("scy"));
        if (cipher == null) {
            throw new VmessRejectedException(Reason.CIPHER);
        }
        if (WebSocketOptions.asksForEarlyData(options, options.getOrDefault("path", ""))) {
            throw new VmessRejectedException(Reason.EARLY_DATA);
        }
        if (skipsCertificateCheck(options)) {
            throw new VmessRejectedException(Reason.INSECURE_CERTIFICATE);
        }
        if (IpLiteral.parse(host) == null) {
            throw new VmessRejectedException(Reason.HOST_NAME);
        }
        return cipher;
    }

    /** The name the certificate is checked against: sni, else host. */
    private static String serverNameOf(Map<String, String> options) {
        String serverName = options.getOrDefault("sni", "");
        if (serverName.isEmpty()) {
            serverName = options.getOrDefault("host", "");
        }
        if (!NodeText.isServerName(serverName)) {
            throw new VmessRejectedException(Reason.NO_SERVER_NAME);
        }
        return serverName;
    }

    @Override
    public Protocol protocol() {
        return Protocol.VMESS;
    }

    @Override
    public String toUri() {
        Map<String, Object> json = new LinkedHashMap<>();
        json.put("v", "2");
        json.put("ps", name);
        json.put("add", host);
        json.put("port", Integer.toString(port));
        json.put("id", uuid);
        json.put("aid", "0");
        json.put("scy", cipher.linkName);
        json.put("net", webSocket ? "ws" : "tcp");
        if (webSocket) {
            if (!wsHost.isEmpty()) {
                json.put("host", wsHost);
            }
            json.put("path", wsPath);
        }
        json.put("type", "none");
        json.put("tls", "tls");
        json.put("sni", serverName);
        return "vmess://" + Base64.getEncoder().encodeToString(MiniJson.write(json).getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public Dialer dialer(Dialer transport) throws IOException {
        return new VmessDialer(this, transport.forTls(), (SSLSocketFactory) SSLSocketFactory.getDefault());
    }

    @Override
    public Node withHost(String newHost) {
        return new VmessNode(uuid, newHost, port, serverName, cipher, webSocket, wsHost, wsPath, name,
                ignoredFingerprint, ignoredAlpn);
    }

    @Override
    public Node withName(String newName) {
        return new VmessNode(uuid, host, port, serverName, cipher, webSocket, wsHost, wsPath, cleanName(newName),
                ignoredFingerprint, ignoredAlpn);
    }

    /**
     * Anything but TCP or WebSocket under TLS: another network, an HTTP camouflage header, or a
     * security layer that is neither none nor TLS (Reality, XTLS).
     */
    private static boolean usesOtherTransport(Map<String, String> options) {
        String net = options.getOrDefault("net", "").toLowerCase(Locale.ROOT);
        String tls = options.getOrDefault("tls", "").toLowerCase(Locale.ROOT);
        return !(net.isEmpty() || net.equals("tcp") || net.equals("raw") || net.equals("ws"))
                || isSetAndNot(options.get("headertype"), "none")
                || !(tls.isEmpty() || tls.equals("none") || tls.equals("tls") || tls.equals("true")
                        || tls.equals("false"));
    }

    private static String decodeBase64(String text) {
        String cleaned = text.replaceAll("\\s", "").replace('-', '+').replace('_', '/');
        try {
            byte[] bytes = Base64.getDecoder().decode(cleaned);
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException | IllegalArgumentException e) {
            throw new MalformedLinkException(MalformedLinkException.Reason.BAD_ENCODING);
        }
    }

    /** A JSON value as link text: numbers without a ".0", null as empty. */
    private static String text(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof Double d && d == Math.rint(d) && Math.abs(d) < 1e15) {
            return Long.toString(d.longValue());
        }
        return value.toString();
    }
}
