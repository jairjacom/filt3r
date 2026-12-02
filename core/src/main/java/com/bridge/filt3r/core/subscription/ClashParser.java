package com.bridge.filt3r.core.subscription;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import com.bridge.filt3r.core.nodes.Node;
import com.bridge.filt3r.core.shadowsocks.ShadowsocksNode;
import com.bridge.filt3r.core.trojan.TrojanNode;
import com.bridge.filt3r.core.vless.VlessNode;
import com.bridge.filt3r.core.vmess.VmessNode;

/**
 * Reads the {@code proxies:} list of a Clash YAML file and keeps the {@code type: ss}, {@code type: trojan},
 * {@code type: vless} and {@code type: vmess} entries. Not a YAML parser: it handles the two shapes Clash
 * files use for a proxy, a block ("- name: x" followed by indented keys) and a flow map
 * ("- {name: x, server: y}"). Everything else (other proxy types, entries with a plugin, the
 * rest of the file) is skipped; skipped proxies are counted.
 */
final class ClashParser {

    /** Key under which the lines of a block proxy's nested maps (ws-opts, headers) are kept, joined by commas. */
    private static final String NESTED = "#nested";
    private static final int MAX_NESTED = 4096;

    private ClashParser() {
    }

    static boolean looksLikeClash(String text) {
        return text.startsWith("proxies:") || text.contains("\nproxies:");
    }

    static SubscriptionParser.Result parse(String text) {
        List<Map<String, String>> items = new ArrayList<>();
        Map<String, String> current = null;
        int keyIndent = -1;
        boolean inProxies = false;
        for (String raw : text.split("\\r?\\n")) {
            String line = stripComment(raw);
            if (line.trim().isEmpty()) {
                continue;
            }
            if (!inProxies) {
                inProxies = line.trim().equals("proxies:") && !Character.isWhitespace(line.charAt(0));
                continue;
            }
            int indent = indentOf(line);
            String body = line.trim();
            if (indent == 0 && !body.startsWith("-")) {
                break; // next top-level key: the proxies list is over
            }
            if (body.startsWith("-")) {
                if (items.size() >= SubscriptionParser.MAX_ENTRIES) {
                    break;
                }
                String rest = body.substring(1).trim();
                current = new HashMap<>();
                items.add(current);
                if (rest.startsWith("{")) {
                    parseFlow(rest, current);
                    current = null; // a flow map is complete on its line
                } else {
                    keyIndent = line.indexOf(rest, line.indexOf('-') + 1);
                    putPair(rest, current);
                }
            } else if (current != null && indent == keyIndent) {
                putPair(body, current);
            } else if (current != null && indent > keyIndent) {
                String nested = current.getOrDefault(NESTED, "");
                if (nested.length() < MAX_NESTED) { // ws-opts needs a few short lines; a hostile file cannot grow this
                    current.put(NESTED, nested.isEmpty() ? body : nested + "," + body); // read by option-specific code
                }
            }
        }

        Set<String> seen = new LinkedHashSet<>();
        List<Node> nodes = new ArrayList<>();
        ImportSkips skips = new ImportSkips();
        for (Map<String, String> m : items) {
            Node n = toNode(m, skips);
            if (n != null && seen.add(n.host + ":" + n.port)) {
                skips.recordAccepted(n);
                nodes.add(n);
            }
        }
        return new SubscriptionParser.Result(nodes, skips);
    }

    /** The node of one proxy, or null after counting why it is left out. */
    private static Node toNode(Map<String, String> m, ImportSkips skips) {
        String type = m.get("type");
        try {
            if ("ss".equals(type)) {
                if (m.containsKey("plugin")) {
                    skips.countOther();
                    return null;
                }
                return ShadowsocksNode.of(m.get("cipher"), m.get("password"), m.get("server"),
                        Integer.parseInt(m.get("port")), m.get("name"));
            }
            if ("trojan".equals(type)) {
                return TrojanNode.of(m.get("password"), m.get("server"), Integer.parseInt(m.get("port")),
                        trojanOptions(m), m.get("name"));
            }
            if ("vless".equals(type)) {
                return VlessNode.of(m.get("uuid"), m.get("server"), Integer.parseInt(m.get("port")),
                        vlessOptions(m), m.get("name"));
            }
            if ("vmess".equals(type)) {
                return VmessNode.of(m.get("uuid"), m.get("server"), Integer.parseInt(m.get("port")),
                        vmessOptions(m), m.get("name"));
            }
        } catch (IllegalArgumentException e) {
            skips.record(e);
            return null;
        } catch (NullPointerException e) { // a missing field
            skips.countOther();
            return null;
        }
        String scheme = type == null ? "" : type.toLowerCase(Locale.ROOT);
        if (scheme.matches("[a-z][a-z0-9]{0,15}")) {
            skips.countUnsupported(scheme);
        } else {
            skips.countOther();
        }
        return null;
    }

    /** Clash keys whose presence means the proxy is wrapped in something other than plain TLS over TCP. */
    private static final String[] OTHER_TRANSPORT_KEYS = {"reality-opts", "ss-opts", "shadow-tls-opts", "restls-opts", "jls-opts"};

    /** A Clash trojan proxy's fields under the option names of a trojan:// link, which TrojanNode checks. */
    private static Map<String, String> trojanOptions(Map<String, String> m) {
        Map<String, String> q = new HashMap<>();
        for (String key : new String[] {"sni", "peer", "network", "skip-cert-verify", "flow", "plugin"}) {
            if (m.containsKey(key)) {
                q.put(key, m.get(key));
            }
        }
        if (!q.containsKey("sni") && m.containsKey("servername")) {
            q.put("sni", m.get("servername"));
        }
        for (String key : OTHER_TRANSPORT_KEYS) {
            if (m.containsKey(key)) {
                q.put("plugin", key); // Reality, Shadowsocks or TLS-in-TLS wrapping: not plain TLS over TCP
            }
        }
        return q;
    }

    /** A Clash vmess proxy's fields under the option names VmessNode checks. */
    private static Map<String, String> vmessOptions(Map<String, String> m) {
        Map<String, String> q = new HashMap<>();
        for (String key : new String[] {"tls", "skip-cert-verify", "alpn", "sni"}) {
            if (m.containsKey(key)) {
                q.put(key, m.get(key));
            }
        }
        if (m.containsKey("network")) {
            q.put("net", m.get("network"));
        }
        if (m.containsKey("cipher")) {
            q.put("scy", m.get("cipher"));
        }
        String alterId = m.containsKey("alterId") ? m.get("alterId") : m.get("alterid");
        if (alterId != null) {
            q.put("aid", alterId);
        }
        if (!q.containsKey("sni") && m.containsKey("servername")) {
            q.put("sni", m.get("servername"));
        }
        if (m.containsKey("client-fingerprint")) {
            q.put("fp", m.get("client-fingerprint"));
        }
        for (String key : OTHER_TRANSPORT_KEYS) {
            if (m.containsKey(key)) {
                q.put("net", key); // not plain TLS over TCP
            }
        }
        putWebSocketOptions(q, m, "net");
        return q;
    }

    /** A Clash vless proxy's fields under the option names of a vless:// link, which VlessNode checks. */
    private static Map<String, String> vlessOptions(Map<String, String> m) {
        Map<String, String> q = new HashMap<>();
        for (String key : new String[] {"network", "skip-cert-verify", "flow", "encryption", "plugin", "sni", "alpn"}) {
            if (m.containsKey(key)) {
                q.put(key, m.get(key));
            }
        }
        if (!q.containsKey("sni") && m.containsKey("servername")) {
            q.put("sni", m.get("servername"));
        }
        if (m.containsKey("client-fingerprint")) {
            q.put("fp", m.get("client-fingerprint"));
        }
        if (m.containsKey("reality-opts")) {
            q.put("security", "reality");
        } else if ("true".equalsIgnoreCase(m.get("tls"))) {
            q.put("security", "tls");
        }
        for (String key : OTHER_TRANSPORT_KEYS) {
            if (m.containsKey(key) && !key.equals("reality-opts")) {
                q.put("plugin", key);
            }
        }
        putWebSocketOptions(q, m, "network");
        return q;
    }

    /**
     * Path, Host and early data of a ws-opts map (a flow map, or the joined lines of a block); only when the network
     * is ws. A ws-opts with v2ray-http-upgrade: true is HTTPUpgrade, not WebSocket: it goes under {@code networkKey}
     * as another network, so the node is refused.
     */
    private static void putWebSocketOptions(Map<String, String> q, Map<String, String> m, String networkKey) {
        if ("ws".equalsIgnoreCase(m.get("network"))) {
            String opts = m.getOrDefault("ws-opts", "") + "," + m.getOrDefault(NESTED, "");
            putIfFound(q, "path", opts, "path");
            putIfFound(q, "host", opts, "host");
            putIfFound(q, "max-early-data", opts, "max-early-data");
            Map<String, String> upgrade = new HashMap<>();
            putIfFound(upgrade, "v", opts, "v2ray-http-upgrade");
            if ("true".equalsIgnoreCase(upgrade.get("v"))) {
                q.put(networkKey, "httpupgrade");
            }
        }
    }

    /** The value of {@code key: value} inside a ws-opts text (a flow map, or the joined lines of a block). */
    private static void putIfFound(Map<String, String> into, String name, String text, String key) {
        Matcher found = Pattern.compile("(?i)(?<![\\w-])" + Pattern.quote(key) + ":\\s*(\"[^\"]*\"|'[^']*'|[^,}]*)")
                .matcher(text);
        if (found.find()) {
            into.put(name, unquote(found.group(1).trim()));
        }
    }

    /** "{a: 1, b: 'x, y'}" into the map; commas inside quotes do not split. */
    private static void parseFlow(String flow, Map<String, String> out) {
        String inner = flow.trim();
        int end = inner.lastIndexOf('}');
        inner = inner.substring(1, end < 0 ? inner.length() : end);
        StringBuilder part = new StringBuilder();
        char quote = 0;
        int depth = 0; // commas inside a nested {...} or [...] belong to that value
        for (char c : inner.toCharArray()) {
            if (quote != 0) {
                quote = c == quote ? 0 : quote;
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == '{' || c == '[') {
                depth++;
            } else if (c == '}' || c == ']') {
                depth--;
            } else if (c == ',' && depth == 0) {
                putPair(part.toString().trim(), out);
                part.setLength(0);
                continue;
            }
            part.append(c);
        }
        putPair(part.toString().trim(), out);
    }

    private static void putPair(String pair, Map<String, String> out) {
        int colon = pair.indexOf(':');
        if (colon <= 0) {
            return;
        }
        String key = pair.substring(0, colon).trim();
        String value = unquote(pair.substring(colon + 1).trim());
        // A nested option block ("reality-opts:") has an empty value on its own line; the key alone matters.
        if (!key.isEmpty() && (!value.isEmpty() || key.endsWith("-opts"))) {
            out.putIfAbsent(key, value.isEmpty() ? "{}" : value);
        }
    }

    private static String unquote(String v) {
        if (v.length() >= 2 && (v.charAt(0) == '\'' || v.charAt(0) == '"') && v.charAt(v.length() - 1) == v.charAt(0)) {
            return v.substring(1, v.length() - 1);
        }
        return v;
    }

    /** Drops a " #comment" tail that is outside quotes. */
    private static String stripComment(String line) {
        char quote = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (quote != 0) {
                quote = c == quote ? 0 : quote;
            } else if (c == '\'' || c == '"') {
                quote = c;
            } else if (c == '#' && (i == 0 || Character.isWhitespace(line.charAt(i - 1)))) {
                return line.substring(0, i);
            }
        }
        return line;
    }

    private static int indentOf(String line) {
        int i = 0;
        while (i < line.length() && line.charAt(i) == ' ') {
            i++;
        }
        return i;
    }
}
