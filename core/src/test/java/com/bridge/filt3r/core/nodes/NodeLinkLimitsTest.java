package com.bridge.filt3r.core.nodes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import org.junit.jupiter.api.Test;

/**
 * A link comes from outside, so what it says about itself is not trusted: a node that was accepted can always be
 * renamed, saved and read back (the node list and backups refuse links over {@link NodeUri#MAX_LINK}), and its name
 * is short and free of control and bidi characters, whatever the protocol.
 */
class NodeLinkLimitsTest {

    private static final String UUID = "11111111-2222-3333-4444-555555555555";

    private static String ss(String userinfo) {
        return "ss://" + Base64.getUrlEncoder().withoutPadding().encodeToString(userinfo.getBytes(StandardCharsets.UTF_8));
    }

    private static void assertMalformed(MalformedLinkException.Reason expected, String link) {
        MalformedLinkException e = assertThrows(MalformedLinkException.class, () -> NodeUri.parse(link));
        assertEquals(expected, e.reason());
    }

    @Test
    void aShadowsocksLinkWithAnEmptyPasswordIsRefusedWithAReason() {
        assertMalformed(MalformedLinkException.Reason.MISSING_CREDENTIAL, ss("aes-256-gcm:") + "@1.2.3.4:8388");
        assertMalformed(MalformedLinkException.Reason.MISSING_CREDENTIAL, "ss://aes-256-gcm:@1.2.3.4:8388");
        assertMalformed(MalformedLinkException.Reason.MISSING_CREDENTIAL, ss("aes-256-gcm:@1.2.3.4:8388"));
    }

    @Test
    void everyAcceptedShadowsocksLinkCanBeRenamed() {
        Node n = NodeUri.parse(ss("aes-256-gcm:secret") + "@1.2.3.4:8388");
        assertEquals("1.2.3.4", n.withName(n.host).name);
    }

    @Test
    void aLongNameIsCutAndStripOfControlCharactersForEveryProtocol() {
        String dirty = "A\u202EB" + "x".repeat(3000);
        String[] links = {
            ss("aes-256-gcm:secret") + "@1.2.3.4:8388#" + dirty,
            "trojan://pw@1.2.3.4:443?sni=example.com#" + dirty,
            "vless://" + UUID + "@1.2.3.4:443?security=tls&sni=example.com#" + dirty,
        };
        for (String link : links) {
            Node n = NodeUri.parse(link);
            assertTrue(n.name.length() <= 100, link.substring(0, 10) + " name length " + n.name.length());
            assertFalse(n.name.contains("\u202E"), link.substring(0, 10) + " keeps a bidi override");
            assertTrue(n.toUri().length() <= NodeUri.MAX_LINK, link.substring(0, 10) + " saved link is too long");
        }
    }

    @Test
    void aLinkThatCouldNotBeSavedBackIsRefusedForEveryProtocol() {
        // Raw non-ASCII characters grow about nine times when the link is written percent-encoded.
        String bigPassword = "\u20AC".repeat(1500);
        assertMalformed(MalformedLinkException.Reason.TOO_LONG,
                "trojan://" + bigPassword + "@1.2.3.4:443?sni=example.com");
        assertMalformed(MalformedLinkException.Reason.TOO_LONG,
                "ss://aes-256-gcm:" + bigPassword + "@1.2.3.4:8388");
    }

    @Test
    void theSameLengthCapAppliesToEveryProtocol() {
        String name = "n".repeat(3500);
        // Longer than the old private caps of Trojan and VLESS (2048), within the shared one (4096).
        assertEquals(100, NodeUri.parse("trojan://pw@1.2.3.4:443?sni=example.com#" + name).name.length());
        assertEquals(100, NodeUri.parse("vless://" + UUID + "@1.2.3.4:443?security=tls&sni=example.com#" + name).name.length());
        assertMalformed(MalformedLinkException.Reason.TOO_LONG, ss("aes-256-gcm:secret") + "@1.2.3.4:8388#" + "n".repeat(5000));
    }

    @Test
    void renamingANodeThatIsNearTheCapIsRefusedInsteadOfSavingALinkThatCannotBeReadBack() {
        String prefix = "trojan://" + "p".repeat(1) + "@1.2.3.4:443?sni=example.com";
        int base = NodeUri.parse(prefix).toUri().length() - 1; // saved length with an empty password
        // Saved link with an empty name: 3 characters under the cap. A longer name then no longer fits.
        String nearCap = "trojan://" + "p".repeat(NodeUri.MAX_LINK - base - 3) + "@1.2.3.4:443?sni=example.com";
        Node n = NodeUri.parse(nearCap);
        assertTrue(n.toUri().length() <= NodeUri.MAX_LINK);
        assertThrows(MalformedLinkException.class, () -> n.withName("203.0.113.55"));
    }

    @Test
    void aClashProxyGetsTheSameNameCleaningAndLengthCap() {
        String yaml = "proxies:\n  - {name: \"" + "A\u202EB" + "x".repeat(3000) + "\", type: ss, server: 10.1.1.1, port: 8388,"
                + " cipher: aes-256-gcm, password: p}\n";
        Node n = com.bridge.filt3r.core.subscription.SubscriptionParser.parse(yaml).nodes.get(0);
        assertTrue(n.name.length() <= 100);
        assertFalse(n.name.contains("\u202E"));
    }
}
