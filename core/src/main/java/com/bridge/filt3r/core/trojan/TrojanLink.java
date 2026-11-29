package com.bridge.filt3r.core.trojan;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;

import javax.net.ssl.SSLSocket;

import com.bridge.filt3r.core.socks.Link;

/** The stream after the Trojan request: bytes go through TLS to the server and on to the destination. */
final class TrojanLink implements Link {

    private final SSLSocket tls;

    TrojanLink(SSLSocket tls) {
        this.tls = tls;
    }

    @Override
    public InputStream in() throws IOException {
        return tls.getInputStream();
    }

    @Override
    public OutputStream out() throws IOException {
        return tls.getOutputStream();
    }

    @Override
    public void setReadTimeout(int ms) throws IOException {
        tls.setSoTimeout(ms);
    }

    @Override
    public void shutdownOutput() throws IOException {
        try {
            tls.shutdownOutput();
        } catch (UnsupportedOperationException e) {
            tls.getOutputStream().flush(); // some TLS stacks cannot half-close; the other side ends the stream
        }
    }

    @Override
    public void close() throws IOException {
        tls.close();
    }
}
