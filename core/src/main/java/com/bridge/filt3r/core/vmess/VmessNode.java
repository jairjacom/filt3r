package com.bridge.filt3r.core.vmess;

import static com.bridge.filt3r.core.nodes.NodeText.cleanName;
import static com.bridge.filt3r.core.nodes.NodeText.isSetAndNot;
import static com.bridge.filt3r.core.nodes.NodeText.isTrue;

import java.io.IOException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import javax.net.ssl.SSLSocketFactory;

import com.bridge.filt3r.core.nodes.Node;
import com.bridge.filt3r.core.socks.Dialer;
import com.bridge.filt3r.core.subscription.MiniJson;
import com.bridge.filt3r.core.util.IpLiteral;
import com.bridge.filt3r.core.vmess.VmessRejectedException.Reason;

/**
 * One VMess AEAD server over TLS on TCP, parsed from a {@code vmess://} link (base64 of a JSON object). Only nodes
 * that can be checked are accepted (.scratch/vmess/spec.md): TLS, an IP address host, a server name for the
 * certificate check, no request to skip that check, alterId 0, a cipher we speak. Never log or print this
 * object's fields.
 */
public final class VmessNode extends Node {

    private static final int MAX_LINK = 4096;
    private static final Pattern SERVER_NAME = Pattern.compile("[A-Za-z0-9]([A-Za-z0-9.-]{0,251}[A-Za-z0-9])?");
    private static final Pattern UUID = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    /** The user id in lower case, canonical 8-4-4-4-12 form. */
    public final String uuid;
    /** The name the certificate is checked against, and sent as SNI. */
    public final String serverName;
    /** The data cipher; "auto" in a link is AES-128-GCM. */
    public final VmessCipher cipher;

    /** True when the link named a TLS fingerprint (fp=): read and dropped. Not in {@link #toUri}: a node read back from a cache or backup has this false. */
    public final boolean ignoredFingerprint;
    /** True when the link named ALPN protocols other than http/1.1: read and dropped. Not in {@link #toUri}, like the fingerprint flag. */
    public final boolean ignoredAlpn;

    private VmessNode(String uuid, String host, int port, String serverName, VmessCipher cipher, String name,
            boolean ignoredFingerprint, boolean ignoredAlpn) {
        super(host, port, name);
        this.uuid = uuid;
        this.serverName = serverName;
        this.cipher = cipher;
        this.ignoredFingerprint = ignoredFingerprint;
        this.ignoredAlpn = ignoredAlpn;
    }

    /**
     * Reads {@code vmess://BASE64} where the text is a JSON object with ps, add, port, id, aid, scy, net, type, host,
     * path, tls, sni, alpn and fp. A refusal is reported in this order: other transport, no TLS, alterId, cipher,
     * insecure certificate, host name, no server name.
     *
     * @throws VmessRejectedException   if the link is well formed but not usable
     * @throws IllegalArgumentException if the link is malformed or too long
     */
    public static VmessNode parse(String uri) {
        String s = uri.trim();
        if (s.length() > MAX_LINK) {
            throw new IllegalArgumentException("link too long");
        }
        if (!s.regionMatches(true, 0, "vmess://", 0, 8)) {
            throw new IllegalArgumentException("not a vmess:// URL");
        }
        s = s.substring(8);
        int hash = s.indexOf('#');
        if (hash >= 0) {
            s = s.substring(0, hash);
        }
        Object json = MiniJson.parse(decodeBase64(s));
        if (!(json instanceof Map)) {
            throw new IllegalArgumentException("vmess link is not a JSON object");
        }
        Map<String, String> fields = new HashMap<>();
        for (Map.Entry<?, ?> e : ((Map<?, ?>) json).entrySet()) {
            fields.put(String.valueOf(e.getKey()).toLowerCase(Locale.ROOT), text(e.getValue()));
        }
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
            throw new IllegalArgumentException("bad port");
        }
        return of(fields.get("id"), fields.get("add"), port, options, fields.getOrDefault("ps", ""));
    }

    /**
     * The same checks as {@link #parse}, for fields that did not come from a link (a Clash proxy).
     *
     * @param options link option names in lower case: net (tcp, raw or another network), headertype, tls ("tls" or
     *                "true"), scy (cipher), aid (alterId), sni, host, path, alpn, fp (the last two are only counted
     *                as ignored), insecure, allowinsecure, skip-cert-verify
     * @throws VmessRejectedException   if the node is not usable
     * @throws IllegalArgumentException if the uuid, host or port is missing or invalid
     */
    public static VmessNode of(String uuid, String host, int port, Map<String, String> options, String name) {
        if (uuid == null || !UUID.matcher(uuid).matches() || host == null || host.isEmpty() || port < 1
                || port > 65535) {
            throw new IllegalArgumentException("bad uuid or host, or bad port");
        }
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
        if (isTrue(options.get("allowinsecure")) || isTrue(options.get("insecure"))
                || isTrue(options.get("skip-cert-verify"))) {
            throw new VmessRejectedException(Reason.INSECURE_CERTIFICATE);
        }
        if (IpLiteral.parse(host) == null) {
            throw new VmessRejectedException(Reason.HOST_NAME);
        }
        String serverName = options.getOrDefault("sni", "");
        if (serverName.isEmpty()) {
            serverName = options.getOrDefault("host", "");
        }
        if (!SERVER_NAME.matcher(serverName).matches() || IpLiteral.parse(serverName) != null) {
            throw new VmessRejectedException(Reason.NO_SERVER_NAME);
        }
        boolean ignoredFingerprint = !options.getOrDefault("fp", "").isEmpty();
        String alpn = options.getOrDefault("alpn", "").replaceAll("[\\[\\]\"' ]", "").toLowerCase(Locale.ROOT);
        boolean ignoredAlpn = !(alpn.isEmpty() || alpn.equals("null") || alpn.equals("http/1.1"));
        return new VmessNode(uuid.toLowerCase(Locale.ROOT), host, port, serverName, cipher,
                cleanName(name == null ? "" : name), ignoredFingerprint, ignoredAlpn);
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
        json.put("net", "tcp");
        json.put("type", "none");
        json.put("tls", "tls");
        json.put("sni", serverName);
        return "vmess://" + Base64.getEncoder().encodeToString(MiniJson.write(json).getBytes(StandardCharsets.UTF_8));
    }

    @Override
    public Dialer dialer(Dialer transport) throws IOException {
        return new VmessDialer(this, transport, (SSLSocketFactory) SSLSocketFactory.getDefault());
    }

    @Override
    public Node withHost(String newHost) {
        return new VmessNode(uuid, newHost, port, serverName, cipher, name, ignoredFingerprint, ignoredAlpn);
    }

    @Override
    public Node withName(String newName) {
        return new VmessNode(uuid, host, port, serverName, cipher, cleanName(newName), ignoredFingerprint,
                ignoredAlpn);
    }

    /** The 16 raw bytes of the uuid. */
    byte[] uuidBytes() {
        String hex = uuid.replace("-", "");
        byte[] out = new byte[16];
        for (int i = 0; i < 16; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        }
        return out;
    }

    /** Anything but TCP under TLS: another network (WebSocket is not built yet), or an HTTP camouflage header. */
    private static boolean usesOtherTransport(Map<String, String> options) {
        String net = options.getOrDefault("net", "").toLowerCase(Locale.ROOT);
        return !(net.isEmpty() || net.equals("tcp") || net.equals("raw"))
                || isSetAndNot(options.get("headertype"), "none");
    }

    private static String decodeBase64(String text) {
        String cleaned = text.replaceAll("\\s", "").replace('-', '+').replace('_', '/');
        try {
            byte[] bytes = Base64.getDecoder().decode(cleaned);
            return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException("vmess link is not UTF-8");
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
