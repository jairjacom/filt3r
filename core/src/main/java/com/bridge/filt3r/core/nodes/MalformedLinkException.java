package com.bridge.filt3r.core.nodes;

/** A node link that cannot be read at all, whatever the protocol. A readable link the rules refuse is not this. */
public final class MalformedLinkException extends NodeRejectedException {

    public enum Reason {
        /** The text has no well-formed scheme, or not the scheme the reader expects. */
        NOT_A_LINK,
        /** The link is longer than {@link NodeUri#MAX_LINK}. */
        TOO_LONG,
        /** The password, method or user part is missing. */
        MISSING_CREDENTIAL,
        /** The user id is not a UUID. */
        BAD_CREDENTIAL,
        /** The host or the port is missing or not valid. */
        BAD_ADDRESS,
        /** Base64, percent-encoding, UTF-8 or the JSON inside the link cannot be decoded. */
        BAD_ENCODING,
        /** The WebSocket path or host holds a character a request cannot carry. */
        BAD_WEBSOCKET,
        /** A Shadowsocks link with a plugin. */
        PLUGIN,
        /** A Shadowsocks method we do not speak. */
        UNSUPPORTED_METHOD
    }

    private final Reason reason;

    public MalformedLinkException(Reason reason) {
        super("malformed node link: " + reason);
        this.reason = reason;
    }

    @Override
    public Reason reason() {
        return reason;
    }
}
