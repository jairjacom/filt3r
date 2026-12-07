package com.bridge.filt3r.core.util;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.LongSupplier;

/**
 * Remembers which name filt3r last answered for an IP, whichever app asked, so a connection that has no known
 * owner (or an owner with no name of its own) can still be shown by name and with the apps that asked lately.
 * Unlike {@link NameCache} it does not care who asked. It speaks about the name only when its memory is
 * unambiguous: if two different names were answered for the same IP within the last {@value #TTL_MS} ms, the
 * name is left out until the disagreement is that old. It lists up to {@value #MAX_ASKERS} apps that asked within
 * that time, newest first; the list is the guess, so several apps are not a disagreement. The result is a display
 * hint and never decides anything.
 */
public final class AddressNames {

    private static final long TTL_MS = 600_000;
    private static final int MAX_ENTRIES = 2000;
    private static final int MAX_ASKERS = 3;
    private static final long NEVER = Long.MIN_VALUE / 2; // far enough in the past that "within TTL_MS" is false

    /** An app that asked for the address, and how long before the question it did. */
    public static final class Asker {
        public final String key;
        public final String label;
        public final long ageMs;

        Asker(String key, String label, long ageMs) {
            this.key = key;
            this.label = label;
            this.ageMs = ageMs;
        }
    }

    /** What the memory says about one IP. The name is null when missing or ambiguous; the askers may be empty. */
    public static final class Hint {
        public final String name;
        public final List<Asker> askers; // newest first

        Hint(String name, List<Asker> askers) {
            this.name = name;
            this.askers = askers;
        }

        /** The askers' package keys, newest first, separated by a space: the form the connection log saves. */
        public String keys() {
            StringBuilder keys = new StringBuilder();
            for (Asker asker : askers) {
                keys.append(keys.length() == 0 ? "" : " ").append(asker.key);
            }
            return keys.toString();
        }
    }

    private static final class Seen {
        final String label;
        final long atMs;

        Seen(String label, long atMs) {
            this.label = label;
            this.atMs = atMs;
        }
    }

    private static final class Slot {
        String name; // the newest answer
        long nameConflictMs = NEVER; // when a different name was last answered
        // oldest asker first; kept in memory only, dropped with the slot after TTL_MS without an answer (or when the
        // service is recreated); a reconnect does not clear it
        final LinkedHashMap<String, Seen> askers = new LinkedHashMap<>();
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
            slot.askers.remove(appKey); // asking again makes it the newest
            slot.askers.put(appKey, new Seen(appLabel, now));
            if (slot.askers.size() > MAX_ASKERS) {
                removeOldest(slot.askers);
            }
        }
        slot.resolvedMs = now;
        slots.put(ip, slot);
        if (slots.size() > MAX_ENTRIES) {
            removeOldest(slots);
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
        List<Asker> askers = new ArrayList<>();
        for (Map.Entry<String, Seen> e : slot.askers.entrySet()) {
            long age = now - e.getValue().atMs;
            if (age < TTL_MS) {
                askers.add(new Asker(e.getKey(), e.getValue().label, age));
            }
        }
        if (name == null && askers.isEmpty()) {
            return null;
        }
        Collections.reverse(askers);
        return new Hint(name, askers);
    }

    private static void removeOldest(Map<String, ?> oldestFirst) {
        Iterator<String> oldest = oldestFirst.keySet().iterator();
        oldest.next();
        oldest.remove();
    }
}
