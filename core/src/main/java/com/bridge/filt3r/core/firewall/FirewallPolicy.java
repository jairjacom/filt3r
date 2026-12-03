package com.bridge.filt3r.core.firewall;

import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * The firewall's decision, kept free of Android so it can be tested on the JVM. One app rule per app (the boxes
 * the user ticked). While any rule exists a flow with no known owner is refused: an app must not slip past its
 * rule by closing its socket before the owner is looked up (ADR 0008, which replaces the "unknown owner passes"
 * part of ADR 0004 and 0006). With no rule saved nothing is refused. An unexpected error blocks. Apps that are
 * Exempt and have no box ticked never reach this class: they do not enter the tunnel.
 */
public final class FirewallPolicy {

    public static final String REASON_APP_RULE = "App rule";
    public static final String REASON_OWNER_UNKNOWN = "Owner unknown";
    public static final String REASON_DEVICE_LOCKED = "Device locked";
    public static final String REASON_ERROR = "Firewall error";

    /** What the phone is doing right now. Asked only when a rule needs the answer. */
    public interface Environment {
        boolean metered();

        boolean deviceLocked();
    }

    private final Environment environment;
    private volatile Map<String, AppRule> rules = Collections.emptyMap();
    private volatile Set<String> exemptKeys = Collections.emptySet();

    public FirewallPolicy(Environment environment) {
        this.environment = environment;
    }

    /** Replaces everything; no app is Exempt. {@code rules} may hold empty entries; they are dropped. */
    public void configure(Map<String, AppRule> rules) {
        configure(rules, Collections.emptyList());
    }

    /**
     * Replaces everything. {@code rules} may hold empty entries; they are dropped. {@code exemptGroups} are the
     * user ID groups (the packages that share one user ID) of the Exempt apps: Android leaves a whole user ID out
     * of the tunnel, so a flow of any package in such a group belongs to an Exempt app.
     */
    public void configure(Map<String, AppRule> rules, Collection<Set<String>> exemptGroups) {
        Map<String, AppRule> kept = new HashMap<>();
        for (Map.Entry<String, AppRule> e : rules.entrySet()) {
            if (!e.getValue().isEmpty()) {
                kept.put(e.getKey(), e.getValue());
            }
        }
        Set<String> exempt = new HashSet<>();
        for (Set<String> group : exemptGroups) {
            exempt.addAll(group);
        }
        this.rules = Collections.unmodifiableMap(kept);
        this.exemptKeys = Collections.unmodifiableSet(exempt);
    }

    /**
     * True when the flow belongs to an Exempt app (matched by user ID group). Such a flow only reaches the
     * firewall when it has a rule ticked (ADR 0006); when {@link #check} lets it through it is dialled directly.
     */
    public boolean isExempt(String appKey) {
        return appKey != null && exemptKeys.contains(appKey);
    }

    /**
     * The whole answer for a flow: refused by its own rule, else direct when it belongs to an Exempt app (it is
     * only here because it has a rule), else allowed through the node. A refusal always wins over direct.
     */
    public Verdict decide(String appKey) {
        String why = check(appKey);
        if (why != null) {
            return Verdict.refuse(why);
        }
        return isExempt(appKey) ? Verdict.DIRECT : Verdict.ALLOW;
    }

    /** True when a rule needs to know which app owns a flow; when false the owner lookup can be skipped. */
    public boolean needsOwner() {
        return !rules.isEmpty();
    }

    /**
     * @param appKey the app's key ({@code AppId.key()}); null when the owner is unknown or was not looked up.
     *               While a rule exists an unknown owner is refused; with no rule it passes (and the lookup is skipped).
     * @return the reason to refuse the flow (one of the REASON_ constants), or null to let it through
     */
    public String check(String appKey) {
        try {
            if (appKey == null) {
                return rules.isEmpty() ? null : REASON_OWNER_UNKNOWN;
            }
            AppRule rule = rules.get(appKey);
            if (rule == null) {
                return null;
            }
            if (rule.wifi() && rule.mobile()) {
                return REASON_APP_RULE; // blocked on every network: no need to ask which one this is
            }
            if ((rule.wifi() || rule.mobile()) && rule.blocks(environment.metered())) {
                return REASON_APP_RULE;
            }
            if (rule.locked() && environment.deviceLocked()) {
                return REASON_DEVICE_LOCKED;
            }
            return null;
        } catch (RuntimeException e) {
            return REASON_ERROR;
        }
    }

    /** One line per rule, "key=WIFI,LOCKED", ready for a string set in settings. Empty rules are not saved. */
    public static Set<String> encode(Map<String, AppRule> rules) {
        Set<String> out = new HashSet<>();
        for (Map.Entry<String, AppRule> e : rules.entrySet()) {
            if (!e.getValue().isEmpty()) {
                out.add(e.getKey() + "=" + e.getValue().encode());
            }
        }
        return out;
    }

    /** The inverse of {@link #encode}; also reads the lines the first firewall saved. Lines without a known rule are skipped. */
    public static Map<String, AppRule> decode(Set<String> lines) {
        Map<String, AppRule> out = new HashMap<>();
        for (String line : lines) {
            int eq = line.lastIndexOf('=');
            if (eq <= 0) {
                continue;
            }
            AppRule rule = AppRule.parse(line.substring(eq + 1));
            if (!rule.isEmpty()) {
                out.put(line.substring(0, eq), rule);
            }
        }
        return out;
    }
}
