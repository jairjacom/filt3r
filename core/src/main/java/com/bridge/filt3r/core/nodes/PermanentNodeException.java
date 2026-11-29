package com.bridge.filt3r.core.nodes;

import java.io.IOException;

/**
 * A node failed in a way that never fixes itself (a certificate that does not match, for example).
 * {@link NodeManager#recordFailure(Node, String, Throwable)} blacklists such a node at once, until the
 * next subscription update, instead of counting strikes.
 */
public abstract class PermanentNodeException extends IOException {

    protected PermanentNodeException(String message, Throwable cause) {
        super(message, cause);
    }
}
