package com.bridge.filt3r.core.socks;

import java.io.IOException;
import java.net.InetAddress;

/** Opens the outgoing connection for one tunnelled TCP connection. */
public interface Dialer {

    /** @return a connected link; the caller closes it */
    Link dial(InetAddress address, int port, int timeoutMs) throws IOException;

    /**
     * Names the exit the next connection leaves from (the node). A client that identifies itself to
     * the far end with a key must start a new key when this changes, or the far end can link the
     * two exits. The default is one fixed exit.
     */
    default String exitId() {
        return "";
    }

    /**
     * The dialer to use when the first bytes the caller sends are a TLS ClientHello over a direct connection.
     * {@link FragmentingDialer} returns a view that can hide the server name; every other dialer, and the
     * default, returns itself. A dialer that wraps another dialer and sits between the caller and a
     * {@link FragmentingDialer} must forward this call, or the split silently stops.
     */
    default Dialer forTls() {
        return this;
    }
}
