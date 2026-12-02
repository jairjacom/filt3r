package com.bridge.filt3r.core.backup;

import com.bridge.filt3r.core.dnscrypt.ResolverStamp;

import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * What a checked backup would change that matters for safety, for the restore confirmation: the failure
 * mode, the resolver's real address from its stamp, the custom DNS answers, the exempt apps, the hosts of
 * the filter lists, and the protections the file turns off. Pure reading of the {@link BackupFormat.Backup};
 * nothing is applied.
 */
public final class BackupChanges {

    /** Null when the file does not set the failure mode, else the mode that applies after the restore. */
    public final String failureMode;
    /** True when the file sets the failure mode to the one that lets traffic out directly (real IP exposed). */
    public final boolean failsOpen;
    /** Null when the file does not set a resolver. */
    public final String resolverName;
    /** The address or host name inside the stamp, not the label; null when the file sets no resolver. */
    public final String resolverHost;
    /** The stamp the file sets; null when the file sets no resolver. */
    public final String resolverStamp;
    /** "name -> address" for each custom answer. */
    public final List<String> answers;
    /** Exempt package names, A to Z; null when the file does not carry the list. */
    public final List<String> exemptApps;
    /** Hosts of the custom filter-list addresses the file sets (each once); empty when it sets none. */
    public final List<String> filterHosts;
    /** Keys of protections the file sets to off: {@code ip_block}, {@code fragment_hello}, {@code enabled_lists} (no list on). */
    public final List<String> turnedOff;

    private BackupChanges(String failureMode, boolean failsOpen, String resolverName, String resolverHost,
                          String resolverStamp, List<String> answers, List<String> exemptApps,
                          List<String> filterHosts, List<String> turnedOff) {
        this.failureMode = failureMode;
        this.failsOpen = failsOpen;
        this.resolverName = resolverName;
        this.resolverHost = resolverHost;
        this.resolverStamp = resolverStamp;
        this.answers = answers;
        this.exemptApps = exemptApps;
        this.filterHosts = filterHosts;
        this.turnedOff = turnedOff;
    }

    public static BackupChanges of(BackupFormat.Backup b) {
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
        List<String> answers = new ArrayList<>();
        for (BackupFormat.Answer a : b.answers) {
            answers.add(a.host + " -> " + a.ip);
        }
        List<String> exempt = null;
        if (b.exemptApps != null) {
            exempt = new ArrayList<>(new java.util.TreeSet<>(b.exemptApps));
        }
        Set<String> hosts = new LinkedHashSet<>();
        Object urls = b.settings.get("filter_url");
        if (urls instanceof String) {
            for (String u : ((String) urls).split("[;\\s]+")) {
                String h = hostOf(u);
                if (h != null) {
                    hosts.add(h);
                }
            }
        }
        List<String> off = new ArrayList<>();
        if (Boolean.FALSE.equals(b.settings.get("ip_block"))) {
            off.add("ip_block");
        }
        if (Boolean.FALSE.equals(b.settings.get("fragment_hello"))) {
            off.add("fragment_hello");
        }
        Object lists = b.settings.get("enabled_lists");
        if (lists instanceof List && ((List<?>) lists).isEmpty()) {
            off.add("enabled_lists");
        }
        return new BackupChanges(mode == null ? null : mode.toString(), "FAIL_OPEN".equals(mode),
                (String) b.settings.get("resolver_name"), host, stamp, answers, exempt,
                new ArrayList<>(hosts), off);
    }

    private static String hostOf(String url) {
        if (url.isEmpty()) {
            return null;
        }
        try {
            return URI.create(url).getHost();
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
