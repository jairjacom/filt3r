package com.bridge.filt3r.core.nodes;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import com.bridge.filt3r.core.util.IpLiteral;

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
     * @throws MalformedLinkException if the text has no host, or the port is missing or not 1..65535
     */
    public static HostPort parseHostPort(String text) {
        String host;
        String portText;
        if (text.startsWith("[")) {
            int end = text.indexOf(']');
            if (end < 0 || text.length() < end + 3 || text.charAt(end + 1) != ':') {
                throw new MalformedLinkException(MalformedLinkException.Reason.BAD_ADDRESS);
            }
            host = text.substring(1, end);
            portText = text.substring(end + 2);
        } else {
            int colon = text.lastIndexOf(':');
            if (colon <= 0) {
                throw new MalformedLinkException(MalformedLinkException.Reason.BAD_ADDRESS);
            }
            host = text.substring(0, colon);
            portText = text.substring(colon + 1);
        }
        int port;
        try {
            port = Integer.parseInt(portText);
        } catch (NumberFormatException e) {
            throw new MalformedLinkException(MalformedLinkException.Reason.BAD_ADDRESS);
        }
        if (port < 1 || port > 65535) {
            throw new MalformedLinkException(MalformedLinkException.Reason.BAD_ADDRESS);
        }
        return new HostPort(host, port);
    }

    /** The host as it appears in a link: an IPv6 literal gets its brackets back. */
    public static String linkHost(String host) {
        return host.contains(":") ? "[" + host + "]" : host;
    }

    /**
     * Percent-decoding where a {@code +} stays a plus (links are not form data).
     *
     * @throws MalformedLinkException if a percent sign is not followed by two hex digits
     */
    public static String decodeUrl(String text) {
        try {
            return URLDecoder.decode(text.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) {
            throw new MalformedLinkException(MalformedLinkException.Reason.BAD_ENCODING);
        }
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

    /** True when the options ask to skip the certificate check: allowinsecure, insecure or skip-cert-verify is "1" or "true". */
    public static boolean skipsCertificateCheck(Map<String, String> options) {
        return isTrue(options.get("allowinsecure")) || isTrue(options.get("insecure"))
                || isTrue(options.get("skip-cert-verify"));
    }

    private static final Pattern SERVER_NAME = Pattern.compile("[A-Za-z0-9]([A-Za-z0-9.-]{0,251}[A-Za-z0-9])?");
    private static final Pattern UUID = Pattern.compile(
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    /**
     * True when the text can be the name a certificate is checked against: a host name made of letters, digits,
     * dots and dashes, and not an IP address (an IP is not a name to verify).
     */
    public static boolean isServerName(String text) {
        return SERVER_NAME.matcher(text).matches() && IpLiteral.parse(text) == null;
    }

    /** True for a user id in the canonical 8-4-4-4-12 form. */
    public static boolean isUuid(String text) {
        return text != null && UUID.matcher(text).matches();
    }

    /** The 16 raw bytes of a canonical user id (call {@link #isUuid} first). */
    public static byte[] uuidBytes(String uuid) {
        String hex = uuid.replace("-", "");
        byte[] out = new byte[16];
        for (int i = 0; i < 16; i++) {
            out[i] = (byte) Integer.parseInt(hex.substring(2 * i, 2 * i + 2), 16);
        }
        return out;
    }

    /**
     * True when an alpn option names protocols other than http/1.1, which we never offer. Empty and the text
     * "null" (some generators write it) mean no ALPN was asked for.
     */
    public static boolean namesUnusedAlpn(String alpn) {
        String a = alpn.replaceAll("[\\[\\]\"' ]", "").toLowerCase(Locale.ROOT);
        return !(a.isEmpty() || a.equals("null") || a.equals("http/1.1"));
    }

    /** Display text comes from outside: drop control and bidi/format characters and cap the length. */
    public static String cleanName(String text) {
        if (text == null) {
            return "";
        }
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

    /**
     * Returns the node if its saved link fits {@link NodeUri#MAX_LINK}. A longer one could be accepted from a link
     * and then never read back from the node list or a backup, so it is refused up front.
     *
     * @throws MalformedLinkException TOO_LONG
     */
    public static <T extends Node> T requireSavable(T node) {
        if (node.toUri().length() > NodeUri.MAX_LINK) {
            throw new MalformedLinkException(MalformedLinkException.Reason.TOO_LONG);
        }
        return node;
    }

    /** @throws MalformedLinkException TOO_LONG if the text is longer than {@link NodeUri#MAX_LINK} */
    public static void requireLinkLength(String link) {
        if (link.length() > NodeUri.MAX_LINK) {
            throw new MalformedLinkException(MalformedLinkException.Reason.TOO_LONG);
        }
    }
}
