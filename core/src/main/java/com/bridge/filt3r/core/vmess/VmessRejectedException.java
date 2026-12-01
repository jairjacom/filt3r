package com.bridge.filt3r.core.vmess;

import com.bridge.filt3r.core.nodes.NodeRejectedException;

/**
 * A well-formed VMess link that we refuse to use (see .scratch/vmess/spec.md). The reason lets an
 * import count the refusals. A malformed link is a MalformedLinkException, not this.
 */
public final class VmessRejectedException extends NodeRejectedException {

    public enum Reason {
        /** The link has no TLS: the AEAD header is protected but a plain link is easy to fingerprint and we do not use it. */
        NO_TLS,
        /** gRPC, h2, HTTPUpgrade, XHTTP, mKCP, QUIC, an HTTP camouflage header, Reality: not VMess over TLS on TCP or WebSocket. */
        OTHER_TRANSPORT,
        /** An alterId other than 0: the legacy MD5 authentication is not built. */
        ALTER_ID,
        /** A data cipher we do not speak: none, zero, or a legacy one. */
        CIPHER,
        /** WebSocket early data (ed= in the path, max-early-data): the data would ride in a header we do not build. */
        EARLY_DATA,
        /** The link asks to skip the certificate check. */
        INSECURE_CERTIFICATE,
        /** The host is a name: it would be looked up outside the VPN. */
        HOST_NAME,
        /** The host is an IP address and there is no usable server name to check the certificate against. */
        NO_SERVER_NAME
    }

    private final Reason reason;

    VmessRejectedException(Reason reason) {
        super("vmess link refused: " + reason);
        this.reason = reason;
    }

    @Override
    public Reason reason() {
        return reason;
    }
}
