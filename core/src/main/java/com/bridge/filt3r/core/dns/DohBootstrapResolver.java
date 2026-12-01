package com.bridge.filt3r.core.dns;

import java.io.IOException;
import java.net.InetAddress;
import java.util.ArrayList;
import java.util.List;

import com.bridge.filt3r.core.http.HttpsFetcher;
import com.bridge.filt3r.core.socks.Dialer;

/**
 * Bootstrap lookups over DNS-over-HTTPS to a fixed IP, used before any node is up. The IP is in the
 * URL, so no name is resolved to reach it, and the certificate is checked against that IP.
 * The connection is opened by the given {@link Dialer}, so it leaves over a protected socket and the TLS hello can be
 * fragmented like the other direct downloads.
 * This resolver sees the real IP and the names asked (a documented cost of bootstrapping).
 */
public final class DohBootstrapResolver implements NameResolver {

    private static final int TIMEOUT_MS = 8_000;
    private static final int MAX_RESPONSE = 4096;

    private final String endpoint;
    private final HttpsFetcher fetcher;

    /**
     * @param endpoint for example {@code https://1.1.1.1/dns-query}; the host must be an IP literal
     * @param dialer   how the connection is opened, normally the direct dialer's TLS view
     */
    public DohBootstrapResolver(String endpoint, Dialer dialer) {
        this.endpoint = endpoint;
        this.fetcher = new HttpsFetcher(dialer, host -> List.of(InetAddress.getByName(host)));
    }

    @Override
    public List<InetAddress> resolve(String host) throws IOException {
        byte[] query = DnsWire.query(host, DnsWire.TYPE_A);
        byte[] response;
        try {
            response = fetcher.post(endpoint, "application/dns-message", query, MAX_RESPONSE, TIMEOUT_MS);
        } catch (IOException e) {
            throw new ResolverUnreachableException(e.getMessage(), e);
        }
        List<InetAddress> out = new ArrayList<>();
        for (byte[] a : DnsWire.answers(response, DnsWire.TYPE_A)) {
            out.add(InetAddress.getByAddress(a));
        }
        if (out.isEmpty()) {
            throw new IOException("no address for host");
        }
        return out;
    }
}
