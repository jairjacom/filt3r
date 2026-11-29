package com.bridge.filt3r.core.subscription;

import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.Map;

import com.bridge.filt3r.core.nodes.UnsupportedSchemeException;
import com.bridge.filt3r.core.trojan.TrojanRejectedException;
import com.bridge.filt3r.core.trojan.TrojanRejectedException.Reason;

/**
 * The entries of one import that were left out, and why: protocols we do not support (by scheme name),
 * the four reasons a Trojan entry is refused, and entries that are simply unusable.
 */
public final class ImportSkips {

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
}
