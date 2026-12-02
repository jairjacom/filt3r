package com.bridge.filt3r.core.backup;

import com.bridge.filt3r.core.dnscrypt.ResolverStamp;
import com.bridge.filt3r.core.socks.FailureMode;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * What a checked backup would change that matters for safety, for the restore confirmation: the failure
 * mode, the resolver's real address from its stamp, the custom DNS answers, the exempt apps, the hosts of
 * the filter lists, and the protections the file turns off. Pure reading of the {@link BackupFormat.Backup};
 * nothing is applied.
 */
public final class BackupChanges {

    /** Key in {@link #turnedOff} (and in the "on now" set given to {@link #of}) for IP blocking. */
    public static final String IP_BLOCK = "ip_block";
    /** Same, for splitting the TLS hello. */
    public static final String FRAGMENT_HELLO = "fragment_hello";
    /** Same, for the built-in filter lists (turned off when the file switches none of them on). */
    public static final String ENABLED_LISTS = "enabled_lists";

    /** True when the file sets the failure mode to the one that lets traffic out directly (real IP exposed). */
    public final boolean failsOpen;
    /** True when the file sets the failure mode at all. */
    public final boolean setsFailureMode;
    /** Null when the file sets no resolver. */
    public final String resolverName;
    /** The address or host name inside the stamp, not the label; null when the file sets no resolver or the stamp cannot be read. */
    public final String resolverHost;
    /** The stamp the file sets; null when the file sets no resolver. */
    public final String resolverStamp;
    /** The custom answers, in the file's order. */
    public final List<BackupFormat.Answer> answers;
    /** Exempt package names, A to Z; null when the file does not carry the list. */
    public final List<String> exemptApps;
    /** Hosts of the custom filter-list addresses the file sets (each once); empty when it sets none. */
    public final List<String> filterHosts;
    /** Protections the file turns off that are on now: {@link #IP_BLOCK}, {@link #FRAGMENT_HELLO}, {@link #ENABLED_LISTS}. */
    public final List<String> turnedOff;

    private BackupChanges(boolean setsFailureMode, boolean failsOpen, String resolverName, String resolverHost,
                          String resolverStamp, List<BackupFormat.Answer> answers, List<String> exemptApps,
                          List<String> filterHosts, List<String> turnedOff) {
        this.setsFailureMode = setsFailureMode;
        this.failsOpen = failsOpen;
        this.resolverName = resolverName;
        this.resolverHost = resolverHost;
        this.resolverStamp = resolverStamp;
        this.answers = answers;
        this.exemptApps = exemptApps;
        this.filterHosts = filterHosts;
        this.turnedOff = turnedOff;
    }

    /**
     * @param onNow the protections that are on on this phone now, among {@link #IP_BLOCK}, {@link #FRAGMENT_HELLO}
     *              and {@link #ENABLED_LISTS}; only those can be "turned off" by the file
     */
    public static BackupChanges of(BackupFormat.Backup b, Set<String> onNow) {
        Object mode = b.settings.get("failure_mode");
        String stamp = (String) b.settings.get("resolver_stamp");
        String host = null;
        if (stamp != null) {
            try {
                host = ResolverStamp.parse(stamp).endpoint();
            } catch (IllegalArgumentException e) {
                host = null; // BackupFormat already checked it; shown as unknown rather than failing the dialog
            }
        }
        List<String> exempt = b.exemptApps == null ? null : new ArrayList<>(new TreeSet<>(b.exemptApps));
        Set<String> hosts = new LinkedHashSet<>();
        Object urls = b.settings.get("filter_url");
        if (urls instanceof String) {
            for (String u : ((String) urls).split("[;\\s]+")) {
                if (!u.isEmpty()) {
                    hosts.add(hostOf(u));
                }
            }
        }
        List<String> off = new ArrayList<>();
        if (Boolean.FALSE.equals(b.settings.get("ip_block")) && onNow.contains(IP_BLOCK)) {
            off.add(IP_BLOCK);
        }
        if (Boolean.FALSE.equals(b.settings.get("fragment_hello")) && onNow.contains(FRAGMENT_HELLO)) {
            off.add(FRAGMENT_HELLO);
        }
        Object lists = b.settings.get("enabled_lists");
        if (lists instanceof List && ((List<?>) lists).isEmpty() && onNow.contains(ENABLED_LISTS)) {
            off.add(ENABLED_LISTS);
        }
        return new BackupChanges(mode != null, FailureMode.FAIL_OPEN.name().equals(mode), 
                (String) b.settings.get("resolver_name"), host, stamp, new ArrayList<>(b.answers), exempt,
                new ArrayList<>(hosts), off);
    }

    /** The host of the address; when it cannot be read as a URI (the file allows odd characters), the text up to the first slash, so it is never left out. */
    private static String hostOf(String url) {
        try {
            String h = URI.create(url).getHost();
            if (h != null) {
                return h;
            }
        } catch (IllegalArgumentException e) {
            // fall through to the plain cut below
        }
        String rest = url.substring(url.indexOf("://") + 3);
        int slash = rest.indexOf('/');
        return slash < 0 ? rest : rest.substring(0, slash);
    }
}
