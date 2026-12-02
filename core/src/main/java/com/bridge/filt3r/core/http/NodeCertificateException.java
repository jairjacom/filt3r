package com.bridge.filt3r.core.http;

import com.bridge.filt3r.core.nodes.PermanentNodeException;

/**
 * The server's certificate did not match its server name or is not trusted (see
 * {@link LinkSocket#startTls}); an expired one is not this. The node manager blacklists the node at once,
 * for a fixed time or until the network changes or the subscription is updated.
 */
public final class NodeCertificateException extends PermanentNodeException {

    NodeCertificateException(Throwable cause) {
        super("certificate check failed", cause);
    }
}
