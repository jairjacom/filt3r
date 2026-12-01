package com.bridge.filt3r.core.vmess;

import com.bridge.filt3r.core.nodes.PermanentNodeException;

/**
 * The server's certificate did not pass the check against its server name. This never fixes itself,
 * so the node manager blacklists the node at once, until the next subscription update.
 */
public final class VmessCertificateException extends PermanentNodeException {

    VmessCertificateException(Throwable cause) {
        super("certificate check failed", cause);
    }
}
