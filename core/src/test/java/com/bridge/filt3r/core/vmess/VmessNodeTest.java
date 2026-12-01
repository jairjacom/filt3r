package com.bridge.filt3r.core.vmess;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import org.junit.jupiter.api.Test;

import com.bridge.filt3r.core.vmess.VmessRejectedException.Reason;

class VmessNodeTest {

    private static final String ID = "b831381d-6324-4d53-ad4f-8cda48b30811";
    private static final String GOOD = "\"add\":\"203.0.113.7\",\"port\":\"443\",\"id\":\"" + ID
            + "\",\"aid\":\"0\",\"scy\":\"auto\",\"net\":\"tcp\",\"type\":\"none\",\"tls\":\"tls\",\"sni\":\"example.org\"";

    private static String link(String json) {
        return "vmess://" + Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }

    /** The good link with one field replaced or added (a later key wins when the reader builds its map). */
    private static String with(String extra) {
        return link("{" + GOOD + "," + extra + "}");
    }

    private static Reason refused(String link) {
        return assertThrows(VmessRejectedException.class, () -> VmessNode.parse(link)).reason();
    }

    @Test
    void readsAGoodLink() {
        VmessNode n = VmessNode.parse(with("\"ps\":\"My node\",\"fp\":\"chrome\",\"alpn\":\"h2,http/1.1\""));
        assertEquals(ID, n.uuid);
        assertEquals("203.0.113.7", n.host);
        assertEquals(443, n.port);
        assertEquals("example.org", n.serverName);
        assertEquals("My node", n.name);
        assertEquals(VmessCipher.AES_128_GCM, n.cipher, "auto is AES-128-GCM");
        assertTrue(n.ignoredFingerprint);
        assertTrue(n.ignoredAlpn);
    }

    @Test
    void portAndAlterIdMayBeNumbers() {
        VmessNode n = VmessNode.parse(link("{\"add\":\"203.0.113.7\",\"port\":8443,\"id\":\"" + ID
                + "\",\"aid\":0,\"net\":\"tcp\",\"tls\":\"tls\",\"sni\":\"example.org\"}"));
        assertEquals(8443, n.port);
    }

    @Test
    void chachaAndIpv6AreKept() {
        VmessNode n = VmessNode.parse(with("\"scy\":\"chacha20-poly1305\",\"add\":\"2001:db8::7\""));
        assertEquals(VmessCipher.CHACHA20_POLY1305, n.cipher);
        assertEquals("2001:db8::7", n.host);
    }

    @Test
    void theServerNameFallsBackToHostButNeverToAnIp() {
        String noSni = "\"add\":\"203.0.113.7\",\"port\":\"443\",\"id\":\"" + ID + "\",\"net\":\"tcp\",\"tls\":\"tls\"";
        assertEquals("c.example.org", VmessNode.parse(link("{" + noSni + ",\"host\":\"c.example.org\"}")).serverName);
        assertEquals(Reason.NO_SERVER_NAME, refused(link("{" + noSni + "}")));
        assertEquals(Reason.NO_SERVER_NAME, refused(with("\"sni\":\"203.0.113.7\"")));
    }

    @Test
    void everyRefusalHasItsOwnReason() {
        assertEquals(Reason.NO_TLS, refused(with("\"tls\":\"\"")));
        assertEquals(Reason.OTHER_TRANSPORT, refused(with("\"net\":\"grpc\"")));
        assertEquals(Reason.OTHER_TRANSPORT, refused(with("\"type\":\"http\"")));
        assertEquals(Reason.OTHER_TRANSPORT, refused(with("\"tls\":\"reality\"")));
        assertEquals(Reason.ALTER_ID, refused(with("\"aid\":\"64\"")));
        assertEquals(Reason.CIPHER, refused(with("\"scy\":\"none\"")));
        assertEquals(Reason.CIPHER, refused(with("\"scy\":\"zero\"")));
        assertEquals(Reason.CIPHER, refused(with("\"scy\":\"aes-128-cfb\"")));
        assertEquals(Reason.INSECURE_CERTIFICATE, refused(with("\"allowInsecure\":\"1\"")));
        assertEquals(Reason.INSECURE_CERTIFICATE, refused(with("\"insecure\":\"true\"")));
        assertEquals(Reason.HOST_NAME, refused(with("\"add\":\"node.example.org\"")));
    }

    @Test
    void aWebSocketLinkKeepsItsPathAndHostHeaderAndComesBackFromToUri() {
        VmessNode n = VmessNode.parse(with("\"net\":\"ws\",\"host\":\"front.example.org\",\"path\":\"/vm?x=1\""));
        assertTrue(n.webSocket);
        assertEquals("front.example.org", n.wsHost);
        assertEquals("/vm?x=1", n.wsPath);
        VmessNode back = VmessNode.parse(n.toUri());
        assertTrue(back.webSocket);
        assertEquals("front.example.org", back.wsHost);
        assertEquals("/vm?x=1", back.wsPath);
        assertEquals("example.org", back.serverName);
    }

    @Test
    void aWebSocketLinkWithoutPathOrHostUsesRootAndNoHostHeader() {
        VmessNode n = VmessNode.parse(with("\"net\":\"ws\""));
        assertEquals("/", n.wsPath);
        assertEquals("", n.wsHost);
        assertFalse(VmessNode.parse(with("\"ps\":\"x\"")).webSocket);
    }

    @Test
    void webSocketEarlyDataIsRefusedAndABadPathIsMalformed() {
        assertEquals(Reason.EARLY_DATA, refused(with("\"net\":\"ws\",\"path\":\"/a?ed=2048\"")));
        IllegalArgumentException bad = assertThrows(IllegalArgumentException.class,
                () -> VmessNode.parse(with("\"net\":\"ws\",\"path\":\"/a b\"")));
        assertFalse(bad instanceof VmessRejectedException, "malformed, not a refusal");
        assertThrows(IllegalArgumentException.class, () -> VmessNode.parse(with("\"net\":\"ws\",\"host\":\"a b\"")));
    }

    @Test
    void anUnusableTransportIsReportedBeforeMissingTls() {
        assertEquals(Reason.OTHER_TRANSPORT, refused(with("\"net\":\"kcp\",\"tls\":\"\"")));
    }

    @Test
    void optionsThatAreNotMeantAreNotCountedAsIgnored() {
        VmessNode n = VmessNode.parse(with("\"alpn\":\"null\",\"fp\":\"\""));
        assertFalse(n.ignoredAlpn);
        assertFalse(n.ignoredFingerprint);
        assertFalse(VmessNode.parse(with("\"alpn\":\"http/1.1\"")).ignoredAlpn);
    }

    @Test
    void malformedLinksAreNotRefusals() {
        for (String bad : new String[] {"vmess://", "vmess://!!!", link("[1,2]"), link("not json"),
                link("{" + GOOD.replace("\"443\"", "\"abc\"") + "}"), link("{" + GOOD.replace(ID, "nope") + "}"),
                link("{" + GOOD.replace("\"443\"", "\"70000\"") + "}"), "vless://x"}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> VmessNode.parse(bad), bad);
            assertFalse(e instanceof VmessRejectedException, bad);
        }
        assertThrows(IllegalArgumentException.class, () -> VmessNode.parse("vmess://" + "A".repeat(5000)));
    }

    @Test
    void aUrlSafeBase64LinkWithoutPaddingIsRead() {
        String standard = with("\"ps\":\"??>>\"").substring(8);
        String urlSafe = standard.replace('+', '-').replace('/', '_').replace("=", "");
        assertEquals("??>>", VmessNode.parse("vmess://" + urlSafe).name);
    }

    @Test
    void toUriReadsBackTheSameNode() {
        VmessNode n = VmessNode.parse(with("\"ps\":\"Näme 1\",\"scy\":\"chacha20-poly1305\""));
        VmessNode back = VmessNode.parse(n.toUri());
        assertEquals(n.uuid, back.uuid);
        assertEquals(n.host, back.host);
        assertEquals(n.port, back.port);
        assertEquals(n.serverName, back.serverName);
        assertEquals(n.cipher, back.cipher);
        assertEquals(n.name, back.name);
        assertEquals(n.toUri(), back.toUri());
        assertNotEquals(n.toUri(), n.withName("other").toUri());
        assertEquals("203.0.113.99", ((VmessNode) n.withHost("203.0.113.99")).host);
    }

    @Test
    void aNodeWhoseSavedLinkWouldPassTheCapIsRefusedNotSavedUnreadable() {
        int accepted = 0;
        int refused = 0;
        for (int n = 2600; n <= 3200; n += 10) {
            String link = with("\"net\":\"ws\",\"path\":\"/" + "a".repeat(n) + "\"");
            if (link.length() > 4096) {
                continue;
            }
            try {
                VmessNode node = VmessNode.parse(link);
                assertTrue(node.toUri().length() <= 4096, "saved link too long at " + n);
                assertEquals(node.toUri(), VmessNode.parse(node.toUri()).toUri());
                accepted++;
            } catch (IllegalArgumentException e) {
                refused++;
            }
        }
        assertTrue(accepted > 0 && refused > 0, accepted + " accepted, " + refused + " refused");
    }
}
