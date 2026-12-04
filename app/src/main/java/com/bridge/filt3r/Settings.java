package com.bridge.filt3r;

import android.content.Context;
import android.content.SharedPreferences;

import com.bridge.filt3r.core.backup.BackupKeys;
import com.bridge.filt3r.core.firewall.AppRule;
import com.bridge.filt3r.core.firewall.FirewallPolicy;
import com.bridge.filt3r.core.socks.FailureMode;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.Set;

/**
 * Every user setting, in one private preferences file. The Settings screen reads and writes
 * through this class; the service reads it when the tunnel starts, so a change applies after
 * the next (re)start.
 */
final class Settings {

    static final int MAX_SUBSCRIPTIONS = 3;
    static final int DEFAULT_INTERVAL_HOURS = 24;

    /**
     * The built-in resolver: dnscry.pt in Norway, "no query logs, no intentional filtering". It also
     * serves as the resolver that tests nodes, so a bad user choice cannot make every node look dead.
     */
    static final String DEFAULT_RESOLVER_NAME = "dnscry.pt (default)";
    static final String DEFAULT_RESOLVER_STAMP =
            "sdns://AQcAAAAAAAAADjE5OC4xNDAuMTQxLjQ2IFqbafOxgXuKwOgYxQ6XUqHWkMUt_5LI2nDkdVFU5hm7GTIuZG5zY3J5cHQtY2VydC5kbnNjcnkucHQ";

    /**
     * The same dnscry.pt resolver (same provider key and name) at its IPv6 address. Reaching it
     * through a node proves the node has IPv6 egress.
     */
    static final String DEFAULT_RESOLVER_STAMP_V6 =
            "sdns://AQcAAAAAAAAAFlsyYTAzOjk0ZTM6MjIyYjo6MTAzMl0gWptp87GBe4rA6BjFDpdSodaQxS3_ksjacOR1UVTmGbsZMi5kbnNjcnlwdC1jZXJ0LmRuc2NyeS5wdA";

    /** One subscription slot. Intervals are whole hours, at least 1. */
    static final class Subscription {
        final int slot;
        final String url;
        final int intervalHours;
        /** False when the user switched this subscription off: it keeps its URL but supplies no nodes. */
        final boolean enabled;

        Subscription(int slot, String url, int intervalHours, boolean enabled) {
            this.slot = slot;
            this.url = url;
            this.intervalHours = intervalHours;
            this.enabled = enabled;
        }
    }

    private static final String FILE = "filt3r";
    private static final String KEY_FAILURE_MODE = "failure_mode";
    private static final String KEY_QUERY_LOG = "query_log";
    private static final String KEY_RESTART_AFTER_BOOT = "restart_after_boot";
    private static final String KEY_WANTS_RUNNING = "wants_running";
    private static final String KEY_NODE_HISTORY = "node_history";
    private static final String KEY_EXEMPT_APPS = "exempt_apps";
    private static final String KEY_APP_RULES = "app_rules";
    private static final String KEY_RESOLVER_NAME = "resolver_name";
    private static final String KEY_RESOLVER_STAMP = "resolver_stamp";
    private static final String KEY_PINNED_NODE = "pinned_node";
    private static final String KEY_HIDDEN_NODES = "hidden_nodes";
    private static final String KEY_NODE_SORT_SPEED = "node_sort_speed";
    private static final String KEY_FILTER_URL = "filter_url";
    private static final String KEY_ENABLED_LISTS = "enabled_lists";
    private static final String KEY_IP_BLOCK = "ip_block";
    private static final String KEY_TEST_CHEAP = "test_only_cheap";
    private static final String KEY_SWITCH_FASTER = "switch_faster";
    private static final String KEY_BYPASS_LAN = "bypass_lan";
    private static final String KEY_FRAGMENT_HELLO = "fragment_hello";
    private static final String KEY_ALLOW_AUTOMATION = "allow_automation";
    private static final String KEY_LIST_DAYS = "list_refresh_days";
    private static final String KEY_TOOLBAR_PINNED = "toolbar_pinned";
    private static final String KEY_TOOLBAR_STYLE = "toolbar_style";
    private static final String KEY_THEME_MODE = "theme_mode";
    private static final String KEY_PURE_BLACK = "pure_black";
    private static final String KEY_COLOR_SCHEME = "color_scheme";
    private static final String KEY_SEED_COLOR = "seed_color";

    private final SharedPreferences prefs;

    Settings(Context context) {
        this.prefs = context.getApplicationContext().getSharedPreferences(FILE, Context.MODE_PRIVATE);
    }

    private static String urlKey(int slot) {
        return "sub_url_" + slot;
    }

    /** Subscription slots that have a URL (switched on or off), in slot order. */
    List<Subscription> subscriptions() {
        List<Subscription> out = new ArrayList<>();
        for (int i = 0; i < MAX_SUBSCRIPTIONS; i++) {
            String url = prefs.getString(urlKey(i), "").trim();
            if (!url.isEmpty()) {
                out.add(new Subscription(i, url,
                        Math.max(1, prefs.getInt("sub_hours_" + i, DEFAULT_INTERVAL_HOURS)),
                        prefs.getBoolean("sub_on_" + i, true)));
            }
        }
        return out;
    }

    /** The slot's address right now, "" if it has none. */
    String subscriptionUrl(int slot) {
        return prefs.getString(urlKey(slot), "").trim();
    }

    /** The subscriptions that supply nodes: those with a URL that are switched on. */
    List<Subscription> activeSubscriptions() {
        List<Subscription> out = new ArrayList<>();
        for (Subscription s : subscriptions()) {
            if (s.enabled) {
                out.add(s);
            }
        }
        return out;
    }

    void setSubscriptionEnabled(int slot, boolean on) {
        if (slot < 0 || slot >= MAX_SUBSCRIPTIONS) {
            throw new IllegalArgumentException("slot out of range");
        }
        prefs.edit().putBoolean("sub_on_" + slot, on).apply();
    }

    /** An empty URL clears the slot. */
    void setSubscription(int slot, String url, int intervalHours) {
        if (slot < 0 || slot >= MAX_SUBSCRIPTIONS) {
            throw new IllegalArgumentException("slot out of range");
        }
        prefs.edit()
                .putString(urlKey(slot), url.trim())
                .putInt("sub_hours_" + slot, Math.max(1, intervalHours))
                .apply();
    }

    /** The chosen resolver's display name. Applies at the next (re)start. */
    String resolverName() {
        return prefs.getString(KEY_RESOLVER_NAME, DEFAULT_RESOLVER_NAME);
    }

    /** The chosen resolver's sdns:// stamp; the built-in default if none was chosen. */
    String resolverStamp() {
        return prefs.getString(KEY_RESOLVER_STAMP, DEFAULT_RESOLVER_STAMP);
    }

    void setResolver(String name, String stamp) {
        prefs.edit().putString(KEY_RESOLVER_NAME, name).putString(KEY_RESOLVER_STAMP, stamp).apply();
    }

    FailureMode failureMode() {
        try {
            return FailureMode.valueOf(prefs.getString(KEY_FAILURE_MODE, FailureMode.FAIL_CLOSED.name()));
        } catch (IllegalArgumentException e) {
            return FailureMode.FAIL_CLOSED; // unknown value: take the safe default
        }
    }

    void setFailureMode(FailureMode mode) {
        prefs.edit().putString(KEY_FAILURE_MODE, mode.name()).apply();
    }

    boolean queryLogEnabled() {
        return prefs.getBoolean(KEY_QUERY_LOG, false); // off until the user turns it on: queried names are not recorded by default
    }

    void setQueryLogEnabled(boolean on) {
        prefs.edit().putBoolean(KEY_QUERY_LOG, on).apply();
    }

    /** True to keep which node carried traffic and when, for 7 days. Off until the user turns it on. */
    boolean historyEnabled() {
        return prefs.getBoolean(KEY_NODE_HISTORY, false);
    }

    void setHistoryEnabled(boolean on) {
        prefs.edit().putBoolean(KEY_NODE_HISTORY, on).apply();
    }

    /**
     * True to start the VPN again after the phone restarts, when it was running before. Off until the user turns it on.
     * Not part of settings backups: a restored backup must not make a new phone connect by itself.
     */
    boolean restartAfterBoot() {
        return prefs.getBoolean(KEY_RESTART_AFTER_BOOT, false);
    }

    void setRestartAfterBoot(boolean on) {
        prefs.edit().putBoolean(KEY_RESTART_AFTER_BOOT, on).apply();
    }

    /**
     * True from a connect until the user disconnects (Stop, the notification, the tile, the widget) or another VPN app
     * takes over. A reboot, a crash or Android ending the app leaves it set, so it means "the VPN was meant to be on".
     * Not part of settings backups.
     */
    boolean wantsRunning() {
        return prefs.getBoolean(KEY_WANTS_RUNNING, false);
    }

    void setWantsRunning(boolean on) {
        prefs.edit().putBoolean(KEY_WANTS_RUNNING, on).apply();
    }

    /** Key of the pinned node (see NodeManager.keyOf), or null. Applies once that node has answered a test. */
    String pinnedNode() {
        return prefs.getString(KEY_PINNED_NODE, null);
    }

    void setPinnedNode(String key) {
        prefs.edit().putString(KEY_PINNED_NODE, key).apply();
    }

    /** Keys (see NodeManager.keyOf) of the nodes the user hid: they are left out of the list and never used. Applies at the next start. */
    Set<String> hiddenNodes() {
        return new HashSet<>(prefs.getStringSet(KEY_HIDDEN_NODES, new HashSet<>()));
    }

    void setHiddenNodes(Set<String> keys) {
        prefs.edit().putStringSet(KEY_HIDDEN_NODES, new HashSet<>(keys)).apply();
    }

    /** True to sort the Nodes panel by measured speed instead of latency. */
    boolean nodeSortBySpeed() {
        return prefs.getBoolean(KEY_NODE_SORT_SPEED, false);
    }

    void setNodeSortBySpeed(boolean bySpeed) {
        prefs.edit().putBoolean(KEY_NODE_SORT_SPEED, bySpeed).apply();
    }

    /** Package names that bypass the tunnel (they use the real IP and the real DNS). */
    Set<String> exemptApps() {
        return new HashSet<>(prefs.getStringSet(KEY_EXEMPT_APPS, new HashSet<>()));
    }

    void setExemptApps(Set<String> packages) {
        prefs.edit().putStringSet(KEY_EXEMPT_APPS, new HashSet<>(packages)).apply();
    }

    /** The firewall's app rules by app key; an app with none is allowed. */
    Map<String, AppRule> appRules() {
        return FirewallPolicy.decode(prefs.getStringSet(KEY_APP_RULES, new HashSet<>()));
    }

    /** Sets one rule for every key (the apps that share a user ID) in one edit; an empty rule removes the saved rule. */
    void setAppRules(Set<String> appKeys, AppRule rule) {
        Map<String, AppRule> rules = appRules();
        for (String key : appKeys) {
            if (rule.isEmpty()) {
                rules.remove(key);
            } else {
                rules.put(key, rule);
            }
        }
        saveAppRules(rules);
    }

    /** Replaces every saved app rule (the universal toggles change many at once); empty rules are not saved. */
    void saveAppRules(Map<String, AppRule> rules) {
        prefs.edit().putStringSet(KEY_APP_RULES, FirewallPolicy.encode(rules)).apply();
    }

    /**
     * The user's filter-list URL(s), "; "-separated, or "" to use the lists configured in
     * dnsfilter.conf. Applies at the next (re)start.
     */
    String filterListUrl() {
        return prefs.getString(KEY_FILTER_URL, "");
    }

    /** @param urls already checked with {@link #normalizeFilterUrls}; "" clears */
    void setFilterListUrl(String urls) {
        prefs.edit().putString(KEY_FILTER_URL, urls).apply();
    }

    /**
     * Ids of the downloadable block lists the user switched on, or null if they never chose: then
     * the defaults in dnsfilter.conf apply. Custom filter-list URLs are used in addition to these.
     * Applies at the next (re)start.
     */
    Set<String> enabledFilterLists() {
        Set<String> ids = prefs.getStringSet(KEY_ENABLED_LISTS, null);
        return ids == null ? null : new HashSet<>(ids);
    }

    void setEnabledFilterLists(Set<String> ids) {
        prefs.edit().putStringSet(KEY_ENABLED_LISTS, new HashSet<>(ids)).apply();
    }

    /** True to also block connections to the IP addresses on the Hagezi TIF list. Off by default. */
    boolean ipBlockEnabled() {
        return prefs.getBoolean(KEY_IP_BLOCK, false);
    }

    void setIpBlockEnabled(boolean on) {
        prefs.edit().putBoolean(KEY_IP_BLOCK, on).apply();
    }

    /** True to run the hourly node tests only on an unmetered network or while charging. Off by default. */
    boolean testOnlyWhenCheap() {
        return prefs.getBoolean(KEY_TEST_CHEAP, false);
    }

    void setTestOnlyWhenCheap(boolean on) {
        prefs.edit().putBoolean(KEY_TEST_CHEAP, on).apply();
    }

    /** True to keep traffic to the local network out of the tunnel. On by default. */
    boolean bypassLan() {
        return prefs.getBoolean(KEY_BYPASS_LAN, true);
    }

    void setBypassLan(boolean on) {
        prefs.edit().putBoolean(KEY_BYPASS_LAN, on).apply();
    }

    /** True to also move to a much faster node after the hourly test. Off by default. */
    boolean switchToFaster() {
        return prefs.getBoolean(KEY_SWITCH_FASTER, false);
    }

    void setSwitchToFaster(boolean on) {
        prefs.edit().putBoolean(KEY_SWITCH_FASTER, on).apply();
    }

    /** True to split the TLS hello of direct TLS connections (node connects, first downloads). Off by default; read at each new connection. */
    boolean fragmentHello() {
        return prefs.getBoolean(KEY_FRAGMENT_HELLO, false);
    }

    void setFragmentHello(boolean on) {
        prefs.edit().putBoolean(KEY_FRAGMENT_HELLO, on).apply();
    }

    /** True to let automation apps connect and disconnect when they send the automation key. Off by default; not part of backups. */
    boolean allowAutomation() {
        return prefs.getBoolean(KEY_ALLOW_AUTOMATION, false);
    }

    void setAllowAutomation(boolean on) {
        prefs.edit().putBoolean(KEY_ALLOW_AUTOMATION, on).apply();
    }

    /** Days between updates of the block lists and the IP blocklist. Applies at the next (re)start. */
    int listRefreshDays() {
        return Math.min(Math.max(prefs.getInt(KEY_LIST_DAYS, 7), 1), 30);
    }

    void setListRefreshDays(int days) {
        prefs.edit().putInt(KEY_LIST_DAYS, days).apply();
    }

    /**
     * Splits on whitespace, commas and semicolons, requires https, and joins with "; ".
     *
     * @throws IllegalArgumentException naming the first bad entry
     */
    static String normalizeFilterUrls(Context context, String text) {
        StringBuilder out = new StringBuilder();
        for (String url : text.trim().split("[\\s,;]+")) {
            if (url.isEmpty()) {
                continue;
            }
            if (!url.regionMatches(true, 0, "https://", 0, 8) || url.length() == 8) {
                throw new IllegalArgumentException(context.getString(R.string.settings_filter_url_https_only, url));
            }
            if (out.length() > 0) {
                out.append("; ");
            }
            out.append(url);
        }
        return out.toString();
    }

    /**
     * A subscription address: empty (clears the slot) or one complete https:// address with a host
     * and no spaces. Returns it trimmed.
     *
     * @throws IllegalArgumentException with a message for the field
     */
    static String normalizeSubscriptionUrl(Context context, String text) {
        String url = text.trim();
        if (url.isEmpty()) {
            return url;
        }
        boolean https = url.regionMatches(true, 0, "https://", 0, 8);
        int end = url.length();
        for (int i = 8; https && i < url.length(); i++) {
            char c = url.charAt(i);
            if (c == '/' || c == '?' || c == '#') {
                end = i;
                break;
            }
        }
        String host = https ? url.substring(8, end) : "";
        boolean spaces = false;
        for (int i = 0; i < url.length(); i++) {
            if (Character.isWhitespace(url.charAt(i))) {
                spaces = true;
            }
        }
        if (!https || host.isEmpty() || host.startsWith(".") || spaces) {
            throw new IllegalArgumentException(context.getString(R.string.settings_subscription_url_invalid));
        }
        return url;
    }

    /** True to keep the floating toolbar always visible instead of hiding when idle. */
    boolean toolbarPinned() {
        return prefs.getBoolean(KEY_TOOLBAR_PINNED, false);
    }

    void setToolbarPinned(boolean pinned) {
        prefs.edit().putBoolean(KEY_TOOLBAR_PINNED, pinned).apply();
    }

    static final String TOOLBAR_FLOATING = "floating";
    static final String TOOLBAR_DOCKED = "docked";

    /** TOOLBAR_FLOATING (a pill that can hide) or TOOLBAR_DOCKED (always shown, swipe between sections). */
    String toolbarStyle() {
        return TOOLBAR_DOCKED.equals(prefs.getString(KEY_TOOLBAR_STYLE, TOOLBAR_FLOATING))
                ? TOOLBAR_DOCKED : TOOLBAR_FLOATING;
    }

    void setToolbarStyle(String style) {
        prefs.edit().putString(KEY_TOOLBAR_STYLE, style).apply();
    }

    static final String SCHEME_DEFAULT = "default";
    static final String SCHEME_STANDARD = "standard";
    static final String SCHEME_VIBRANT = "vibrant";
    static final String SCHEME_EXPRESSIVE = "expressive";
    static final String SCHEME_DYNAMIC = "dynamic";
    static final int DEFAULT_SEED = 0xFFE5383B;

    /** android.app.UiModeManager night mode: 0 follow the system, 1 light, 2 dark. */
    int themeMode() {
        return prefs.getInt(KEY_THEME_MODE, 0);
    }

    void setThemeMode(int mode) {
        prefs.edit().putInt(KEY_THEME_MODE, mode).apply();
    }

    /** True for a pure black (#000000) canvas in the dark theme. */
    boolean pureBlack() {
        return prefs.getBoolean(KEY_PURE_BLACK, false);
    }

    void setPureBlack(boolean on) {
        prefs.edit().putBoolean(KEY_PURE_BLACK, on).apply();
    }

    /** One of the SCHEME_ constants. SCHEME_DEFAULT is the fixed filt3r palette. */
    String colorScheme() {
        return prefs.getString(KEY_COLOR_SCHEME, SCHEME_DEFAULT);
    }

    void setColorScheme(String scheme) {
        prefs.edit().putString(KEY_COLOR_SCHEME, scheme).apply();
    }

    /** The colour the generated palette starts from (opaque ARGB). */
    int seedColor() {
        return prefs.getInt(KEY_SEED_COLOR, DEFAULT_SEED);
    }

    void setSeedColor(int argb) {
        prefs.edit().putInt(KEY_SEED_COLOR, argb | 0xFF000000).apply();
    }

    private static final String KEY_EFFECTS_LEVEL = "effects_level";
    private static final String KEY_EFFECT_PREFIX = BackupKeys.EFFECT_PREFIX;

    /** An Effects level constant (Minimal, Standard, Full or Custom). The default is Standard. */
    int effectsLevel() {
        int level = prefs.getInt(KEY_EFFECTS_LEVEL, Effects.STANDARD);
        return level >= Effects.MINIMAL && level <= Effects.CUSTOM ? level : Effects.STANDARD;
    }

    void setEffectsLevel(int level) {
        prefs.edit().putInt(KEY_EFFECTS_LEVEL, level).apply();
    }

    /** One effect's own switch, used only while the level is Custom. */
    boolean effectCustom(String key, boolean fallback) {
        return prefs.getBoolean(KEY_EFFECT_PREFIX + key, fallback);
    }

    void setEffectCustom(String key, boolean on) {
        prefs.edit().putBoolean(KEY_EFFECT_PREFIX + key, on).apply();
    }

    int transitionStyle() {
        int style = prefs.getInt("transition_style", Effects.STYLE_SLIDE);
        return style >= Effects.STYLE_SLIDE && style <= Effects.STYLE_POP ? style : Effects.STYLE_SLIDE;
    }

    void setTransitionStyle(int style) {
        prefs.edit().putInt("transition_style", style).apply();
    }

    /** Every backed-up preference that has been set, as String, Boolean, Integer or sorted List of String. */
    @SuppressWarnings("unchecked")
    Map<String, Object> backupValues() {
        Map<String, Object> out = new TreeMap<>();
        for (Map.Entry<String, ?> e : prefs.getAll().entrySet()) {
            String key = e.getKey();
            if (!BackupKeys.carries(key)) {
                continue;
            }
            Object v = e.getValue();
            if (v instanceof Set) {
                List<String> list = new ArrayList<>((Set<String>) v);
                Collections.sort(list);
                out.put(key, list);
            } else if (v instanceof String || v instanceof Boolean || v instanceof Integer) {
                out.put(key, v);
            }
        }
        return out;
    }

    /** Writes values that BackupFormat has already checked; keys not in the map stay as they are. */
    @SuppressWarnings("unchecked")
    void restoreValues(Map<String, Object> values) {
        SharedPreferences.Editor edit = prefs.edit();
        for (Map.Entry<String, Object> e : values.entrySet()) {
            String key = e.getKey();
            if (!BackupKeys.carries(key)) {
                continue;
            }
            Object v = e.getValue();
            if (v instanceof String) {
                edit.putString(key, (String) v);
            } else if (v instanceof Boolean) {
                edit.putBoolean(key, (Boolean) v);
            } else if (v instanceof Integer) {
                edit.putInt(key, (Integer) v);
            } else if (v instanceof List) {
                edit.putStringSet(key, new HashSet<>((List<String>) v));
            }
        }
        edit.apply();
    }
}
