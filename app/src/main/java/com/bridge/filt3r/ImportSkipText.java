package com.bridge.filt3r;

import android.content.Context;

import com.bridge.filt3r.core.nodes.MalformedLinkException;
import com.bridge.filt3r.core.nodes.NodeRejectedException;
import com.bridge.filt3r.core.subscription.ImportSkips;
import com.bridge.filt3r.core.trojan.TrojanRejectedException.Reason;
import com.bridge.filt3r.core.vless.VlessRejectedException;
import com.bridge.filt3r.core.vmess.VmessRejectedException;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The words for what an import left out or ignored: the skip counts of a subscription as short lines
 * (unsupported protocols by name, Trojan, VLESS and VMess refusals by reason, ignored VLESS and VMess options), and
 * the sentence for one refused Trojan, VLESS or VMess link.
 */
public final class ImportSkipText {

    private ImportSkipText() {
    }

    /** One line per kind of skip or ignored option, or an empty string when there is nothing to say (unreadable entries are not named). */
    static String describe(Context context, ImportSkips skips) {
        StringBuilder out = new StringBuilder();
        List<String> parts = new ArrayList<>();
        for (Map.Entry<String, Integer> e : skips.unsupported().entrySet()) {
            parts.add(context.getString(R.string.import_skip_protocol, protocolName(e.getKey()), e.getValue()));
        }
        appendLine(context, out, R.string.import_skip_unsupported, parts);
        for (Map.Entry<Reason, Integer> e : skips.refused().entrySet()) {
            parts.add(context.getString(countText(e.getKey()), e.getValue()));
        }
        appendLine(context, out, R.string.import_skip_trojan, parts);
        for (Map.Entry<VlessRejectedException.Reason, Integer> e : skips.refusedVless().entrySet()) {
            parts.add(context.getString(countText(e.getKey()), e.getValue()));
        }
        appendLine(context, out, R.string.import_skip_vless, parts);
        for (Map.Entry<VmessRejectedException.Reason, Integer> e : skips.refusedVmess().entrySet()) {
            parts.add(context.getString(countText(e.getKey()), e.getValue()));
        }
        appendLine(context, out, R.string.import_skip_vmess, parts);
        for (Map.Entry<ImportSkips.IgnoredOption, Integer> e : skips.ignored().entrySet()) {
            parts.add(context.getString(countText(e.getKey()), e.getValue()));
        }
        appendLine(context, out, R.string.import_skip_ignored, parts);
        for (Map.Entry<ImportSkips.IgnoredOption, Integer> e : skips.ignoredVmess().entrySet()) {
            parts.add(context.getString(countText(e.getKey()), e.getValue()));
        }
        appendLine(context, out, R.string.import_skip_vmess_ignored, parts);
        return out.toString();
    }

    /** Adds one line "header: part, part" and empties {@code parts}; adds nothing when there are no parts. */
    private static void appendLine(Context context, StringBuilder out, int header, List<String> parts) {
        if (parts.isEmpty()) {
            return;
        }
        if (out.length() > 0) {
            out.append('\n');
        }
        out.append(context.getString(header, String.join(", ", parts)));
        parts.clear();
    }

    /** The sentence shown when the user tries to add one link that cannot be added, whatever the reason's kind. */
    public static int refusal(NodeRejectedException e) {
        Enum<?> reason = e.reason();
        if (reason instanceof Reason trojan) {
            return refusal(trojan);
        }
        if (reason instanceof VlessRejectedException.Reason vless) {
            return refusal(vless);
        }
        if (reason instanceof VmessRejectedException.Reason vmess) {
            return refusal(vmess);
        }
        return refusal((MalformedLinkException.Reason) reason);
    }

    /** The sentence shown when the user tries to add one link that cannot be read. */
    private static int refusal(MalformedLinkException.Reason reason) {
        return switch (reason) {
            case NOT_A_LINK -> R.string.nodes_add_bad_not_a_link;
            case TOO_LONG -> R.string.nodes_add_bad_too_long;
            case MISSING_CREDENTIAL -> R.string.nodes_add_bad_missing_credential;
            case BAD_CREDENTIAL -> R.string.nodes_add_bad_credential;
            case BAD_ADDRESS -> R.string.nodes_add_bad_address;
            case BAD_ENCODING -> R.string.nodes_add_bad_encoding;
            case BAD_WEBSOCKET -> R.string.nodes_add_bad_websocket;
            case PLUGIN -> R.string.nodes_add_bad_plugin;
            case UNSUPPORTED_METHOD -> R.string.nodes_add_bad_method;
        };
    }

    /** The sentence shown when the user tries to add one Trojan link that fails the rules. */
    public static int refusal(Reason reason) {
        return switch (reason) {
            case INSECURE_CERTIFICATE -> R.string.nodes_add_trojan_insecure;
            case NO_SERVER_NAME -> R.string.nodes_add_trojan_no_server_name;
            case HOST_NAME -> R.string.nodes_add_trojan_host_name;
            case OTHER_TRANSPORT -> R.string.nodes_add_trojan_transport;
        };
    }

    /** The sentence shown when the user tries to add one VLESS link that fails the rules. */
    public static int refusal(VlessRejectedException.Reason reason) {
        return switch (reason) {
            case NO_TLS -> R.string.nodes_add_vless_no_tls;
            case OTHER_TRANSPORT -> R.string.nodes_add_vless_transport;
            case FLOW -> R.string.nodes_add_vless_flow;
            case ENCRYPTION -> R.string.nodes_add_vless_encryption;
            case EARLY_DATA -> R.string.nodes_add_vless_early_data;
            case INSECURE_CERTIFICATE -> R.string.nodes_add_vless_insecure;
            case NO_SERVER_NAME -> R.string.nodes_add_vless_no_server_name;
            case HOST_NAME -> R.string.nodes_add_vless_host_name;
        };
    }

    /** The sentence shown when the user tries to add one VMess link that fails the rules. */
    public static int refusal(VmessRejectedException.Reason reason) {
        return switch (reason) {
            case NO_TLS -> R.string.nodes_add_vmess_no_tls;
            case OTHER_TRANSPORT -> R.string.nodes_add_vmess_transport;
            case ALTER_ID -> R.string.nodes_add_vmess_alter_id;
            case CIPHER -> R.string.nodes_add_vmess_cipher;
            case EARLY_DATA -> R.string.nodes_add_vmess_early_data;
            case INSECURE_CERTIFICATE -> R.string.nodes_add_vmess_insecure;
            case NO_SERVER_NAME -> R.string.nodes_add_vmess_no_server_name;
            case HOST_NAME -> R.string.nodes_add_vmess_host_name;
        };
    }

    /** The count phrase for a subscription import, with the count as its argument. */
    private static int countText(Reason reason) {
        return switch (reason) {
            case INSECURE_CERTIFICATE -> R.string.import_skip_insecure;
            case NO_SERVER_NAME -> R.string.import_skip_no_server_name;
            case HOST_NAME -> R.string.import_skip_host_name;
            case OTHER_TRANSPORT -> R.string.import_skip_transport;
        };
    }

    /** The count phrase for a VLESS entry left out of a subscription import, with the count as its argument. */
    private static int countText(VlessRejectedException.Reason reason) {
        return switch (reason) {
            case NO_TLS -> R.string.import_skip_no_tls;
            case OTHER_TRANSPORT -> R.string.import_skip_transport;
            case FLOW -> R.string.import_skip_vless_flow;
            case ENCRYPTION -> R.string.import_skip_vless_encryption;
            case EARLY_DATA -> R.string.import_skip_early_data;
            case INSECURE_CERTIFICATE -> R.string.import_skip_insecure;
            case NO_SERVER_NAME -> R.string.import_skip_no_server_name;
            case HOST_NAME -> R.string.import_skip_host_name;
        };
    }

    /** The count phrase for a VMess entry left out of a subscription import, with the count as its argument. */
    private static int countText(VmessRejectedException.Reason reason) {
        return switch (reason) {
            case NO_TLS -> R.string.import_skip_no_tls;
            case OTHER_TRANSPORT -> R.string.import_skip_transport;
            case ALTER_ID -> R.string.import_skip_vmess_alter_id;
            case CIPHER -> R.string.import_skip_vmess_cipher;
            case EARLY_DATA -> R.string.import_skip_early_data;
            case INSECURE_CERTIFICATE -> R.string.import_skip_insecure;
            case NO_SERVER_NAME -> R.string.import_skip_no_server_name;
            case HOST_NAME -> R.string.import_skip_host_name;
        };
    }

    private static int countText(ImportSkips.IgnoredOption option) {
        return switch (option) {
            case FINGERPRINT -> R.string.import_skip_fingerprint;
            case ALPN -> R.string.import_skip_alpn;
        };
    }

    /** "hysteria2" becomes "HYSTERIA2"; protocol names are not translated. */
    private static String protocolName(String scheme) {
        return scheme.toUpperCase(Locale.ROOT);
    }
}
