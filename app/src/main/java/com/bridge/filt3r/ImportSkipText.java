package com.bridge.filt3r;

import android.content.Context;

import com.bridge.filt3r.core.subscription.ImportSkips;
import com.bridge.filt3r.core.trojan.TrojanRejectedException.Reason;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** The skip counts of a subscription import as short lines: unsupported protocols by name, Trojan refusals by reason. */
final class ImportSkipText {

    private ImportSkipText() {
    }

    /** One line per kind of skip, or an empty string when nothing but unreadable entries was skipped. */
    static String describe(Context context, ImportSkips skips) {
        StringBuilder out = new StringBuilder();
        if (!skips.unsupported().isEmpty()) {
            List<String> parts = new ArrayList<>();
            for (Map.Entry<String, Integer> e : skips.unsupported().entrySet()) {
                parts.add(protocolName(e.getKey()) + " " + e.getValue());
            }
            out.append(context.getString(R.string.import_skip_unsupported, String.join(", ", parts)));
        }
        if (!skips.refused().isEmpty()) {
            List<String> parts = new ArrayList<>();
            for (Map.Entry<Reason, Integer> e : skips.refused().entrySet()) {
                parts.add(context.getString(reasonText(e.getKey()), e.getValue()));
            }
            if (out.length() > 0) {
                out.append('\n');
            }
            out.append(context.getString(R.string.import_skip_trojan, String.join(", ", parts)));
        }
        return out.toString();
    }

    private static int reasonText(Reason reason) {
        return switch (reason) {
            case INSECURE_CERTIFICATE -> R.string.import_skip_insecure;
            case NO_SERVER_NAME -> R.string.import_skip_no_server_name;
            case HOST_NAME -> R.string.import_skip_host_name;
            case OTHER_TRANSPORT -> R.string.import_skip_transport;
        };
    }

    /** "vless" becomes "VLESS"; protocol names are not translated. */
    private static String protocolName(String scheme) {
        return scheme.equals("vmess") ? "VMess" : scheme.toUpperCase(Locale.ROOT);
    }
}
