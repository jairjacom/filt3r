package com.bridge.filt3r.core.subscription;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import org.junit.jupiter.api.Test;

import com.bridge.filt3r.core.nodes.Node;
import com.bridge.filt3r.core.vless.VlessNode;
import com.bridge.filt3r.core.vless.VlessRejectedException.Reason;

/** VLESS entries in the three subscription shapes: link lines, base64 link lines and Clash YAML. */
class SubscriptionParserVlessTest {

    private static final String ID = "b831381d-6324-4d53-ad4f-8cda48b30811";
    private static final String OK = "vless://" + ID + "@203.0.113.7:443?security=tls&sni=example.org#ok";
    private static final String NO_TLS = "vless://" + ID + "@203.0.113.8:443?sni=example.org";
    private static final String FLOW = "vless://" + ID + "@203.0.113.9:443?security=tls&sni=example.org&flow=xtls-rprx-vision";
    private static final String SS = "ss://aes-256-gcm:pw@203.0.113.1:8388#ss-node";
    private static final String TROJAN = "trojan://pw@203.0.113.2:443?sni=t.example.org";

    private static void assertMixedResult(SubscriptionParser.Result r) {
        assertEquals(1, r.nodes.stream().filter(n -> n instanceof VlessNode).count());
        VlessNode v = (VlessNode) r.nodes.stream().filter(n -> n instanceof VlessNode).findFirst().orElseThrow();
        assertEquals("203.0.113.7", v.host);
        assertEquals("ok", v.name);
        assertEquals(1, r.skips.refusedVless().get(Reason.NO_TLS));
        assertEquals(1, r.skips.refusedVless().get(Reason.FLOW));
        assertEquals(2, r.skips.total());
        assertTrue(r.skips.unsupported().isEmpty(), "vless is no longer an unsupported protocol");
    }

    @Test
    void plainLinkLinesKeepTheUsableNodeAndCountRefusedOnesByReason() {
        SubscriptionParser.Result r = SubscriptionParser.parse(String.join("\n", SS, OK, NO_TLS, TROJAN, FLOW));

        assertEquals(3, r.nodes.size());
        assertMixedResult(r);
    }

    @Test
    void base64LinkLinesAreReadTheSame() {
        String text = String.join("\n", SS, OK, NO_TLS, TROJAN, FLOW);
        String body = Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));

        SubscriptionParser.Result r = SubscriptionParser.parse(body);

        assertEquals(3, r.nodes.size());
        assertMixedResult(r);
    }

    @Test
    void clashBlockAndFlowEntriesAreReadAndRefusalsCounted() {
        String yaml = "proxies:\n"
                + "  - name: ok\n"
                + "    type: vless\n"
                + "    server: 203.0.113.7\n"
                + "    port: 443\n"
                + "    uuid: " + ID + "\n"
                + "    tls: true\n"
                + "    servername: example.org\n"
                + "    network: tcp\n"
                + "  - {name: plain, type: vless, server: 203.0.113.8, port: 443, uuid: " + ID + ", servername: example.org}\n"
                + "  - {name: vision, type: vless, server: 203.0.113.9, port: 443, uuid: " + ID
                + ", tls: true, servername: example.org, flow: xtls-rprx-vision}\n"
                + "  - {name: grpc, type: vless, server: 203.0.113.10, port: 443, uuid: " + ID
                + ", tls: true, servername: example.org, network: grpc}\n"
                + "  - {name: wsflow, type: vless, server: 203.0.113.12, port: 443, uuid: " + ID
                + ", tls: true, servername: example.org, network: ws, ws-opts: {path: /flow, headers: {Host: cdn.example.org}}}\n"
                + "  - name: wsblock\n"
                + "    type: vless\n"
                + "    server: 203.0.113.13\n"
                + "    port: 443\n"
                + "    uuid: " + ID + "\n"
                + "    tls: true\n"
                + "    servername: example.org\n"
                + "    network: ws\n"
                + "    ws-opts:\n"
                + "      path: /block?x=1\n"
                + "      headers:\n"
                + "        Host: block.example.org\n"
                + "  - {name: early, type: vless, server: 203.0.113.14, port: 443, uuid: " + ID
                + ", tls: true, servername: example.org, network: ws, ws-opts: {path: /e, max-early-data: 2048}}\n"
                + "  - {name: quoted, type: vless, server: 203.0.113.15, port: 443, uuid: " + ID
                + ", tls: true, servername: example.org, network: ws, ws-opts: {path: \"/a,b\", headers: {Host: 'q.example.org'}}}\n"
                + "  - {name: upgrade, type: vless, server: 203.0.113.16, port: 443, uuid: " + ID
                + ", tls: true, servername: example.org, network: ws, ws-opts: {path: /u, v2ray-http-upgrade: true}}\n"
                + "  - name: reality\n"
                + "    type: vless\n"
                + "    server: 203.0.113.11\n"
                + "    port: 443\n"
                + "    uuid: " + ID + "\n"
                + "    tls: true\n"
                + "    servername: example.org\n"
                + "    reality-opts:\n"
                + "      public-key: abc\n"
                + "  - {name: ss, type: ss, server: 203.0.113.1, port: 8388, cipher: aes-256-gcm, password: pw}\n";

        SubscriptionParser.Result r = SubscriptionParser.parse(yaml);

        assertEquals(5, r.nodes.size());
        Node vless = r.nodes.get(0);
        assertTrue(vless instanceof VlessNode);
        assertEquals("203.0.113.7", vless.host);
        assertEquals("example.org", ((VlessNode) vless).serverName);
        assertEquals(false, ((VlessNode) vless).webSocket);
        VlessNode flowMap = (VlessNode) r.nodes.get(1);
        assertEquals("203.0.113.12", flowMap.host);
        assertEquals(true, flowMap.webSocket);
        assertEquals("/flow", flowMap.wsPath);
        assertEquals("cdn.example.org", flowMap.wsHost);
        VlessNode block = (VlessNode) r.nodes.get(2);
        assertEquals("203.0.113.13", block.host);
        assertEquals("/block?x=1", block.wsPath);
        assertEquals("block.example.org", block.wsHost);
        VlessNode quoted = (VlessNode) r.nodes.get(3);
        assertEquals("203.0.113.15", quoted.host);
        assertEquals("/a,b", quoted.wsPath);
        assertEquals("q.example.org", quoted.wsHost);
        assertEquals(1, r.skips.refusedVless().get(Reason.NO_TLS));
        assertEquals(1, r.skips.refusedVless().get(Reason.FLOW));
        assertEquals(3, r.skips.refusedVless().get(Reason.OTHER_TRANSPORT)); // grpc, Reality and HTTPUpgrade
        assertEquals(1, r.skips.refusedVless().get(Reason.EARLY_DATA));
    }

    @Test
    void vlessRefusalCountsSurviveTheCacheLine() {
        SubscriptionParser.Result r = SubscriptionParser.parse(String.join("\n", OK, NO_TLS, FLOW));

        ImportSkips back = ImportSkips.decode(r.skips.encode());

        assertEquals(r.skips.refusedVless(), back.refusedVless());
        assertEquals(2, back.total());
    }

    @Test
    void fingerprintAndUnknownAlpnAreCountedNotSkippedAndSurviveTheCacheLine() {
        String base = "vless://" + ID + "@203.0.113.%d:443?security=tls&sni=example.org";
        SubscriptionParser.Result r = SubscriptionParser.parse(String.join("\n",
                String.format(base, 20) + "&fp=chrome",
                String.format(base, 21) + "&fp=firefox&alpn=h2%2Chttp%2F1.1",
                String.format(base, 22) + "&alpn=http%2F1.1",
                String.format(base, 23)));

        assertEquals(4, r.nodes.size());
        assertEquals(0, r.skips.total(), "ignored options are not skipped entries");
        assertEquals(2, r.skips.ignored().get(ImportSkips.IgnoredOption.FINGERPRINT));
        assertEquals(1, r.skips.ignored().get(ImportSkips.IgnoredOption.ALPN));

        ImportSkips back = ImportSkips.decode(r.skips.encode());
        assertEquals(r.skips.ignored(), back.ignored());
        assertTrue(ImportSkips.decode("i=NOPE:3,ALPN:x;o=0").ignored().isEmpty());
    }

    @Test
    void aRepeatedNodeCountsItsIgnoredOptionsOnce() {
        String line = "vless://" + ID + "@203.0.113.40:443?security=tls&sni=example.org&fp=chrome";
        SubscriptionParser.Result r = SubscriptionParser.parse(line + "\n" + line);

        assertEquals(1, r.nodes.size());
        assertEquals(1, r.skips.ignored().get(ImportSkips.IgnoredOption.FINGERPRINT));
    }

    @Test
    void clashFingerprintAndAlpnAreCounted() {
        SubscriptionParser.Result r = SubscriptionParser.parse(String.join("\n",
                "proxies:",
                "  - {name: a, type: vless, server: 203.0.113.30, port: 443, uuid: " + ID
                        + ", tls: true, servername: example.org, client-fingerprint: chrome, alpn: [h2, http/1.1]}"));

        assertEquals(1, r.nodes.size());
        assertEquals(1, r.skips.ignored().get(ImportSkips.IgnoredOption.FINGERPRINT));
        assertEquals(1, r.skips.ignored().get(ImportSkips.IgnoredOption.ALPN));
    }
}
