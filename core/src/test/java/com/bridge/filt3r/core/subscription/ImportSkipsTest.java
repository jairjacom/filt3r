package com.bridge.filt3r.core.subscription;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;

import org.junit.jupiter.api.Test;

import com.bridge.filt3r.core.trojan.TrojanRejectedException.Reason;

/** The skip counts a subscription cache keeps, and the cap on names taken from untrusted subscription text. */
class ImportSkipsTest {

    @Test
    void aSubscriptionOfThousandsOfMadeUpSchemesKeepsFewNames() {
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < 5000; i++) {
            body.append("a").append(i).append("://x\n");
        }
        SubscriptionParser.Result r = SubscriptionParser.parse(body.toString());
        assertEquals(8, r.skips.unsupported().size());
        assertEquals(5000, r.skips.total()); // the rest counts as unusable, nothing is lost from the total
    }

    @Test
    void countsComeBackAsSaved() {
        SubscriptionParser.Result r = SubscriptionParser.parse(String.join("\n",
                "hysteria2://id@203.0.113.3:443", "hysteria2://id@203.0.113.4:443", "tuic://abc",
                "trojan://pw@203.0.113.5:443?sni=a.example.org&allowInsecure=1", "garbage://", "no link"));
        ImportSkips back = ImportSkips.decode(r.skips.encode());
        assertEquals(Map.of("hysteria2", 2, "tuic", 1, "garbage", 1), back.unsupported());
        assertEquals(Map.of(Reason.INSECURE_CERTIFICATE, 1), back.refused());
        assertEquals(1, back.other());
    }

    @Test
    void textThatIsNotOursIsIgnored() {
        ImportSkips back = ImportSkips.decode("u=VLESS!:2,x;r=NOPE:3,HOST_NAME:-4;o=many;zzz");
        assertEquals(0, back.total());
    }

    @Test
    void aCacheLineFromBeforeVmessDoesNotCallVmessUnsupported() {
        ImportSkips back = ImportSkips.decode("u=vmess:7,hysteria2:2;r=;o=1");
        assertEquals(Map.of("hysteria2", 2), back.unsupported());
        assertEquals(3, back.total());
    }

    @Test
    void clashTrojanWithTransportOptionBlocksIsRefused() {
        String block = String.join("\n",
                "proxies:",
                "  - name: reality",
                "    type: trojan",
                "    server: 203.0.113.2",
                "    port: 443",
                "    password: pw",
                "    sni: a.example.org",
                "    reality-opts:",
                "      public-key: abc",
                "  - {name: flow, type: trojan, server: 203.0.113.3, port: 443, password: pw, sni: a.example.org, shadow-tls-opts: {host: x}}",
                "  - name: plain",
                "    type: trojan",
                "    server: 203.0.113.4",
                "    port: 443",
                "    password: pw",
                "    sni: a.example.org");
        SubscriptionParser.Result r = SubscriptionParser.parse(block);
        assertEquals(1, r.nodes.size());
        assertEquals("plain", r.nodes.get(0).name);
        assertEquals(Map.of(Reason.OTHER_TRANSPORT, 2), r.skips.refused());
    }
}
