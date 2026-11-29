package com.bridge.filt3r.core.nodes;

import java.util.Locale;
import java.util.regex.Pattern;

import com.bridge.filt3r.core.shadowsocks.ShadowsocksNode;

/** Reads one node link and picks the node kind by its scheme. */
public final class NodeUri {

    private static final Pattern SCHEME = Pattern.compile("[a-z][a-z0-9+.-]{0,15}");

    private NodeUri() {
    }

    /**
     * @throws UnsupportedSchemeException if the link has a well-formed scheme naming a protocol we do not support
     * @throws IllegalArgumentException   if the text has no well-formed scheme, or the link is malformed
     */
    public static Node parse(String uri) {
        String s = uri.trim();
        int i = s.indexOf("://");
        String scheme = i < 0 ? "" : s.substring(0, i).toLowerCase(Locale.ROOT);
        if (!SCHEME.matcher(scheme).matches()) {
            throw new IllegalArgumentException("not a node link");
        }
        if (scheme.equals("ss")) {
            return ShadowsocksNode.parse(s);
        }
        throw new UnsupportedSchemeException(scheme);
    }
}
