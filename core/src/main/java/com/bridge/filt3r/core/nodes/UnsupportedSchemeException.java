package com.bridge.filt3r.core.nodes;

/** A node link whose scheme (the part before "://") names a protocol this app does not support. */
public final class UnsupportedSchemeException extends IllegalArgumentException {

    private final String scheme;

    UnsupportedSchemeException(String scheme) {
        super("unsupported node scheme");
        this.scheme = scheme;
    }

    /** The scheme in lower case, for example "vless"; empty if the text has no scheme. */
    public String scheme() {
        return scheme;
    }
}
