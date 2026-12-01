package com.bridge.filt3r.core.trojan;

import com.bridge.filt3r.core.nodes.NodeRejectedException;

/**
 * A well-formed Trojan link that we refuse to use (ADR 0007). The reason lets an import count the
 * refusals. A malformed link is a MalformedLinkException, not this.
 */
public final class TrojanRejectedException extends NodeRejectedException {

    public enum Reason {
        /** The link asks to skip the certificate check. */
        INSECURE_CERTIFICATE,
        /** The host is an IP address and there is no usable server name to check the certificate against. */
        NO_SERVER_NAME,
        /** The host is a name: it would be looked up outside the VPN. */
        HOST_NAME,
        /** WebSocket, gRPC, h2, Reality, flow control, a plugin: not plain TLS over TCP. */
        OTHER_TRANSPORT
    }

    private final Reason reason;

    TrojanRejectedException(Reason reason) {
        super("trojan link refused: " + reason);
        this.reason = reason;
    }

    @Override
    public Reason reason() {
        return reason;
    }
}
