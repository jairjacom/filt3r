package com.bridge.filt3r.core.subscription;

import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

import com.bridge.filt3r.core.nodes.UnsupportedSchemeException;
import com.bridge.filt3r.core.trojan.TrojanRejectedException;
import com.bridge.filt3r.core.trojan.TrojanRejectedException.Reason;
import com.bridge.filt3r.core.nodes.Node;
import com.bridge.filt3r.core.vless.VlessNode;
import com.bridge.filt3r.core.vless.VlessRejectedException;
import com.bridge.filt3r.core.vmess.VmessNode;
import com.bridge.filt3r.core.vmess.VmessRejectedException;

/**
 * The entries of one import that were left out, and why: protocols we do not support (by scheme name),
 * the reasons a Trojan, VLESS or VMess entry is refused, and entries that are simply unusable; plus the options
 * of kept VLESS and VMess nodes that are ignored. Subscription text is
 * untrusted, so only a few scheme names are kept; the rest count as unusable.
 */
public final class ImportSkips {

    private static final int MAX_SCHEMES = 8;
    private static final Pattern SCHEME = Pattern.compile("[a-z][a-z0-9]{0,15}");

    private final Map<String, Integer> unsupported = new LinkedHashMap<>();
    private final Map<Reason, Integer> refused = new EnumMap<>(Reason.class);
    private final Map<VlessRejectedException.Reason, Integer> refusedVless =
            new EnumMap<>(VlessRejectedException.Reason.class);
    private final Map<VmessRejectedException.Reason, Integer> refusedVmess =
            new EnumMap<>(VmessRejectedException.Reason.class);
    private final Map<IgnoredOption, Integer> ignored = new EnumMap<>(IgnoredOption.class);
    private final Map<IgnoredOption, Integer> ignoredVmess = new EnumMap<>(IgnoredOption.class);
    private int other;

    /** An option of an accepted node that is read and dropped: the node still works. */
    public enum IgnoredOption { FINGERPRINT, ALPN }

    /** Counts an entry whose parsing failed, by what the failure says about it. */
    void record(IllegalArgumentException e) {
        if (e instanceof UnsupportedSchemeException) {
            countUnsupported(((UnsupportedSchemeException) e).scheme());
        } else if (e instanceof TrojanRejectedException) {
            refused.merge(((TrojanRejectedException) e).reason(), 1, Integer::sum);
        } else if (e instanceof VlessRejectedException) {
            refusedVless.merge(((VlessRejectedException) e).reason(), 1, Integer::sum);
        } else if (e instanceof VmessRejectedException) {
            refusedVmess.merge(((VmessRejectedException) e).reason(), 1, Integer::sum);
        } else {
            other++;
        }
    }

    /** Counts an entry of a protocol we do not support; {@code scheme} is for example "hysteria2". */
    void countUnsupported(String scheme) {
        if (!unsupported.containsKey(scheme) && unsupported.size() >= MAX_SCHEMES) {
            other++;
            return;
        }
        unsupported.merge(scheme, 1, Integer::sum);
    }

    /** Counts an entry that is unusable for no reason worth naming (malformed, a Shadowsocks plugin). */
    void countOther() {
        other++;
    }

    /** Counts the options an accepted node had that we do not act on. */
    void recordAccepted(Node node) {
        if (node instanceof VlessNode) {
            VlessNode v = (VlessNode) node;
            countIgnored(ignored, v.ignoredFingerprint, v.ignoredAlpn);
        } else if (node instanceof VmessNode) {
            VmessNode v = (VmessNode) node;
            countIgnored(ignoredVmess, v.ignoredFingerprint, v.ignoredAlpn);
        }
    }

    private static void countIgnored(Map<IgnoredOption, Integer> into, boolean fingerprint, boolean alpn) {
        if (fingerprint) {
            into.merge(IgnoredOption.FINGERPRINT, 1, Integer::sum);
        }
        if (alpn) {
            into.merge(IgnoredOption.ALPN, 1, Integer::sum);
        }
    }

    /** Unsupported protocols: scheme in lower case to count, in the order first seen. */
    public Map<String, Integer> unsupported() {
        return Collections.unmodifiableMap(unsupported);
    }

    /** Trojan entries refused under ADR 0007, by reason. */
    public Map<Reason, Integer> refused() {
        return Collections.unmodifiableMap(refused);
    }

    /** VLESS entries refused (see .scratch/vless/spec.md), by reason. */
    public Map<VlessRejectedException.Reason, Integer> refusedVless() {
        return Collections.unmodifiableMap(refusedVless);
    }

    /** VMess entries refused (see .scratch/vmess/spec.md), by reason. */
    public Map<VmessRejectedException.Reason, Integer> refusedVmess() {
        return Collections.unmodifiableMap(refusedVmess);
    }

    /**
     * Options of kept VLESS nodes that we read but do not act on, by option. Not skipped entries, so not in
     * {@link #total}. Saved in the subscription cache line; each subscription update replaces them.
     */
    public Map<IgnoredOption, Integer> ignored() {
        return Collections.unmodifiableMap(ignored);
    }

    /** Options of kept VMess nodes that we read but do not act on, by option; counted like {@link #ignored}. */
    public Map<IgnoredOption, Integer> ignoredVmess() {
        return Collections.unmodifiableMap(ignoredVmess);
    }

    public int other() {
        return other;
    }

    public int total() {
        int sum = other;
        for (int n : unsupported.values()) {
            sum += n;
        }
        for (int n : refused.values()) {
            sum += n;
        }
        for (int n : refusedVless.values()) {
            sum += n;
        }
        for (int n : refusedVmess.values()) {
            sum += n;
        }
        return sum;
    }

    /**
     * One line that {@link #decode} reads back, for the subscription cache file. Sections: u unsupported protocols,
     * r Trojan refusals, v VLESS refusals, i VLESS ignored options, w VMess refusals, j VMess ignored options,
     * o other entries.
     */
    public String encode() {
        StringBuilder out = new StringBuilder("u=");
        boolean first = true;
        for (Map.Entry<String, Integer> e : unsupported.entrySet()) {
            out.append(first ? "" : ",").append(e.getKey()).append(':').append(e.getValue());
            first = false;
        }
        appendCounts(out, ";r=", refused);
        appendCounts(out, ";v=", refusedVless);
        appendCounts(out, ";i=", ignored);
        appendCounts(out, ";w=", refusedVmess);
        appendCounts(out, ";j=", ignoredVmess);
        return out.append(";o=").append(other).toString();
    }

    private static void appendCounts(StringBuilder out, String key, Map<?, Integer> counts) {
        out.append(key);
        boolean first = true;
        for (Map.Entry<?, Integer> e : counts.entrySet()) {
            out.append(first ? "" : ",").append(e.getKey()).append(':').append(e.getValue());
            first = false;
        }
    }

    /** The one-letter keys {@link #encode} writes, except "o=" (the count of other entries). */
    private static boolean isSectionKey(char c) {
        return c == 'u' || c == 'r' || c == 'v' || c == 'i' || c == 'w' || c == 'j';
    }

    /** Reads {@link #encode} output; anything it does not understand is ignored, never an error. */
    public static ImportSkips decode(String text) {
        ImportSkips skips = new ImportSkips();
        for (String section : text.split(";")) {
            if (section.startsWith("o=")) {
                skips.other = count(section.substring(2));
                continue;
            }
            if (section.length() < 2 || section.charAt(1) != '=' || !isSectionKey(section.charAt(0))) {
                continue;
            }
            char key = section.charAt(0);
            for (String item : section.substring(2).split(",")) {
                int colon = item.indexOf(':');
                if (colon <= 0) {
                    continue;
                }
                String name = item.substring(0, colon);
                int n = count(item.substring(colon + 1));
                if (key == 'u') {
                    // VMess was counted as unsupported by older versions; a saved line must not say so now
                    if (SCHEME.matcher(name).matches() && !name.equals("vmess") && n > 0
                            && skips.unsupported.size() < MAX_SCHEMES) {
                        skips.unsupported.put(name, n);
                    }
                } else if (n > 0) {
                    try {
                        switch (key) {
                            case 'r' -> skips.refused.put(Reason.valueOf(name), n);
                            case 'v' -> skips.refusedVless.put(VlessRejectedException.Reason.valueOf(name), n);
                            case 'i' -> skips.ignored.put(IgnoredOption.valueOf(name), n);
                            case 'w' -> skips.refusedVmess.put(VmessRejectedException.Reason.valueOf(name), n);
                            default -> skips.ignoredVmess.put(IgnoredOption.valueOf(name), n);
                        }
                    } catch (IllegalArgumentException e) {
                        // a reason from another version: ignored
                    }
                }
            }
        }
        return skips;
    }

    private static int count(String text) {
        try {
            return Math.max(0, Integer.parseInt(text));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
