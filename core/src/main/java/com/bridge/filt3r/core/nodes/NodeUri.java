package com.bridge.filt3r.core.nodes;

import java.util.Locale;
import java.util.regex.Pattern;

import com.bridge.filt3r.core.shadowsocks.ShadowsocksNode;
import com.bridge.filt3r.core.trojan.TrojanNode;
import com.bridge.filt3r.core.trojan.TrojanRejectedException;
import com.bridge.filt3r.core.vless.VlessNode;
import com.bridge.filt3r.core.vless.VlessRejectedException;
import com.bridge.filt3r.core.vmess.VmessNode;
import com.bridge.filt3r.core.vmess.VmessRejectedException;

/** Reads one node link and picks the node kind by its scheme. */
public final class NodeUri {

    private static final Pattern SCHEME = Pattern.compile("[a-z][a-z0-9+.-]{0,15}");

    /** The longest node link any protocol accepts; the backup reader allows the same length, so a node that was accepted can be restored. */
    public static final int MAX_LINK = 4096;

    private NodeUri() {
    }

    /**
     * @throws UnsupportedSchemeException if the link has a well-formed scheme naming a protocol we do not support
     * @throws TrojanRejectedException    if a trojan:// link is well formed but not usable (ADR 0007)
     * @throws VlessRejectedException     if a vless:// link is well formed but not usable
     * @throws VmessRejectedException     if a vmess:// link is well formed but not usable
     * @throws MalformedLinkException     if the text has no well-formed scheme, or the link is malformed
     */
    public static Node parse(String uri) {
        String s = uri.trim();
        int i = s.indexOf("://");
        String scheme = i < 0 ? "" : s.substring(0, i).toLowerCase(Locale.ROOT);
        if (!SCHEME.matcher(scheme).matches()) {
            throw new MalformedLinkException(MalformedLinkException.Reason.NOT_A_LINK);
        }
        if (scheme.equals("ss")) {
            return ShadowsocksNode.parse(s);
        }
        if (scheme.equals("trojan")) {
            return TrojanNode.parse(s);
        }
        if (scheme.equals("vless")) {
            return VlessNode.parse(s);
        }
        if (scheme.equals("vmess")) {
            return VmessNode.parse(s);
        }
        throw new UnsupportedSchemeException(scheme);
    }
}
