package com.bridge.filt3r.core.nodes;

import static com.bridge.filt3r.core.nodes.NodeText.readQuery;

import java.util.HashMap;
import java.util.Map;
import java.util.regex.Pattern;

/** The WebSocket options of a node link (Host header, request path, early data), checked the same for every protocol. */
public final class WebSocketOptions {

    /** The path goes into the request line and the host into a header: no space, control or non-ASCII character. */
    private static final Pattern PATH = Pattern.compile("/[!-~]*");
    private static final Pattern HOST = Pattern.compile("[A-Za-z0-9.-]{1,253}(:[0-9]{1,5})?");

    private WebSocketOptions() {
    }

    /**
     * The request path: empty becomes "/", a missing leading slash is added.
     *
     * @throws MalformedLinkException if the path holds a character a request line cannot carry
     */
    public static String path(String raw) {
        String path = raw == null ? "" : raw;
        if (path.isEmpty()) {
            path = "/";
        } else if (!path.startsWith("/")) {
            path = "/" + path;
        }
        if (!PATH.matcher(path).matches()) {
            throw new MalformedLinkException(MalformedLinkException.Reason.BAD_WEBSOCKET);
        }
        return path;
    }

    /**
     * The Host header value, or empty to send the server name.
     *
     * @throws MalformedLinkException if the host holds a character a header cannot carry
     */
    public static String host(String raw) {
        String host = raw == null ? "" : raw;
        if (!(host.isEmpty() || HOST.matcher(host).matches())) {
            throw new MalformedLinkException(MalformedLinkException.Reason.BAD_WEBSOCKET);
        }
        return host;
    }

    /**
     * WebSocket early data (a path with ed=N, or max-early-data): the data would ride in a header we do not build.
     *
     * @param options link option names in lower case; ed and max-early-data are read
     * @param path    the raw request path, whose query part may carry ed=N
     */
    public static boolean asksForEarlyData(Map<String, String> options, String path) {
        Map<String, String> inPath = new HashMap<>();
        int question = path.indexOf('?');
        if (question >= 0) {
            readQuery(path.substring(question + 1), inPath);
        }
        for (String value : new String[] {options.get("ed"), options.get("max-early-data"), inPath.get("ed")}) {
            if (value != null && !value.isEmpty() && !value.equals("0")) {
                return true;
            }
        }
        return false;
    }
}
