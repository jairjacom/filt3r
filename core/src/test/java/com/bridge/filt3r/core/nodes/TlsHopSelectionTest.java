package com.bridge.filt3r.core.nodes;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;

import org.junit.jupiter.api.Test;

import com.bridge.filt3r.core.socks.Dialer;
import com.bridge.filt3r.core.socks.Link;

/**
 * Only the nodes that open with a TLS hello ask the direct dialer for its TLS view; a Shadowsocks node, whose first
 * bytes are encrypted, never does, so its stream is never rewritten.
 */
class TlsHopSelectionTest {

    private static final String UUID = "b831381d-6324-4d53-ad4f-8cda48b30811";

    private static final class CountingDialer implements Dialer {
        int tlsViews;

        @Override
        public Link dial(java.net.InetAddress address, int port, int timeoutMs) throws IOException {
            throw new IOException("not dialled in this test");
        }

        @Override
        public Dialer forTls() {
            tlsViews++;
            return this;
        }
    }

    private static int tlsViewsAskedBy(Node node) throws IOException {
        CountingDialer direct = new CountingDialer();
        node.dialer(direct);
        return direct.tlsViews;
    }

    @Test
    void shadowsocksNeverAsksForTheTlsView() throws IOException {
        assertEquals(0, tlsViewsAskedBy(TestSupport.node("203.0.113.1")));
    }

    @Test
    void trojanAsksForTheTlsView() throws IOException {
        assertEquals(1, tlsViewsAskedBy(NodeUri.parse("trojan://pw@203.0.113.2:443?sni=trojan.example.org#t")));
    }

    @Test
    void vlessAsksForTheTlsView() throws IOException {
        assertEquals(1, tlsViewsAskedBy(NodeUri.parse(
                "vless://" + UUID + "@203.0.113.3:443?security=tls&sni=vless.example.org&type=tcp#v")));
    }

    @Test
    void vmessAsksForTheTlsView() throws IOException {
        String json = "{\"v\":\"2\",\"ps\":\"m\",\"add\":\"203.0.113.4\",\"port\":\"443\",\"id\":\"" + UUID
                + "\",\"aid\":\"0\",\"scy\":\"auto\",\"net\":\"tcp\",\"tls\":\"tls\",\"sni\":\"vmess.example.org\"}";
        String link = "vmess://" + Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8));
        assertEquals(1, tlsViewsAskedBy(NodeUri.parse(link)));
    }
}
