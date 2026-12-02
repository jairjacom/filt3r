package com.bridge.filt3r.core.nodes;

/**
 * A node link the app does not add, with a reason the UI turns into words: either well formed but refused by a
 * protocol's rules (Trojan, VLESS, VMess) or malformed ({@link MalformedLinkException}). The message is for logs only.
 */
public abstract class NodeRejectedException extends IllegalArgumentException {

    protected NodeRejectedException(String message) {
        super(message);
    }

    /** The reason: each subclass has its own enum, so the UI picks the text by the enum's type. */
    public abstract Enum<?> reason();

    /** A list can hold thousands of bad links, each thrown and skipped; the reason is all that is used, so no stack trace is built. */
    @Override
    public synchronized Throwable fillInStackTrace() {
        return this;
    }
}
