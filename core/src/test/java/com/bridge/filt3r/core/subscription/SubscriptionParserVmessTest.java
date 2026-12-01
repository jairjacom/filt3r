package com.bridge.filt3r.core.subscription;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import org.junit.jupiter.api.Test;

import com.bridge.filt3r.core.vmess.VmessCipher;
import com.bridge.filt3r.core.vmess.VmessNode;
import com.bridge.filt3r.core.vmess.VmessRejectedException;

/** VMess entries in the three subscription shapes: link lines, base64 link lines and Clash YAML. */
class SubscriptionParserVmessTest {

    private static final String ID = "b831381d-6324-4d53-ad4f-8cda48b30811";
    private static final String SS = "ss://aes-256-gcm:pw@203.0.113.1:8388#ss-node";
    private static final String VLESS = "vless://" + ID + "@203.0.113.2:443?security=tls&sni=v.example.org";
    private static final String TROJAN = "trojan://pw@203.0.113.3:443?sni=t.example.org";

    private static String vmess(String host, String extra) {
        String json = "{\"ps\":\"ok\",\"add\":\"" + host + "\",\"port\":\"443\",\"id\":\"" + ID
                + "\",\"aid\":\"0\",\"net\":\"tcp\",\"tls\":\"tls\",\"sni\":\"example.org\"" + extra + "}";
        return "vmess://" + Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }

    private static final String OK = vmess("203.0.113.7", "");
    private static final String NO_TLS = vmess("203.0.113.8", ",\"tls\":\"\"");
    private static final String GRPC = vmess("203.0.113.9", ",\"net\":\"grpc\"");

    private static void assertMixedResult(SubscriptionParser.Result r) {
        assertEquals(1, r.nodes.stream().filter(n -> n instanceof VmessNode).count());
        VmessNode v = (VmessNode) r.nodes.stream().filter(n -> n instanceof VmessNode).findFirst().orElseThrow();
        assertEquals("203.0.113.7", v.host);
        assertEquals("ok", v.name);
        assertEquals(2, r.skips.total(), "the two refused VMess lines are counted");
        assertTrue(r.skips.unsupported().isEmpty(), "vmess is no longer an unsupported protocol");
    }

    @Test
    void aVmessLineDoesNotHideTheLinksAroundIt() {
        SubscriptionParser.Result r = SubscriptionParser.parse(String.join("\n", SS, OK, NO_TLS, VLESS, GRPC, TROJAN));

        assertEquals(4, r.nodes.size(), "ss, vless, trojan and the good vmess");
        assertMixedResult(r);
    }

    @Test
    void base64LinkLinesAreReadTheSame() {
        String text = String.join("\n", SS, OK, NO_TLS, VLESS, GRPC, TROJAN);
        SubscriptionParser.Result r = SubscriptionParser.parse(
                Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8)));

        assertEquals(4, r.nodes.size());
        assertMixedResult(r);
    }

    @Test
    void clashEntriesAreReadAndRefusalsCounted() {
        String yaml = "proxies:\n"
                + "  - name: ok\n"
                + "    type: vmess\n"
                + "    server: 203.0.113.7\n"
                + "    port: 443\n"
                + "    uuid: " + ID + "\n"
                + "    alterId: 0\n"
                + "    cipher: chacha20-poly1305\n"
                + "    tls: true\n"
                + "    servername: example.org\n"
                + "    network: tcp\n"
                + "    client-fingerprint: chrome\n"
                + "  - {name: plain, type: vmess, server: 203.0.113.8, port: 443, uuid: " + ID + ", alterId: 0, cipher: auto}\n"
                + "  - {name: legacy, type: vmess, server: 203.0.113.9, port: 443, uuid: " + ID
                + ", alterId: 4, cipher: auto, tls: true, servername: example.org}\n"
                + "  - {name: grpc, type: vmess, server: 203.0.113.10, port: 443, uuid: " + ID
                + ", alterId: 0, cipher: auto, tls: true, servername: example.org, network: grpc}\n"
                + "  - {name: skip, type: vmess, server: 203.0.113.11, port: 443, uuid: " + ID
                + ", alterId: 0, cipher: auto, tls: true, servername: example.org, skip-cert-verify: true}\n"
                + "  - {name: ss, type: ss, server: 203.0.113.1, port: 8388, cipher: aes-256-gcm, password: pw}\n";

        SubscriptionParser.Result r = SubscriptionParser.parse(yaml);

        assertEquals(2, r.nodes.size(), "the good vmess and the ss entry");
        VmessNode v = (VmessNode) r.nodes.stream().filter(n -> n instanceof VmessNode).findFirst().orElseThrow();
        assertEquals("203.0.113.7", v.host);
        assertEquals(VmessCipher.CHACHA20_POLY1305, v.cipher);
        assertEquals("example.org", v.serverName);
        assertEquals(4, r.skips.total());
        assertTrue(r.skips.unsupported().isEmpty());
    }

    @Test
    void clashWebSocketEntriesKeepPathAndHostAndEarlyDataIsCounted() {
        String yaml = "proxies:\n"
                + "  - {name: a, type: vmess, server: 203.0.113.7, port: 443, uuid: " + ID
                + ", alterId: 0, cipher: auto, tls: true, servername: example.org, network: ws,"
                + " ws-opts: {path: /vm, headers: {Host: cdn.example.org}}}\n"
                + "  - name: b\n"
                + "    type: vmess\n"
                + "    server: 203.0.113.8\n"
                + "    port: 443\n"
                + "    uuid: " + ID + "\n"
                + "    alterId: 0\n"
                + "    cipher: auto\n"
                + "    tls: true\n"
                + "    servername: example.org\n"
                + "    network: ws\n"
                + "    ws-opts:\n"
                + "      path: /block\n"
                + "  - {name: c, type: vmess, server: 203.0.113.9, port: 443, uuid: " + ID
                + ", alterId: 0, cipher: auto, tls: true, servername: example.org, network: ws,"
                + " ws-opts: {path: /e, max-early-data: 2048}}\n"
                + "  - {name: d, type: vmess, server: 203.0.113.10, port: 443, uuid: " + ID
                + ", alterId: 0, cipher: auto, tls: true, servername: example.org, network: ws,"
                + " ws-opts: {path: /h, v2ray-http-upgrade: true}}\n";

        SubscriptionParser.Result r = SubscriptionParser.parse(yaml);

        assertEquals(2, r.nodes.size());
        VmessNode a = (VmessNode) r.nodes.get(0);
        assertTrue(a.webSocket);
        assertEquals("/vm", a.wsPath);
        assertEquals("cdn.example.org", a.wsHost);
        assertEquals("/block", ((VmessNode) r.nodes.get(1)).wsPath);
        assertEquals(2, r.skips.total(), "the early-data entry and the HTTPUpgrade entry");
        assertEquals(1, r.skips.refusedVmess().get(VmessRejectedException.Reason.OTHER_TRANSPORT));
    }

    @Test
    void refusalsAndIgnoredOptionsAreCountedPerProtocolAndSurviveTheCacheLine() {
        String legacy = vmess("203.0.113.12", ",\"aid\":\"2\"");
        String withOptions = vmess("203.0.113.13", ",\"fp\":\"chrome\",\"alpn\":\"h2\"");
        String withFingerprint = vmess("203.0.113.14", ",\"fp\":\"firefox\"");

        SubscriptionParser.Result r = SubscriptionParser.parse(
                String.join("\n", NO_TLS, GRPC, legacy, withOptions, withFingerprint));

        assertEquals(2, r.nodes.size());
        assertEquals(3, r.skips.total());
        assertEquals(1, r.skips.refusedVmess().get(VmessRejectedException.Reason.NO_TLS));
        assertEquals(1, r.skips.refusedVmess().get(VmessRejectedException.Reason.OTHER_TRANSPORT));
        assertEquals(1, r.skips.refusedVmess().get(VmessRejectedException.Reason.ALTER_ID));
        assertEquals(2, r.skips.ignoredVmess().get(ImportSkips.IgnoredOption.FINGERPRINT));
        assertEquals(1, r.skips.ignoredVmess().get(ImportSkips.IgnoredOption.ALPN));
        assertTrue(r.skips.refusedVless().isEmpty() && r.skips.ignored().isEmpty(), "VLESS counts stay separate");

        ImportSkips back = ImportSkips.decode(r.skips.encode());
        assertEquals(r.skips.refusedVmess(), back.refusedVmess());
        assertEquals(r.skips.ignoredVmess(), back.ignoredVmess());
        assertEquals(3, back.total());
    }
}
