package com.bridge.filt3r.core.nodes;

import java.net.URLDecoder;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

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
}
