package com.bridge.filt3r.core.nodes;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Consumer;
import java.util.function.LongSupplier;


/**
 * Keeps the node list, ranks nodes by a score (median of recent test times plus penalties for few
 * samples, old samples and recent failures; fast nodes, median under {@link #FAST_MS} with the
 * latest test passed, rank before slower ones), blacklists a node
 * after {@value #FAILURES_TO_BLACKLIST} failures in a row, and keeps using the current node until
 * it dies. A blacklisted node is tried again after a while (5 minutes, doubling per repeat up to
 * an hour), and failures are not counted while the device has no network, so a short outage never
 * leaves the list empty. It also tracks a full scan that tries every node once. All methods are thread safe.
 */
public final class NodeManager {

    public static final int FAILURES_TO_BLACKLIST = 3;
    static final long BLACKLIST_BASE_MS = 5 * 60_000L;
    static final long BLACKLIST_MAX_MS = 60 * 60_000L;
    /** How long a node stays out after a certificate failure (see {@link PermanentNodeException}); monotonic clock. */
    static final long CERT_BLACKLIST_MS = 6 * 60 * 60_000L;
    private static final int SAMPLES = 5;

    /** A node is fast when its median test time is under this (ms). */
    public static final long FAST_MS = 1400;

    /** Fast tier first, then lower score. */
    static int compareRank(Entry a, Entry b, long now) {
        int byTier = Boolean.compare(!a.fastTier(), !b.fastTier());
        return byTier != 0 ? byTier : Long.compare(a.score(now), b.score(now));
    }

    /** Called when a pin is dropped by the manager (not by {@link #unpin}); outside the lock. */
    public interface PinListener {
        /** @param dead true if the node failed {@value NodeManager#FAILURES_TO_BLACKLIST} times, false if it left the list */
        void onPinCleared(Node node, boolean dead);
    }

    /** Called (outside the manager's lock) whenever the current node changes; null means none is usable. */
    public interface Listener {
        void onCurrentChanged(Node node);
    }

    static final class Entry {
        static final long NEVER = Long.MIN_VALUE;
        static final long FEW_SAMPLES_PENALTY_MS = 20;      // per sample below SAMPLES
        static final long AGE_FREE_MS = 2 * 3_600_000L;     // no age penalty for the first 2 h
        static final long AGE_PENALTY_PER_HOUR_MS = 25;     // per started hour beyond AGE_FREE_MS
        static final long AGE_PENALTY_MAX_MS = 200;
        static final long FAILURE_PENALTY_MS = 150;         // per false in the outcome ring
        static final long FRESH_MS = 60_000;                // "answered just now", preferred at failover

        final Node node;
        final long[] samples = new long[SAMPLES];
        int count;      // samples stored so far (at most SAMPLES)
        int next;       // ring position
        int failures;   // consecutive
        long lastTestAt = NEVER;  // clock ms of the newest sample
        long lastTriedAt = NEVER; // clock ms of the last counted test attempt
        long lastOkAt = NEVER;    // clock ms of the last successful test this session (never restored)
        long lastOkWallMs;        // wall-clock ms of that test (display only)
        final boolean[] outcomes = new boolean[SAMPLES]; // ring of recent test outcomes
        int outcomeCount;
        int outcomeNext;
        int strikes;    // blacklistings since the last working test
        long blacklistedUntil; // clock time (ms); 0 = never blacklisted
        boolean certificate;   // blacklistedUntil came from a certificate failure, not from the three-strikes backoff
        Boolean ipv6;   // null until probed: does the node reach IPv6 destinations?
        long speedBps = -1; // download speed through the node, -1 if never measured

        Entry(Node node) {
            this.node = node;
        }

        void addSample(long ms) {
            samples[next] = ms;
            next = (next + 1) % SAMPLES;
            count = Math.min(count + 1, SAMPLES);
        }

        /** @return the median of the stored samples, or Long.MAX_VALUE if there are none */
        long median() {
            if (count == 0) {
                return Long.MAX_VALUE;
            }
            long[] s = Arrays.copyOf(samples, count);
            Arrays.sort(s);
            return s[count / 2];
        }

        void addOutcome(boolean ok) {
            outcomes[outcomeNext] = ok;
            outcomeNext = (outcomeNext + 1) % SAMPLES;
            outcomeCount = Math.min(outcomeCount + 1, SAMPLES);
        }

        /** Median rule: answered at least once and the median is under {@link NodeManager#FAST_MS}. */
        boolean fast() {
            return count > 0 && median() < FAST_MS;
        }

        /** Fast, and the latest test did not fail: a failing fast node drops to the slow tier. */
        boolean fastTier() {
            return fast() && (outcomeCount == 0 || outcomes[(outcomeNext + SAMPLES - 1) % SAMPLES]);
        }

        /** Lower is better; Long.MAX_VALUE if there are no samples. */
        long score(long now) {
            if (count == 0) {
                return Long.MAX_VALUE;
            }
            long agePenalty;
            if (lastTestAt == NEVER) {
                agePenalty = AGE_PENALTY_MAX_MS;
            } else {
                long over = (now - lastTestAt) - AGE_FREE_MS;
                agePenalty = over <= 0 ? 0
                        : Math.min(AGE_PENALTY_MAX_MS, (over / 3_600_000L + 1) * AGE_PENALTY_PER_HOUR_MS);
            }
            int falses = 0;
            for (int i = 0; i < outcomeCount; i++) {
                if (!outcomes[i]) {
                    falses++;
                }
            }
            return median() + (SAMPLES - count) * FEW_SAMPLES_PENALTY_MS + agePenalty + falses * FAILURE_PENALTY_MS;
        }
    }

    private final Map<String, Entry> entries = new HashMap<>();
    private final List<String> order = new ArrayList<>();
    private final LongSupplier clock;
    private final LongSupplier wallClock; // display ages, the end of a saved certificate blacklisting
    private boolean online = true; // false while the device has no network
    private final Listener listener;
    private PinListener pinListener;
    private Entry current;
    private String pinned; // key of the pinned node, or null
    private long lastRoundAt; // wall-clock ms of the last finished test round, 0 if none yet
    private final ScanPlan scan = new ScanPlan(); // the full scan; guarded by this

    public NodeManager(Listener listener) {
        // Monotonic: a clock change must not stretch a blacklisting. Wall clock: only for "N min ago" texts and
        // for saving the end of a blacklisting, because the monotonic one stops while the phone sleeps.
        this(listener, () -> System.nanoTime() / 1_000_000, System::currentTimeMillis);
    }

    NodeManager(Listener listener, LongSupplier clock) {
        this(listener, clock, clock);
    }

    /**
     * @param clock     monotonic ms for blacklistings, backoff and test ages; the app passes one that keeps counting while
     *                  the phone sleeps ({@code SystemClock::elapsedRealtime})
     * @param wallClock wall-clock ms, for "N min ago" texts and the saved end of a certificate blacklisting
     */
    public NodeManager(Listener listener, LongSupplier clock, LongSupplier wallClock) {
        this.listener = listener;
        this.clock = clock;
        this.wallClock = wallClock;
    }

    private FailureListener failureListener;
    private Node lastUnpinned; // set by blacklist(), read by the caller under the same lock

    /** Called when a failure leaves the current node suspect (not yet blacklisted); outside the lock. */
    public interface FailureListener {
        void onCurrentFailed(Node node);
    }

    /** Sets the listener told when the current node fails without being blacklisted yet. */
    public synchronized void setFailureListener(FailureListener l) {
        failureListener = l;
    }

    /** Told, outside the lock, whenever a node is blacklisted; for diagnostics only. */
    public interface BlacklistListener {
        /**
         * @param verifiedDead true when a failover check found it dead, false for three failures in a row
         * @param strikes how many times this node has been blacklisted (the span doubles each time)
         */
        void onBlacklisted(Node node, boolean verifiedDead, boolean wasCurrent, boolean wasPinned, int strikes);
    }

    private BlacklistListener blacklistListener;

    public synchronized void setBlacklistListener(BlacklistListener l) {
        blacklistListener = l;
    }

    private volatile Consumer<String> diagnostics = line -> { };

    /** Sets where {@link #diagnose} lines go (the app's log). Core code has no logger of its own. */
    public void setDiagnostics(Consumer<String> sink) {
        diagnostics = sink;
    }

    /** A line for the diagnostic log: failures and failover decisions. Never put an address you are connecting to in it. */
    public void diagnose(String line) {
        diagnostics.accept(line);
    }

    private boolean blacklisted(Entry e) {
        return clock.getAsLong() < e.blacklistedUntil;
    }

    private boolean certBlacklisted(Entry e) {
        return e.certificate && blacklisted(e);
    }

    /**
     * Tells the manager whether the Android network the VPN runs over is validated, that is has
     * NET_CAPABILITY_VALIDATED: Android's own internet check passed, so it is no captive portal. Starts true.
     * While it is false a {@link PermanentNodeException} is an ordinary failure (three strikes, with backoff),
     * because a portal or a filtering network shows every node a certificate that is not theirs.
     */
    public void setNetworkValidated(boolean validated) {
        networkValidated = validated;
    }

    /**
     * The device moved to another network (Wi-Fi to mobile, say): every certificate blacklisting ends, because
     * the failure may have come from the old network. Timed blacklistings are left alone; {@link #setOnline}
     * clears those when the network comes back.
     */
    public void networkChanged() {
        boolean changed;
        synchronized (this) {
            clearCertificateBlacklisting();
            changed = reselect(current);
        }
        notifyChange(changed);
    }

    /** Lock held. */
    private void clearCertificateBlacklisting() {
        for (Entry e : entries.values()) {
            if (e.certificate) {
                e.certificate = false;
                e.blacklistedUntil = 0;
            }
        }
    }

    private volatile boolean networkValidated = true; // see setNetworkValidated

    /** False while {@link #setOnline} was last told the device has no network. */
    public synchronized boolean isOnline() {
        return online;
    }

    /**
     * Tells the manager whether the device has a network. Nothing is counted against a node while
     * it has none. Whenever the network comes back every failure count and blacklisting, certificate
     * ones too, is cleared, because an outage looks exactly like every node dying.
     */
    public void setOnline(boolean value) {
        boolean changed = false;
        synchronized (this) {
            boolean wasOffline = !online;
            online = value;
            if (value) {
                if (wasOffline) {
                    clearCertificateBlacklisting();
                }
                for (Entry e : entries.values()) {
                    e.failures = 0;
                    e.strikes = 0;
                    if (!certBlacklisted(e)) {
                        e.blacklistedUntil = 0;
                        e.certificate = false;
                    }
                }
                changed = reselect(current);
            }
        }
        notifyChange(changed);
    }

    private static String key(Node n) {
        return n.host + ":" + n.port;
    }

    /**
     * Replaces the node list after the node files changed but no subscription was downloaded (a node
     * was added or removed). Test times of nodes that are still listed are kept; failures and timed
     * blacklisting start over, but a node whose certificate failed (see {@link PermanentNodeException}) stays out
     * for the rest of its {@link #CERT_BLACKLIST_MS}.
     */
    public void setNodes(List<Node> nodes) {
        replaceNodes(nodes, true);
    }

    /**
     * Replaces the node list with a fresh subscription result. Test times of nodes that are still
     * listed are kept; failures and every blacklisting, permanent ones too, start over.
     */
    public void setNodesAfterUpdate(List<Node> nodes) {
        replaceNodes(nodes, false);
    }

    private void replaceNodes(List<Node> nodes, boolean keepPermanent) {
        boolean changed;
        Node unpinned = null;
        synchronized (this) {
            Map<String, Entry> old = new HashMap<>(entries);
            entries.clear();
            order.clear();
            for (Node n : nodes) {
                String k = key(n);
                if (entries.containsKey(k)) {
                    continue;
                }
                Entry e = new Entry(n);
                Entry before = old.get(k);
                if (before != null) {
                    System.arraycopy(before.samples, 0, e.samples, 0, SAMPLES);
                    e.count = before.count;
                    e.next = before.next;
                    e.ipv6 = before.ipv6;
                    e.speedBps = before.speedBps;
                    e.lastTestAt = before.lastTestAt;
                    e.lastTriedAt = before.lastTriedAt;
                    e.lastOkAt = before.lastOkAt;
                    e.lastOkWallMs = before.lastOkWallMs;
                    System.arraycopy(before.outcomes, 0, e.outcomes, 0, SAMPLES);
                    e.outcomeCount = before.outcomeCount;
                    e.outcomeNext = before.outcomeNext;
                    if (keepPermanent && certBlacklisted(before)) {
                        e.blacklistedUntil = before.blacklistedUntil;
                        e.certificate = true;
                    }
                }
                entries.put(k, e);
                order.add(k);
            }
            // A pin on a node that left the list is dropped (a restored pin has no old entry yet).
            if (pinned != null && !entries.containsKey(pinned)) {
                Entry gone = old.get(pinned);
                pinned = null;
                unpinned = gone == null ? null : gone.node;
            }
            Entry keep = current == null ? null : entries.get(key(current.node));
            changed = reselect(keep);
        }
        notifyChange(changed);
        if (unpinned != null && pinListener != null) {
            pinListener.onPinCleared(unpinned, false);
        }
    }

    /** Switches to the best-ranked tested node. Used after a first test round, when "first to answer" is not "best". */
    public void selectBest() {
        boolean changed;
        synchronized (this) {
            changed = reselect(null);
        }
        notifyChange(changed);
    }

    /** The node to use now, or null if none has been tested and found working yet. */
    public synchronized Node current() {
        return current == null ? null : current.node;
    }

    /** Wall-clock time (ms) when the last test round finished, or 0 if none has finished yet. */
    public synchronized long lastRoundMs() {
        return lastRoundAt;
    }

    /** A test round just finished (called by the tester, whatever the results were). */
    public synchronized void markRoundDone() {
        lastRoundAt = System.currentTimeMillis();
    }

    public synchronized int size() {
        return entries.size();
    }

    public synchronized int blacklistedCount() {
        int n = 0;
        for (Entry e : entries.values()) {
            if (blacklisted(e)) {
                n++;
            }
        }
        return n;
    }

    /** Every node, best first: working ones by score, then untested ones, then blacklisted ones. */
    public synchronized List<NodeInfo> snapshot() {
        long now = clock.getAsLong();
        Map<Node, Long> scores = new HashMap<>();
        Map<Node, Boolean> tiers = new HashMap<>();
        List<NodeInfo> out = new ArrayList<>(order.size());
        for (String k : order) {
            Entry e = entries.get(k);
            NodeInfo.State state = blacklisted(e) ? NodeInfo.State.BLACKLISTED
                    : confirmed(e) ? NodeInfo.State.WORKING : NodeInfo.State.UNTESTED;
            scores.put(e.node, e.score(now));
            tiers.put(e.node, e.fastTier());
            out.add(new NodeInfo(e.node, state, state == NodeInfo.State.WORKING ? e.median() : -1, e.failures, e == current, e.ipv6,
                    k.equals(pinned), e.speedBps, e.lastTriedAt != Entry.NEVER,
                    state == NodeInfo.State.WORKING ? wallClock.getAsLong() - e.lastOkWallMs : -1));
        }
        // Stable sort: ties keep subscription order.
        out.sort((a, b) -> {
            int byState = a.state.compareTo(b.state);
            if (byState != 0) {
                return byState;
            }
            int byTier = Boolean.compare(!tiers.get(a.node), !tiers.get(b.node));
            if (byTier != 0) {
                return byTier;
            }
            return Long.compare(scores.get(a.node), scores.get(b.node));
        });
        return out;
    }

    /** Records whether the node reaches IPv6 destinations (the result of a probe). */
    public synchronized void setIpv6(Node node, boolean reachable) {
        Entry e = entries.get(key(node));
        if (e != null) {
            e.ipv6 = reachable;
        }
    }

    /** Records a download speed measured through the node, in bytes per second. */
    public synchronized void setSpeed(Node node, long bytesPerSecond) {
        Entry e = entries.get(key(node));
        if (e != null) {
            e.speedBps = bytesPerSecond;
        }
    }

    /**
     * Pins a node: it carries traffic whenever it is usable. Only a node that answered a test can
     * be pinned.
     *
     * @return false if the node is unknown, blacklisted or has not answered a test in this session
     */
    public boolean pin(Node node) {
        boolean changed;
        synchronized (this) {
            Entry e = entries.get(key(node));
            if (e == null || blacklisted(e) || !confirmed(e)) {
                return false;
            }
            pinned = key(node);
            changed = reselect(current);
        }
        notifyChange(changed);
        return true;
    }

    /** Removes the pin; the current node keeps carrying traffic until it dies. */
    public synchronized void unpin() {
        pinned = null;
    }

    /** Restores a pin saved earlier (see {@link #keyOf}); it applies once that node has answered a test. */
    public synchronized void restorePin(String key) {
        pinned = key;
    }

    /** The pinned node's key, or null. */
    public synchronized String pinnedKey() {
        return pinned;
    }

    /** Stable id of a node, for saving a pin. */
    public static String keyOf(Node n) {
        return key(n);
    }

    public synchronized void setPinListener(PinListener l) {
        pinListener = l;
    }

    /** @return true only if there is a current node that was probed and has IPv6 egress */
    public synchronized boolean currentHasIpv6() {
        return current != null && Boolean.TRUE.equals(current.ipv6);
    }

    /** @return true if there is a current node that has not been probed for IPv6 yet */
    public synchronized boolean currentIpv6Unknown() {
        return current != null && current.ipv6 == null;
    }

    /** A test round finished for this node: a working time in ms resets its failure count and lifts a blacklisting. */
    public void recordTest(Node node, long ms) {
        boolean changed = false;
        synchronized (this) {
            Entry e = entries.get(key(node));
            if (e == null) {
                return;
            }
            long now = clock.getAsLong();
            e.addSample(ms);
            e.lastTestAt = now;
            e.lastTriedAt = now;
            e.lastOkAt = now;
            e.lastOkWallMs = wallClock.getAsLong();
            e.addOutcome(true);
            e.failures = 0;
            e.strikes = 0;
            e.blacklistedUntil = 0;
            if (current == null || key(node).equals(pinned)) {
                changed = reselect(current);
            }
        }
        notifyChange(changed);
    }

    /** Ordinary traffic worked through this node. */
    public synchronized void recordSuccess(Node node) {
        Entry e = entries.get(key(node));
        if (e != null) {
            e.failures = 0;
        }
    }

    /** {@link #recordFailure(Node, String, Throwable)} for a failure that has no exception. */
    public void recordFailure(Node node, String reason) {
        recordFailure(node, reason, null);
    }

    /**
     * A connection or test through this node failed; the third one in a row blacklists it. Ignored
     * while the device has no network. A node that fails again right after its blacklisting ended
     * is blacklisted again for twice as long. A {@link PermanentNodeException} (as the cause or
     * anywhere in its chain) blacklists the node at once for {@link #CERT_BLACKLIST_MS}, unless the network is
     * not validated (see {@link #setNetworkValidated}); a network change or an update of the list ends it early.
     */
    public void recordFailure(Node node, String reason, Throwable cause) {
        for (Throwable t = cause; t != null && networkValidated; t = t.getCause()) {
            if (t instanceof PermanentNodeException) {
                diagnose("permanent failure " + node.name + ": " + reason);
                kill(node, true);
                return;
            }
        }
        boolean changed = false;
        Node unpinned = null;
        FailureListener fl = null;
        BlacklistListener bl = null;
        boolean wasCurrent = false;
        int strikes = 0;
        int failures = 0;
        boolean isCurrent = false;
        synchronized (this) {
            Entry e = entries.get(key(node));
            if (!online || e == null || blacklisted(e)) {
                return;
            }
            e.lastTriedAt = clock.getAsLong();
            e.addOutcome(false);
            isCurrent = e == current;
            if ((failures = ++e.failures) >= FAILURES_TO_BLACKLIST) {
                wasCurrent = e == current;
                changed = blacklist(e, false);
                unpinned = lastUnpinned;
                strikes = e.strikes;
                bl = blacklistListener;
            } else if (e == current) {
                fl = failureListener;
            }
        }
        diagnose("failure " + failures + "/" + FAILURES_TO_BLACKLIST + " " + node.name + ": " + reason
                + ", current=" + isCurrent);
        notifyChange(changed);
        if (bl != null) {
            bl.onBlacklisted(node, false, wasCurrent, unpinned != null, strikes);
        }
        if (unpinned != null && pinListener != null) {
            pinListener.onPinCleared(unpinned, true);
        }
        if (fl != null) {
            fl.onCurrentFailed(node);
        }
    }

    /**
     * The node is known to be dead (a verified failover check): blacklists it at once. Same guards
     * as {@link #recordFailure}.
     */
    public void markDead(Node node) {
        kill(node, false);
    }

    /** Blacklists at once; {@code permanent} (a certificate failure) keeps it out for {@link #CERT_BLACKLIST_MS} instead of the backoff span. */
    private void kill(Node node, boolean permanent) {
        boolean changed;
        Node unpinned;
        BlacklistListener bl;
        boolean wasCurrent;
        int strikes;
        synchronized (this) {
            Entry e = entries.get(key(node));
            if (!online || e == null || certBlacklisted(e) || (blacklisted(e) && !permanent)) {
                return;
            }
            e.lastTriedAt = clock.getAsLong();
            e.addOutcome(false);
            wasCurrent = e == current;
            changed = blacklist(e, permanent);
            unpinned = lastUnpinned;
            strikes = e.strikes;
            bl = blacklistListener;
        }
        notifyChange(changed);
        if (bl != null) {
            bl.onBlacklisted(node, true, wasCurrent, unpinned != null, strikes);
        }
        if (unpinned != null && pinListener != null) {
            pinListener.onPinCleared(unpinned, true);
        }
    }

    /** Blacklists the entry (lock held). Sets {@link #lastUnpinned}. @return true if the current node changed */
    private boolean blacklist(Entry e, boolean permanent) {
        lastUnpinned = null;
        long span = Math.min(BLACKLIST_BASE_MS << Math.min(e.strikes, 10), BLACKLIST_MAX_MS);
        e.strikes++;
        e.certificate = permanent;
        e.blacklistedUntil = clock.getAsLong() + (permanent ? CERT_BLACKLIST_MS : span);
        if (key(e.node).equals(pinned)) {
            pinned = null;
            lastUnpinned = e.node;
        }
        return e == current && reselect(null);
    }

    /** Up to {@code n} usable tested nodes other than the current one, best score first. */
    public synchronized List<Node> standbys(int n) {
        long now = clock.getAsLong();
        List<Entry> list = new ArrayList<>();
        for (String k : order) {
            Entry e = entries.get(k);
            if (!blacklisted(e) && e.count > 0 && e != current) {
                list.add(e);
            }
        }
        list.sort((a, b) -> compareRank(a, b, now));
        List<Node> out = new ArrayList<>();
        for (int i = 0; i < Math.min(n, list.size()); i++) {
            out.add(list.get(i).node);
        }
        return out;
    }

    /**
     * Nodes to test in the next round: the {@code top} best-scored nodes that have samples, then the
     * {@code explore} least recently tested others (never-tested first, random among equals), plus
     * the pinned node.
     */
    public synchronized List<Node> pickForTest(int top, int explore, Random rng) {
        long now = clock.getAsLong();
        List<Entry> usable = new ArrayList<>();
        for (String k : order) {
            Entry e = entries.get(k);
            if (!blacklisted(e)) {
                usable.add(e);
            }
        }
        if (usable.isEmpty()) {
            // Every node is blacklisted (a long outage, a captive portal): test them anyway.
            // A working answer lifts the blacklisting; waiting it out could take an hour.
            for (String k : order) {
                usable.add(entries.get(k));
            }
        }
        List<Entry> ranked = new ArrayList<>(usable);
        ranked.sort((a, b) -> compareRank(a, b, now));
        List<Node> out = new ArrayList<>();
        List<Entry> rest = new ArrayList<>();
        for (int i = 0; i < ranked.size(); i++) {
            if (i < top && ranked.get(i).count > 0) {
                out.add(ranked.get(i).node);
            } else {
                rest.add(ranked.get(i));
            }
        }
        Collections.shuffle(rest, rng);
        rest.sort(Comparator.comparingLong(e -> e.lastTriedAt));
        for (int i = 0; i < Math.min(explore, rest.size()); i++) {
            out.add(rest.get(i).node);
        }
        Entry p = pinned == null ? null : entries.get(pinned);
        if (p != null && !blacklisted(p) && !out.contains(p.node)) {
            out.add(p.node);
        }
        return out;
    }

    /** Saved form of one node's ranking: key, its samples and the age of the newest one. */
    public static final class Rank {
        public final String key;
        public final long[] samples;
        public final long ageMs;

        public Rank(String key, long[] samples, long ageMs) {
            this.key = key;
            this.samples = samples;
            this.ageMs = ageMs;
        }
    }

    /**
     * The best {@code min} nodes that have samples and are not blacklisted, plus every further
     * fast-tier node, at most {@code max}, for saving (a restored node that fails this session drops
     * out of the fast tier and is not saved as fast again).
     */
    public synchronized List<Rank> exportRanks(int min, int max) {
        long now = clock.getAsLong();
        List<Entry> list = new ArrayList<>();
        for (String k : order) {
            Entry e = entries.get(k);
            if (!blacklisted(e) && e.count > 0 && e.lastTestAt != Entry.NEVER) {
                list.add(e);
            }
        }
        list.sort((a, b) -> compareRank(a, b, now));
        List<Rank> out = new ArrayList<>();
        for (int i = 0; i < Math.min(max, list.size()); i++) {
            if (i >= min && !list.get(i).fastTier()) {
                break;
            }
            Entry e = list.get(i);
            out.add(new Rank(key(e.node), Arrays.copyOf(e.samples, e.count), now - e.lastTestAt));
        }
        return out;
    }

    /**
     * Gives listed nodes that have no samples their saved samples. Restored nodes are ranked and
     * tested first but cannot become current until they answer a test in this session.
     */
    public synchronized void restoreRanks(List<Rank> ranks) {
        long now = clock.getAsLong();
        for (Rank r : ranks) {
            Entry e = entries.get(r.key);
            if (e == null || e.count != 0) {
                continue;
            }
            int c = Math.min(SAMPLES, r.samples.length);
            if (c == 0) {
                continue;
            }
            System.arraycopy(r.samples, 0, e.samples, 0, c);
            e.count = c;
            e.next = c % SAMPLES;
            e.lastTestAt = now - r.ageMs;
        }
    }

    /**
     * The nodes whose certificate blacklisting is still running, key ({@code host:port}) to the wall-clock ms it ends,
     * to save between runs. The wall clock is used because the monotonic one means nothing after a restart.
     */
    public synchronized Map<String, Long> exportPermanent() {
        Map<String, Long> out = new LinkedHashMap<>();
        long wallNow = wallClock.getAsLong();
        long now = clock.getAsLong();
        for (String k : order) {
            Entry e = entries.get(k);
            if (certBlacklisted(e)) {
                out.put(k, wallNow + (e.blacklistedUntil - now));
            }
        }
        return out;
    }

    /**
     * Blacklists the listed nodes again after a restart for what is left of their time, at most
     * {@link #CERT_BLACKLIST_MS}; one whose time has run out is not restored. Keys of nodes that are not listed
     * are ignored.
     *
     * @param untilWallMs key ({@code host:port}) to the wall-clock ms the blacklisting ends, as {@link #exportPermanent} gave it
     */
    public void restorePermanent(Map<String, Long> untilWallMs) {
        boolean changed;
        synchronized (this) {
            long wallNow = wallClock.getAsLong();
            long now = clock.getAsLong();
            for (Map.Entry<String, Long> saved : untilWallMs.entrySet()) {
                Entry e = entries.get(saved.getKey());
                long until = saved.getValue();
                long remaining = until <= wallNow ? 0 : Math.min(until - wallNow, CERT_BLACKLIST_MS); // no overflow from a damaged file
                if (e != null && remaining > 0) {
                    e.certificate = true;
                    e.blacklistedUntil = now + remaining;
                }
            }
            changed = reselect(current);
        }
        notifyChange(changed);
    }

    /** Counts only: no addresses, no passwords. */
    public synchronized String summary() {
        int tested = 0;
        for (Entry e : entries.values()) {
            if (e.count > 0) {
                tested++;
            }
        }
        return "nodes=" + entries.size() + " tested=" + tested + " blacklisted=" + blacklistedCount()
                + " fast=" + fastCount() + " current=" + (current == null ? "none" : current.median() + "ms");
    }

    /** Usable nodes that answered this session with a median under {@link #FAST_MS} (lock held). */
    private int fastCount() {
        int n = 0;
        for (Entry e : entries.values()) {
            if (!blacklisted(e) && confirmed(e) && e.fast()) {
                n++;
            }
        }
        return n;
    }

    /** Starts a full scan: every node is to be tried once from now on. */
    public synchronized void startSweep() {
        scan.begin(clock.getAsLong());
    }

    /** True while a full scan runs. */
    public synchronized boolean sweeping() {
        return scan.running();
    }

    /** Ends the running full scan. */
    public synchronized void finishSweep() {
        scan.finish(clock.getAsLong(), wallClock.getAsLong());
    }

    /** True when no scan runs and none ended within the last {@code repeatMs}. */
    public synchronized boolean sweepDue(long repeatMs) {
        return scan.due(clock.getAsLong(), repeatMs);
    }

    /**
     * The next nodes of a full scan: saved or earlier-ranked nodes first, the rest in random order.
     * The batch spreads what is left over what remains of the {@code windowMs}, one batch per
     * {@code stepMs}; once the window has passed, up to {@code max} per batch. Empty when no scan
     * runs or every node was tried.
     */
    public synchronized List<Node> nextSweepBatch(long windowMs, long stepMs, int max, Random rng) {
        List<Entry> inOrder = new ArrayList<>(order.size());
        for (String k : order) {
            inOrder.add(entries.get(k));
        }
        return scan.next(inOrder, clock.getAsLong(), windowMs, stepMs, max, rng);
    }

    /** Up to {@code max} usable nodes that answered this session under {@link #FAST_MS}, best score first. */
    public synchronized List<Node> fastNodes(int max) {
        long now = clock.getAsLong();
        List<Entry> list = new ArrayList<>();
        for (String k : order) {
            Entry e = entries.get(k);
            if (!blacklisted(e) && confirmed(e) && e.fast()) {
                list.add(e);
            }
        }
        list.sort((a, b) -> Long.compare(a.score(now), b.score(now)));
        List<Node> out = new ArrayList<>();
        for (int i = 0; i < Math.min(max, list.size()); i++) {
            out.add(list.get(i).node);
        }
        return out;
    }

    /** True when the current node is not pinned and its median is not under {@link #FAST_MS}. */
    public synchronized boolean currentIsSlow() {
        return pinned == null && current != null && !current.fast();
    }

    /**
     * State of the full scan. {@code done} = nodes tried since the scan began (blacklisted nodes
     * count as done); {@code doneAgoMs} = ms since the last scan ended, -1 if none ended this session.
     */
    public static final class ScanStatus {
        public final boolean running;
        public final int done;
        public final int total;
        public final int fast;
        public final long doneAgoMs;

        ScanStatus(boolean running, int done, int total, int fast, long doneAgoMs) {
            this.running = running;
            this.done = done;
            this.total = total;
            this.fast = fast;
            this.doneAgoMs = doneAgoMs;
        }
    }

    public synchronized ScanStatus scanStatus() {
        int left = scan.left(entries.values(), clock.getAsLong());
        return new ScanStatus(scan.running(), entries.size() - left, entries.size(), fastCount(),
                scan.doneAgoMs(wallClock.getAsLong()));
    }

    /**
     * The pinned node wins while it is usable and has answered a test; otherwise keeps {@code keep}
     * if it is usable, otherwise picks the best confirmed node. @return true if the current node changed
     */
    private boolean reselect(Entry keep) {
        Entry before = current;
        Entry p = pinned == null ? null : entries.get(pinned);
        if (p != null && !blacklisted(p) && confirmed(p)) {
            current = p;
        } else {
            current = keep != null && !blacklisted(keep) ? keep : best(clock.getAsLong());
        }
        return current != before;
    }

    private static boolean confirmed(Entry e) {
        return e.lastOkAt != Entry.NEVER;
    }

    /**
     * The best usable node that answered a test in this session. Nodes that answered within
     * {@link Entry#FRESH_MS} win over older ones; within each group fast nodes (median under
     * {@link #FAST_MS}, latest test passed) win over slower ones, then the lowest score wins.
     */
    private Entry best(long now) {
        Entry bestFresh = null;
        Entry bestAny = null;
        for (String k : order) {
            Entry e = entries.get(k);
            if (blacklisted(e) || !confirmed(e)) {
                continue;
            }
            if (bestAny == null || compareRank(e, bestAny, now) < 0) {
                bestAny = e;
            }
            if (now - e.lastOkAt <= Entry.FRESH_MS && (bestFresh == null || compareRank(e, bestFresh, now) < 0)) {
                bestFresh = e;
            }
        }
        return bestFresh != null ? bestFresh : bestAny;
    }

    /**
     * Moves to a clearly faster node if there is one. Never leaves a pinned node.
     *
     * @param ratio the candidate's median times this must still be at most the current median
     * @param minGainMs the candidate must be at least this many ms quicker (median)
     * @param minSamples the candidate needs this many samples
     * @return true if the current node changed
     */
    public boolean switchIfFaster(double ratio, long minGainMs, int minSamples) {
        synchronized (this) {
            if (pinned != null || current == null) {
                return false;
            }
            Entry cand = best(clock.getAsLong());
            if (cand == null || cand == current || cand.count < minSamples) {
                return false;
            }
            long cm = current.median();
            long bm = cand.median();
            if (bm * ratio > cm || cm - bm < minGainMs) {
                return false;
            }
            current = cand;
        }
        notifyChange(true);
        return true;
    }

    /**
     * After a full scan: moves an unpinned slow current node (median not under {@link #FAST_MS}) to the
     * best fresh fast-tier node that is at least {@code minGainMs} quicker. Never leaves a pinned node.
     *
     * @return true if the current node changed
     */
    public boolean switchIfSlow(int minSamples, long minGainMs) {
        synchronized (this) {
            if (pinned != null || current == null || current.fast()) {
                return false;
            }
            long now = clock.getAsLong();
            Entry cand = best(now);
            if (cand == null || cand == current || !cand.fastTier() || cand.count < minSamples
                    || now - cand.lastOkAt > Entry.FRESH_MS || current.median() - cand.median() < minGainMs) {
                return false;
            }
            current = cand;
        }
        notifyChange(true);
        return true;
    }

    private void notifyChange(boolean changed) {
        if (changed) {
            listener.onCurrentChanged(current());
        }
    }
}
