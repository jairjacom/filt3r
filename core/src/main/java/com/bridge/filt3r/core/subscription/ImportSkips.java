package com.bridge.filt3r.core.subscription;

import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

import com.bridge.filt3r.core.nodes.UnsupportedSchemeException;
import com.bridge.filt3r.core.trojan.TrojanRejectedException;
import com.bridge.filt3r.core.trojan.TrojanRejectedException.Reason;

/**
 * The entries of one import that were left out, and why: protocols we do not support (by scheme name),
 * the four reasons a Trojan entry is refused, and entries that are simply unusable. Subscription text is
 * untrusted, so only a few scheme names are kept; the rest count as unusable.
 */
public final class ImportSkips {

    private static final int MAX_SCHEMES = 8;
    private static final Pattern SCHEME = Pattern.compile("[a-z][a-z0-9]{0,15}");

    private final Map<String, Integer> unsupported = new LinkedHashMap<>();
    private final Map<Reason, Integer> refused = new EnumMap<>(Reason.class);
    private int other;

    /** Counts an entry whose parsing failed, by what the failure says about it. */
    void record(IllegalArgumentException e) {
        if (e instanceof UnsupportedSchemeException) {
            countUnsupported(((UnsupportedSchemeException) e).scheme());
        } else if (e instanceof TrojanRejectedException) {
            refused.merge(((TrojanRejectedException) e).reason(), 1, Integer::sum);
        } else {
            other++;
        }
    }

    /** Counts an entry of a protocol we do not support; {@code scheme} is for example "vless". */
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

    /** Unsupported protocols: scheme in lower case to count, in the order first seen. */
    public Map<String, Integer> unsupported() {
        return Collections.unmodifiableMap(unsupported);
    }

    /** Trojan entries refused under ADR 0007, by reason. */
    public Map<Reason, Integer> refused() {
        return Collections.unmodifiableMap(refused);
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
        return sum;
    }

    /** One line that {@link #decode} reads back, for the subscription cache file. */
    public String encode() {
        StringBuilder out = new StringBuilder("u=");
        boolean first = true;
        for (Map.Entry<String, Integer> e : unsupported.entrySet()) {
            out.append(first ? "" : ",").append(e.getKey()).append(':').append(e.getValue());
            first = false;
        }
        out.append(";r=");
        first = true;
        for (Map.Entry<Reason, Integer> e : refused.entrySet()) {
            out.append(first ? "" : ",").append(e.getKey().name()).append(':').append(e.getValue());
            first = false;
        }
        return out.append(";o=").append(other).toString();
    }

    /** Reads {@link #encode} output; anything it does not understand is ignored, never an error. */
    public static ImportSkips decode(String text) {
        ImportSkips skips = new ImportSkips();
        for (String section : text.split(";")) {
            if (section.startsWith("o=")) {
                skips.other = count(section.substring(2));
                continue;
            }
            boolean isUnsupported = section.startsWith("u=");
            if (!isUnsupported && !section.startsWith("r=")) {
                continue;
            }
            for (String item : section.substring(2).split(",")) {
                int colon = item.indexOf(':');
                if (colon <= 0) {
                    continue;
                }
                String name = item.substring(0, colon);
                int n = count(item.substring(colon + 1));
                if (isUnsupported) {
                    if (SCHEME.matcher(name).matches() && n > 0 && skips.unsupported.size() < MAX_SCHEMES) {
                        skips.unsupported.put(name, n);
                    }
                } else if (n > 0) {
                    try {
                        skips.refused.put(Reason.valueOf(name), n);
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
