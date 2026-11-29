package com.bridge.filt3r.core.nodes;

import java.util.Locale;

import com.bridge.filt3r.core.shadowsocks.ShadowsocksNode;

/** Reads one node link and picks the node kind by its scheme. */
public final class NodeUri {

    private NodeUri() {
    }

    /**
     * @throws UnsupportedSchemeException if the scheme names a protocol we do not support
     * @throws IllegalArgumentException   if the link is malformed
     */
    public static Node parse(String uri) {
        String s = uri.trim();
        int i = s.indexOf("://");
        String scheme = i < 0 ? "" : s.substring(0, i).toLowerCase(Locale.ROOT);
        if (scheme.equals("ss")) {
            return ShadowsocksNode.parse(s);
        }
        throw new UnsupportedSchemeException(scheme);
    }
}
