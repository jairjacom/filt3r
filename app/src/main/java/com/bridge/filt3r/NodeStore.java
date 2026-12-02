package com.bridge.filt3r;

import com.bridge.filt3r.core.dns.NameResolver;
import com.bridge.filt3r.core.http.HttpsFetcher;
import com.bridge.filt3r.core.nodes.Node;
import com.bridge.filt3r.core.nodes.NodeManager;
import com.bridge.filt3r.core.nodes.NodeUri;
import com.bridge.filt3r.core.subscription.HostNameResolver;
import com.bridge.filt3r.core.subscription.ImportSkips;
import com.bridge.filt3r.core.subscription.SubscriptionParser;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * The node cache, one file per subscription slot (files/nodes_N.txt). The file holds the ss:// URLs
 * after a "#url" line naming the subscription it came from; its modification time is the time of
 * the last successful download. Files hold passwords, so they stay in private storage and are
 * never logged. A cache whose "#url" line no longer matches the slot's URL is ignored.
 */
final class NodeStore {

    private static final String URL_MARK = "#url ";
    private static final String SKIPS_MARK = "#skips ";

    private final File dir;
    private final List<Settings.Subscription> subscriptions;
    private final java.util.Set<String> hidden;
    private final java.util.function.IntFunction<String> currentUrl;

    /** @param currentUrl the slot's address in the settings right now, "" if it has none (a download is checked against it before it is saved) */
    NodeStore(File filesDir, List<Settings.Subscription> subscriptions, java.util.Set<String> hidden,
            java.util.function.IntFunction<String> currentUrl) {
        this.dir = filesDir;
        this.subscriptions = subscriptions;
        this.hidden = hidden;
        this.currentUrl = currentUrl;
    }

    boolean hasSubscriptions() {
        return !subscriptions.isEmpty();
    }

    /** True if a subscription has no cached nodes yet: just added, or never downloaded. */
    boolean anySubscriptionWithoutNodes() {
        for (Settings.Subscription s : subscriptions) {
            if (cachedLines(s).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /**
     * The saved nodes of the user first, then the cached nodes of all subscriptions, without duplicates:
     * a node the user added owns its server and port, even if a subscription lists it too, so it shows as
     * "Added by you" and sits at the top; otherwise the first subscription to list a node owns it.
     */
    List<Node> load() {
        Map<String, Node> all = new LinkedHashMap<>();
        Map<String, Integer> owner = new HashMap<>();
        for (Node n : ManualNodes.read(dir)) {
            if (all.putIfAbsent(n.host + ":" + n.port, n) == null) {
                owner.put(NodeManager.keyOf(n), ManualNodes.SOURCE);
            }
        }
        for (Settings.Subscription s : subscriptions) {
            for (String line : cachedLines(s)) {
                try {
                    Node n = NodeUri.parse(line);
                    if (hidden.contains(NodeManager.keyOf(n))) {
                        continue;
                    }
                    if (all.putIfAbsent(n.host + ":" + n.port, n) == null) {
                        owner.put(NodeManager.keyOf(n), s.slot);
                    }
                } catch (IllegalArgumentException e) {
                    // a bad line is skipped
                }
            }
        }
        sources = owner;
        sourceKinds = new java.util.HashSet<>(owner.values()).size();
        return new ArrayList<>(all.values());
    }

    private static volatile Map<String, Integer> sources = new HashMap<>();
    private static volatile int sourceKinds;

    /** The subscription slot (0-2) that supplied the node, or -1 if unknown. */
    static int sourceOf(Node n) {
        Integer slot = sources.get(NodeManager.keyOf(n));
        return slot == null ? -1 : slot;
    }

    /** How many different subscriptions supply a node in the current list. */
    static int sourceCount() {
        return sourceKinds;
    }

    /** When the slot's cache was last downloaded (wall-clock ms), or 0 if it has none or it belongs to another address. */
    static long updatedAt(File filesDir, Settings.Subscription s) {
        File f = new File(filesDir, "nodes_" + s.slot + ".txt");
        if (!f.isFile()) {
            return 0;
        }
        try (java.io.BufferedReader in = Files.newBufferedReader(f.toPath(), StandardCharsets.UTF_8)) {
            return (URL_MARK + s.url).equals(in.readLine()) ? f.lastModified() : 0;
        } catch (IOException e) {
            return 0;
        }
    }

    /** What the last download of a slot left behind, and the address it was for. */
    private static final class Attempt {
        final String url;
        final String error;     // null if the download worked
        final ImportSkips skips; // null if none was read

        Attempt(String url, String error, ImportSkips skips) {
            this.url = url;
            this.error = error;
            this.skips = skips;
        }
    }

    private static final java.util.Map<Integer, Attempt> ATTEMPTS = new java.util.concurrent.ConcurrentHashMap<>();

    /** Guards a slot's cache file and {@link #ATTEMPTS} against a change of the slot's address (see {@link #forgetSlot}). */
    private static final Object SLOT_LOCK = new Object();

    /** Why the subscription's last download failed (a short text without addresses), or null if it did not fail or was for another address. */
    static String lastError(Settings.Subscription s) {
        Attempt a = ATTEMPTS.get(s.slot);
        return a != null && a.url.equals(s.url) ? a.error : null;
    }

    /**
     * What the subscription's last download left out (unsupported protocols, refused Trojan nodes), or null.
     * The latest attempt of this run wins, even a failed one; else the counts saved with the cache.
     */
    static ImportSkips lastSkips(File filesDir, Settings.Subscription s) {
        Attempt latest = ATTEMPTS.get(s.slot);
        if (latest != null && latest.url.equals(s.url) && latest.skips != null) {
            return latest.skips;
        }
        File f = new File(filesDir, "nodes_" + s.slot + ".txt");
        if (!f.isFile()) {
            return null;
        }
        try (java.io.BufferedReader in = Files.newBufferedReader(f.toPath(), StandardCharsets.UTF_8)) {
            String header = in.readLine();
            String counts = in.readLine();
            if (header != null && header.equals(URL_MARK + s.url) && counts != null && counts.startsWith(SKIPS_MARK)) {
                return ImportSkips.decode(counts.substring(SKIPS_MARK.length()));
            }
        } catch (IOException e) {
            // unreadable file: no counts
        }
        return null;
    }

    /**
     * For a slot whose address was just changed or cleared in the settings: deletes the old cache (it holds the
     * old URL, often a token, and every node password) and forgets the outcome. Call it after the settings are
     * saved: a download still running for the old address then finds the address changed and drops its result.
     */
    static void forgetSlot(File filesDir, int slot) {
        synchronized (SLOT_LOCK) {
            new File(filesDir, "nodes_" + slot + ".txt").delete();
            new File(filesDir, "nodes_" + slot + ".tmp").delete();
            ATTEMPTS.remove(slot);
        }
    }

    private static String shorten(Exception e) {
        String text = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        text = text.replaceAll("(?i)https?://\\S+", "<address>").trim();
        return text.length() > 80 ? text.substring(0, 80) + "..." : text;
    }

    /** How many nodes the slot's cache holds (0 if it has none or it belongs to another address). */
    static int cachedCount(File filesDir, Settings.Subscription s) {
        File f = new File(filesDir, "nodes_" + s.slot + ".txt");
        if (!f.isFile()) {
            return 0;
        }
        int count = 0;
        try {
            List<String> lines = Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
            if (lines.isEmpty() || !lines.get(0).equals(URL_MARK + s.url)) {
                return 0;
            }
            for (String line : lines) {
                if (!line.trim().isEmpty() && !line.startsWith("#")) {
                    count++;
                }
            }
        } catch (IOException e) {
            return 0;
        }
        return count;
    }

    /** True if a subscription has no cache yet or its cache is older than its update interval. */
    boolean anyDue() {
        for (Settings.Subscription s : subscriptions) {
            if (isDue(s)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Downloads subscriptions, turns host names into IPs and saves each result as that slot's cache.
     * A subscription that fails keeps its old cache.
     *
     * @param onlyDue true to skip subscriptions that are not due yet
     * @throws IOException if every attempted subscription failed
     */
    synchronized void update(HttpsFetcher fetcher, NameResolver names, boolean onlyDue) throws IOException {
        IOException last = null;
        int attempted = 0;
        int ok = 0;
        for (Settings.Subscription s : subscriptions) {
            if (onlyDue && !isDue(s)) {
                continue;
            }
            attempted++;
            try {
                updateOne(s, fetcher, names);
                ok++;
            } catch (IOException e) {
                last = e;
            }
        }
        if (attempted > 0 && ok == 0) {
            throw last;
        }
    }

    /**
     * Downloads only the subscriptions that have no cached nodes (a new one), not the ones that are merely
     * old: the hourly update refreshes those through the node.
     *
     * @param retryFailed false to skip a subscription whose last download failed, so a dead address does not
     *                    slow every start; the first update through the node tries it again
     * @throws IOException if every attempted download failed
     */
    synchronized void updateMissing(HttpsFetcher fetcher, NameResolver names, boolean retryFailed) throws IOException {
        IOException last = null;
        int attempted = 0;
        int ok = 0;
        for (Settings.Subscription s : subscriptions) {
            if (!cachedLines(s).isEmpty() || (!retryFailed && lastError(s) != null)) {
                continue;
            }
            attempted++;
            try {
                updateOne(s, fetcher, names);
                ok++;
            } catch (IOException e) {
                last = e;
            }
        }
        if (attempted > 0 && ok == 0) {
            throw last;
        }
    }

    /**
     * Downloads one subscription now, whatever its interval. {@code s} need not be one of this store's
     * subscriptions: the cache file is chosen by {@code s.slot}, its {@code #url} line by {@code s.url}.
     * A failure keeps the old cache.
     *
     * @throws IOException if the download, the parsing or the name lookup failed, or no usable node came back
     */
    synchronized void updateOne(Settings.Subscription s, HttpsFetcher fetcher, NameResolver names) throws IOException {
        ImportSkips skips = null;
        try {
            SubscriptionParser.Result parsed = SubscriptionParser.parse(fetcher.get(s.url));
            skips = parsed.skips;
            List<Node> resolved = HostNameResolver.resolve(parsed.nodes, names);
            if (resolved.isEmpty()) {
                throw new IOException("subscription held no usable node");
            }
            synchronized (SLOT_LOCK) {
                // The address may have been changed or cleared while the download ran: its nodes (and the
                // token in its URL) must not come back.
                if (!isCurrent(s)) {
                    throw new IOException("subscription address changed during the download");
                }
                save(s, resolved, skips);
                record(s, null, skips);
            }
        } catch (IOException | IllegalArgumentException e) {
            synchronized (SLOT_LOCK) {
                if (isCurrent(s)) {
                    record(s, shorten(e), skips);
                }
            }
            throw e instanceof IOException ? (IOException) e : new IOException(e.getMessage());
        }
    }

    /** Lock {@link #SLOT_LOCK} held. True if the slot still has the address {@code s} was downloaded for. */
    private boolean isCurrent(Settings.Subscription s) {
        return s.url.equals(currentUrl.apply(s.slot));
    }

    /** Lock {@link #SLOT_LOCK} held. Remembers the outcome of a download; skips of an earlier attempt for the same address stay if this one has none. */
    private static void record(Settings.Subscription s, String error, ImportSkips skips) {
        Attempt before = ATTEMPTS.get(s.slot);
        if (skips == null && before != null && before.url.equals(s.url)) {
            skips = before.skips;
        }
        ATTEMPTS.put(s.slot, new Attempt(s.url, error, skips));
    }

    /** True if this store holds a subscription with the same slot and address. */
    boolean supplies(Settings.Subscription s) {
        for (Settings.Subscription m : subscriptions) {
            if (m.slot == s.slot && m.url.equals(s.url)) {
                return true;
            }
        }
        return false;
    }

    /** True if the last download of any of this store's subscriptions failed. */
    boolean anyFailed() {
        for (Settings.Subscription m : subscriptions) {
            if (lastError(m) != null) {
                return true;
            }
        }
        return false;
    }

    private boolean isDue(Settings.Subscription s) {
        File f = file(s);
        return cachedLines(s).isEmpty()
                || System.currentTimeMillis() - f.lastModified() > s.intervalHours * 3_600_000L;
    }

    private File file(Settings.Subscription s) {
        return new File(dir, "nodes_" + s.slot + ".txt");
    }

    private void save(Settings.Subscription s, List<Node> nodes, ImportSkips skips) throws IOException {
        StringBuilder text = new StringBuilder(URL_MARK).append(s.url).append('\n');
        text.append(SKIPS_MARK).append(skips.encode()).append('\n');
        for (Node n : nodes) {
            text.append(n.toUri()).append('\n');
        }
        File tmp = new File(dir, "nodes_" + s.slot + ".tmp");
        Files.write(tmp.toPath(), text.toString().getBytes(StandardCharsets.UTF_8));
        Files.move(tmp.toPath(), file(s).toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

    /** The node lines of the slot's cache, or none if there is no cache or it belongs to another URL. */
    private List<String> cachedLines(Settings.Subscription s) {
        List<String> out = new ArrayList<>();
        File f = file(s);
        if (!f.isFile()) {
            return out;
        }
        try {
            List<String> lines = Files.readAllLines(f.toPath(), StandardCharsets.UTF_8);
            if (lines.isEmpty() || !lines.get(0).equals(URL_MARK + s.url)) {
                return out;
            }
            for (String l : lines.subList(1, lines.size())) {
                if (!l.trim().isEmpty() && !l.startsWith("#")) {
                    out.add(l.trim());
                }
            }
        } catch (IOException e) {
            // unreadable file: treated as no cache
        }
        return out;
    }
}
