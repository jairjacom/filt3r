package com.bridge.filt3r.core.nodes;

import java.io.IOException;

/**
 * A node failed in a way that does not fix itself soon (a certificate that does not match, for example).
 * {@link NodeManager#recordFailure(Node, String, Throwable)} blacklists such a node at once, for a fixed time
 * or until the network changes or the subscription is updated, instead of counting strikes.
 */
public abstract class PermanentNodeException extends IOException {

    protected PermanentNodeException(String message, Throwable cause) {
        super(message, cause);
    }
}
