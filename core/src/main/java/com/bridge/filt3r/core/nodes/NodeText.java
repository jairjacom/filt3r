package com.bridge.filt3r.core.nodes;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;

/** The link text rules every node protocol shares: {@code host:port}, percent-encoding. */
public final class NodeText {

    /** A server's host (without IPv6 brackets) and port. */
    public record HostPort(String host, int port) {
    }

    private NodeText() {
    }

    /**
     * Splits {@code host:port} or {@code [ipv6]:port}.
     *
     * @throws IllegalArgumentException if the text has no host, or the port is missing or not 1..65535
     */
    public static HostPort parseHostPort(String text) {
        String host;
        String portText;
        if (text.startsWith("[")) {
            int end = text.indexOf(']');
            if (end < 0 || text.length() < end + 3 || text.charAt(end + 1) != ':') {
                throw new IllegalArgumentException("bad host:port");
            }
            host = text.substring(1, end);
            portText = text.substring(end + 2);
        } else {
            int colon = text.lastIndexOf(':');
            if (colon <= 0) {
                throw new IllegalArgumentException("bad host:port");
            }
            host = text.substring(0, colon);
            portText = text.substring(colon + 1);
        }
        int port;
        try {
            port = Integer.parseInt(portText);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("bad port");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("bad port");
        }
        return new HostPort(host, port);
    }

    /** The host as it appears in a link: an IPv6 literal gets its brackets back. */
    public static String linkHost(String host) {
        return host.contains(":") ? "[" + host + "]" : host;
    }

    /** Percent-decoding where a {@code +} stays a plus (links are not form data). */
    public static String decodeUrl(String text) {
        return URLDecoder.decode(text.replace("+", "%2B"), StandardCharsets.UTF_8);
    }

    /** The reverse of {@link #decodeUrl}: a space becomes {@code %20}. */
    public static String encodeUrl(String text) {
        return URLEncoder.encode(text, StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static final int MAX_NAME = 100;

    /** Reads {@code a=b&c=d} into the map: keys in lower case, values percent-decoded, later keys win. */
    public static void readQuery(String text, Map<String, String> into) {
        for (String pair : text.split("&")) {
            int eq = pair.indexOf('=');
            String key = (eq < 0 ? pair : pair.substring(0, eq)).toLowerCase(Locale.ROOT);
            String value = eq < 0 ? "" : decodeUrl(pair.substring(eq + 1));
            if (!key.isEmpty()) {
                into.put(key, value);
            }
        }
    }

    /** True when the option is present, non-empty and not {@code allowed} (ignoring case). */
    public static boolean isSetAndNot(String value, String allowed) {
        return value != null && !value.isEmpty() && !value.equalsIgnoreCase(allowed);
    }

    /** True for "1" or "true". */
    public static boolean isTrue(String value) {
        return "1".equals(value) || "true".equalsIgnoreCase(value);
    }

    /** Display text comes from outside: drop control and bidi/format characters and cap the length. */
    public static String cleanName(String text) {
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < text.length();) {
            int c = text.codePointAt(i);
            i += Character.charCount(c);
            if (Character.isISOControl(c) || Character.getType(c) == Character.FORMAT) {
                continue;
            }
            if (out.length() + Character.charCount(c) > MAX_NAME) {
                break; // never cut a character in half
            }
            out.appendCodePoint(c);
        }
        return out.toString();
    }
}
