package com.bridge.filt3r;

import android.content.Context;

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
        if (!skips.unsupported().isEmpty()) {
            List<String> parts = new ArrayList<>();
            for (Map.Entry<String, Integer> e : skips.unsupported().entrySet()) {
                parts.add(context.getString(R.string.import_skip_protocol, protocolName(e.getKey()), e.getValue()));
            }
            out.append(context.getString(R.string.import_skip_unsupported, String.join(", ", parts)));
        }
        if (!skips.refused().isEmpty()) {
            List<String> parts = new ArrayList<>();
            for (Map.Entry<Reason, Integer> e : skips.refused().entrySet()) {
                parts.add(context.getString(countText(e.getKey()), e.getValue()));
            }
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append(context.getString(R.string.import_skip_trojan, String.join(", ", parts)));
        }
        if (!skips.refusedVless().isEmpty()) {
            List<String> parts = new ArrayList<>();
            for (Map.Entry<VlessRejectedException.Reason, Integer> e : skips.refusedVless().entrySet()) {
                parts.add(context.getString(countText(e.getKey()), e.getValue()));
            }
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append(context.getString(R.string.import_skip_vless, String.join(", ", parts)));
        }
        if (!skips.refusedVmess().isEmpty()) {
            List<String> parts = new ArrayList<>();
            for (Map.Entry<VmessRejectedException.Reason, Integer> e : skips.refusedVmess().entrySet()) {
                parts.add(context.getString(countText(e.getKey()), e.getValue()));
            }
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append(context.getString(R.string.import_skip_vmess, String.join(", ", parts)));
        }
        if (!skips.ignored().isEmpty()) {
            List<String> parts = new ArrayList<>();
            for (Map.Entry<ImportSkips.IgnoredOption, Integer> e : skips.ignored().entrySet()) {
                parts.add(context.getString(countText(e.getKey()), e.getValue()));
            }
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append(context.getString(R.string.import_skip_ignored, String.join(", ", parts)));
        }
        if (!skips.ignoredVmess().isEmpty()) {
            List<String> parts = new ArrayList<>();
            for (Map.Entry<ImportSkips.IgnoredOption, Integer> e : skips.ignoredVmess().entrySet()) {
                parts.add(context.getString(countText(e.getKey()), e.getValue()));
            }
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append(context.getString(R.string.import_skip_vmess_ignored, String.join(", ", parts)));
        }
        return out.toString();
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
            case NO_TLS -> R.string.import_skip_vless_no_tls;
            case OTHER_TRANSPORT -> R.string.import_skip_transport;
            case FLOW -> R.string.import_skip_vless_flow;
            case ENCRYPTION -> R.string.import_skip_vless_encryption;
            case EARLY_DATA -> R.string.import_skip_vless_early_data;
            case INSECURE_CERTIFICATE -> R.string.import_skip_insecure;
            case NO_SERVER_NAME -> R.string.import_skip_no_server_name;
            case HOST_NAME -> R.string.import_skip_host_name;
        };
    }

    /** The count phrase for a VMess entry left out of a subscription import, with the count as its argument. */
    private static int countText(VmessRejectedException.Reason reason) {
        return switch (reason) {
            case NO_TLS -> R.string.import_skip_vless_no_tls;
            case OTHER_TRANSPORT -> R.string.import_skip_transport;
            case ALTER_ID -> R.string.import_skip_vmess_alter_id;
            case CIPHER -> R.string.import_skip_vmess_cipher;
            case EARLY_DATA -> R.string.import_skip_vless_early_data;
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
