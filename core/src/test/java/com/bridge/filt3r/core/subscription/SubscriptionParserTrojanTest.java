package com.bridge.filt3r.core.subscription;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import com.bridge.filt3r.core.shadowsocks.ShadowsocksNode;
import com.bridge.filt3r.core.trojan.TrojanNode;
import com.bridge.filt3r.core.trojan.TrojanRejectedException.Reason;

/** What a subscription that mixes Shadowsocks, Trojan and other protocols yields: the usable nodes and the counts. */
class SubscriptionParserTrojanTest {

    private static final String SS = "ss://aes-256-gcm:pw@203.0.113.1:8388#ss-node";
    private static final String TROJAN = "trojan://secret@203.0.113.2:443?sni=trojan.example.org#t-node";

    private static final String MIXED = String.join("\n",
            SS,
            TROJAN,
            "hysteria2://id@203.0.113.3:443?security=tls#v",
            "hysteria2://id@203.0.113.4:443?security=tls#v2",
            "vmess://eyJhZGQiOiJ4In0=",
            "trojan://pw@203.0.113.5:443?sni=a.example.org&allowInsecure=1",
            "trojan://pw@node.example.org:443?sni=a.example.org",
            "trojan://pw@203.0.113.6:443",
            "trojan://pw@203.0.113.7:443?sni=a.example.org&type=ws",
            "not a link");

    private static void assertMixedResult(SubscriptionParser.Result r) {
        assertEquals(2, r.nodes.size());
        assertTrue(r.nodes.get(0) instanceof ShadowsocksNode);
        assertTrue(r.nodes.get(1) instanceof TrojanNode);
        assertEquals(Map.of("hysteria2", 2, "vmess", 1), r.skips.unsupported());
        assertEquals(Map.of(Reason.INSECURE_CERTIFICATE, 1, Reason.HOST_NAME, 1, Reason.NO_SERVER_NAME, 1,
                Reason.OTHER_TRANSPORT, 1), r.skips.refused());
        assertEquals(1, r.skips.other()); // the line that is no link at all
        assertEquals(8, r.skips.total());
    }

    @Test
    void aPlainMixedListYieldsTheUsableNodesAndCountsEachReason() {
        assertMixedResult(SubscriptionParser.parse(MIXED));
    }

    @Test
    void aBase64MixedListGivesTheSameResult() {
        String body = Base64.getEncoder().encodeToString(MIXED.getBytes(StandardCharsets.UTF_8));
        assertMixedResult(SubscriptionParser.parse(body));
    }

    @Test
    void aListWithOnlyTrojanLinesIsRead() {
        SubscriptionParser.Result r = SubscriptionParser.parse(TROJAN);
        assertEquals(1, r.nodes.size());
        assertEquals(0, r.skips.total());
    }

    @Test
    void aListWithNoUsableEntryIsNotAnErrorWhenOtherEntriesExist() {
        SubscriptionParser.Result r = SubscriptionParser.parse("hysteria2://id@203.0.113.3:443\nvmess://abc");
        assertTrue(r.nodes.isEmpty());
        assertEquals(Map.of("hysteria2", 1, "vmess", 1), r.skips.unsupported());
    }

    @Test
    void clashTrojanProxiesFollowTheSameRules() {
        String yaml = String.join("\n",
                "proxies:",
                "  - {name: good, type: trojan, server: 203.0.113.2, port: 443, password: pw, sni: trojan.example.org}",
                "  - {name: viaservername, type: trojan, server: 203.0.113.8, port: 443, password: pw, servername: x.example.org}",
                "  - {name: insecure, type: trojan, server: 203.0.113.9, port: 443, password: pw, sni: a.example.org, skip-cert-verify: true}",
                "  - {name: byname, type: trojan, server: node.example.org, port: 443, password: pw, sni: a.example.org}",
                "  - {name: noname, type: trojan, server: 203.0.113.10, port: 443, password: pw}",
                "  - {name: socket, type: trojan, server: 203.0.113.11, port: 443, password: pw, sni: a.example.org, network: ws}",
                "  - {name: vl, type: hysteria2, server: 203.0.113.12, port: 443, password: x}",
                "  - {name: ss1, type: ss, server: 203.0.113.13, port: 8388, cipher: aes-256-gcm, password: pw}");
        SubscriptionParser.Result r = SubscriptionParser.parse(yaml);

        List<String> names = r.nodes.stream().map(n -> n.name).toList();
        assertEquals(List.of("good", "viaservername", "ss1"), names);
        assertEquals(Map.of("hysteria2", 1), r.skips.unsupported());
        assertEquals(Map.of(Reason.INSECURE_CERTIFICATE, 1, Reason.HOST_NAME, 1, Reason.NO_SERVER_NAME, 1,
                Reason.OTHER_TRANSPORT, 1), r.skips.refused());
    }
}
