package com.bridge.filt3r.core.util;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Remembers which name filt3r last answered for an IP, whichever app asked, so a connection that has no known
 * owner (or an owner with no name of its own) can still be shown by name and with a guess at the app.
 * Unlike {@link NameCache} it does not care who asked, so it only speaks when its memory is unambiguous:
 * if two different names, or two different apps, were answered for the same IP within the last
 * {@value #TTL_MS} ms, that part is left out until the disagreement is that old. The result is a display
 * hint and never decides anything.
 */
public final class AddressNames {

    private static final long TTL_MS = 600_000;
    private static final int MAX_ENTRIES = 2000;
    private static final long NEVER = Long.MIN_VALUE / 2; // far enough in the past that "within TTL_MS" is false

    /** What the memory says about one IP. A part that is missing or ambiguous is null. */
    public static final class Hint {
        public final String name;
        public final String appKey;
        public final String appLabel;

        Hint(String name, String appKey, String appLabel) {
            this.name = name;
            this.appKey = appKey;
            this.appLabel = appLabel;
        }
    }

    private static final class Slot {
        String name; // the newest answer
        long nameConflictMs = NEVER; // when a different name was last answered
        String appKey; // the newest app that asked; null until one with a known owner did
        String appLabel;
        long appConflictMs = NEVER; // when a different app last asked
        long resolvedMs;
    }

    private final LongSupplier clock;
    private final Map<String, Slot> slots = new LinkedHashMap<>(); // oldest answer first

    /** @param clock milliseconds since the epoch */
    public AddressNames(LongSupplier clock) {
        this.clock = clock;
    }

    /**
     * Records that {@code name} was answered with {@code ip}.
     *
     * @param appKey the app that asked, or null when its owner was unknown
     * @param appLabel its display name; ignored when appKey is null
     */
    public synchronized void note(String ip, String name, String appKey, String appLabel) {
        long now = clock.getAsLong();
        Slot slot = slots.remove(ip); // a fresh answer goes to the end of the line
        if (slot != null && now - slot.resolvedMs >= TTL_MS) {
            slot = null;
        }
        if (slot == null) {
            slot = new Slot();
        } else if (!slot.name.equals(name)) {
            slot.nameConflictMs = now;
        }
        slot.name = name;
        if (appKey != null) {
            if (slot.appKey != null && !slot.appKey.equals(appKey)) {
                slot.appConflictMs = now;
            }
            slot.appKey = appKey;
            slot.appLabel = appLabel;
        }
        slot.resolvedMs = now;
        slots.put(ip, slot);
        if (slots.size() > MAX_ENTRIES) {
            Iterator<String> oldest = slots.keySet().iterator();
            oldest.next();
            oldest.remove();
        }
    }

    /** What was answered for this IP lately, or null when nothing usable is remembered. */
    public synchronized Hint find(String ip) {
        Slot slot = slots.get(ip);
        if (slot == null) {
            return null;
        }
        long now = clock.getAsLong();
        if (now - slot.resolvedMs >= TTL_MS) {
            slots.remove(ip);
            return null;
        }
        String name = now - slot.nameConflictMs < TTL_MS ? null : slot.name;
        String key = slot.appKey == null || now - slot.appConflictMs < TTL_MS ? null : slot.appKey;
        if (name == null && key == null) {
            return null;
        }
        return new Hint(name, key, key == null ? null : slot.appLabel);
    }
}
