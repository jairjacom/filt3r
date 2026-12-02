package com.bridge.filt3r.core.subscription;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import com.bridge.filt3r.core.nodes.Node;
import com.bridge.filt3r.core.nodes.NodeUri;
import com.bridge.filt3r.core.shadowsocks.ShadowsocksNode;
import com.bridge.filt3r.core.util.Text;

/**
 * Reads a subscription body into nodes. Accepted: (a) a JSON array of
 * {server, server_port, password, method, plugin, remarks} (Shadowmere), (b) base64 text of
 * newline-separated node links (ss://, trojan://, vless://, vmess://), (c) plain node link lines, (d) a Clash YAML file
 * (its type: ss, type: trojan, type: vless and type: vmess proxies), (e) a SIP008 online configuration: a JSON object whose
 * "servers" holds the same entries as (a). Entries we cannot use (plugins, other protocols, other
 * ciphers, refused Trojan, VLESS or VMess nodes, malformed) are skipped and counted, never fatal.
 */
public final class SubscriptionParser {

    /** The most entries (lines, JSON servers, Clash proxies) read from one body; a hostile list cannot make the parser run for ever. */
    public static final int MAX_ENTRIES = 10_000;

    /** The usable nodes (no duplicates) and the entries that were left out. */
    public static final class Result {
        public final List<Node> nodes;
        public final ImportSkips skips;

        Result(List<Node> nodes, ImportSkips skips) {
            this.nodes = nodes;
            this.skips = skips;
        }
    }

    private SubscriptionParser() {
    }

    /** @throws IllegalArgumentException if the body is none of the accepted formats */
    public static Result parse(String body) {
        String text = body.trim();
        if (text.startsWith("[") || text.startsWith("{")) {
            return fromJson(text);
        }
        if (ClashParser.looksLikeClash(text)) {
            return ClashParser.parse(text);
        }
        if (!text.contains("://")) {
            text = decodeBase64Text(text);
        }
        return fromLines(text);
    }

    private static Result fromJson(String text) {
        Object root = MiniJson.parse(text);
        if (root instanceof Map) {
            root = ((Map<?, ?>) root).get("servers"); // SIP008: {"version": 1, "servers": [...]}
        }
        if (!(root instanceof List)) {
            throw new IllegalArgumentException("expected a JSON array or a SIP008 object with servers");
        }
        Set<String> seen = new LinkedHashSet<>();
        List<Node> nodes = new ArrayList<>();
        ImportSkips skips = new ImportSkips();
        int read = 0;
        for (Object o : (List<?>) root) {
            if (++read > MAX_ENTRIES) {
                break;
            }
            ShadowsocksNode n = o instanceof Map ? fromEntry((Map<?, ?>) o) : null;
            if (n == null) {
                skips.countOther();
            } else if (seen.add(n.host + ":" + n.port)) {
                nodes.add(n);
            }
        }
        return new Result(nodes, skips);
    }

    private static ShadowsocksNode fromEntry(Map<?, ?> m) {
        Object plugin = m.get("plugin");
        if (plugin instanceof String && !((String) plugin).isEmpty()) {
            return null; // no plugin support
        }
        Object server = m.get("server");
        Object port = m.get("server_port");
        Object password = m.get("password");
        Object method = m.get("method");
        Object remarks = m.get("remarks");
        if (!(server instanceof String) || !(port instanceof Double) || !(password instanceof String)
                || !(method instanceof String)) {
            return null;
        }
        try {
            return ShadowsocksNode.of((String) method, (String) password, ((String) server).trim(),
                    (int) (double) (Double) port, remarks instanceof String ? (String) remarks : "");
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    private static Result fromLines(String text) {
        Set<String> seen = new LinkedHashSet<>();
        List<Node> nodes = new ArrayList<>();
        ImportSkips skips = new ImportSkips();
        int read = 0;
        for (String line : text.split("\\r?\\n")) {
            String l = line.trim();
            if (l.isEmpty()) {
                continue;
            }
            if (++read > MAX_ENTRIES) {
                break;
            }
            try {
                Node n = NodeUri.parse(l);
                if (seen.add(n.host + ":" + n.port)) {
                    skips.recordAccepted(n);
                    nodes.add(n);
                }
            } catch (IllegalArgumentException e) {
                skips.record(e);
            }
        }
        if (nodes.isEmpty() && skips.total() == 0) {
            throw new IllegalArgumentException("no node links found");
        }
        return new Result(nodes, skips);
    }

    private static String decodeBase64Text(String text) {
        try {
            String t = Text.trimTrailing(text.replaceAll("\\s+", "").replace('-', '+').replace('_', '/'), '=');
            return new String(Base64.getDecoder().decode(t), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("not JSON, base64 or ss:// lines");
        }
    }
}
