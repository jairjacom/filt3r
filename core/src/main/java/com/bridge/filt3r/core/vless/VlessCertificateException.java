package com.bridge.filt3r.core.vless;

import com.bridge.filt3r.core.nodes.PermanentNodeException;

/**
 * The server's certificate did not pass the check against its server name. This never fixes itself,
 * so the node manager blacklists the node at once, until the next subscription update.
 */
public final class VlessCertificateException extends PermanentNodeException {

    VlessCertificateException(Throwable cause) {
        super("certificate check failed", cause);
    }
}
