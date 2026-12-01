package com.bridge.filt3r.core.vless;

import com.bridge.filt3r.core.nodes.NodeRejectedException;

/**
 * A well-formed VLESS link that we refuse to use (see .scratch/vless/spec.md). The reason lets an
 * import count the refusals. A malformed link is a MalformedLinkException, not this.
 */
public final class VlessRejectedException extends NodeRejectedException {

    public enum Reason {
        /** The link has no TLS: VLESS has no encryption of its own, so plain VLESS would be readable. */
        NO_TLS,
        /** Reality, gRPC, h2, mKCP, an HTTP camouflage header, a plugin: not VLESS over TLS on TCP or WebSocket. */
        OTHER_TRANSPORT,
        /** A flow value (XTLS Vision) is set; the server would reject a client that does not speak it. */
        FLOW,
        /** The link asks for an encryption other than none. */
        ENCRYPTION,
        /** A WebSocket node that sends early data in a header (ed=N in the path, or max-early-data). */
        EARLY_DATA,
        /** The link asks to skip the certificate check. */
        INSECURE_CERTIFICATE,
        /** The host is a name: it would be looked up outside the VPN. */
        HOST_NAME,
        /** The host is an IP address and there is no usable server name to check the certificate against. */
        NO_SERVER_NAME
    }

    private final Reason reason;

    VlessRejectedException(Reason reason) {
        super("vless link refused: " + reason);
        this.reason = reason;
    }

    @Override
    public Reason reason() {
        return reason;
    }
}
