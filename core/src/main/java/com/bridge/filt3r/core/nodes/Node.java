package com.bridge.filt3r.core.nodes;

import java.io.IOException;
import java.net.InetAddress;

import com.bridge.filt3r.core.socks.Dialer;
import com.bridge.filt3r.core.util.IpLiteral;

/**
 * One proxy server, whatever its protocol. Each protocol is one subclass that knows its own link
 * form and how to reach destinations through it. Never log or print a node's fields: they can
 * hold a password.
 */
public abstract class Node {

    /** The protocols a node can speak. The screen maps each to its own label text. */
    public enum Protocol { SHADOWSOCKS, TROJAN, VLESS, VMESS }

    public final String host;
    public final int port;
    public final String name;

    protected Node(String host, int port, String name) {
        this.host = host;
        this.port = port;
        this.name = name;
    }

    /** This node's own protocol, never guessed from its link text. */
    public abstract Protocol protocol();

    /** A link that {@link NodeUri#parse} reads back. May contain the password: store it only in private storage. */
    public abstract String toUri();

    /**
     * The server address. Only IP literals are accepted: a host name would be looked up outside the
     * tunnel and reveal the node to the network.
     */
    public final InetAddress address() throws IOException {
        InetAddress a = IpLiteral.parse(host);
        if (a == null) {
            throw new IOException("node host must be an IP address");
        }
        return a;
    }

    /** A Dialer that reaches destinations through this node. @param transport opens the plain TCP connection to the server (outside the VPN) */
    public abstract Dialer dialer(Dialer transport) throws IOException;

    /** The same node at another server address. */
    public abstract Node withHost(String newHost);

    /** The same node under another display name. */
    public abstract Node withName(String newName);
}
