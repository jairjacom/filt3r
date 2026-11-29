package com.bridge.filt3r.core.trojan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import com.bridge.filt3r.core.trojan.TrojanRejectedException.Reason;

/** Which Trojan links become nodes (ADR 0007) and why the others are refused. */
class TrojanNodeTest {

    private static Reason refusedFor(String link) {
        return assertThrows(TrojanRejectedException.class, () -> TrojanNode.parse(link)).reason();
    }

    @Test
    void anIpHostWithAServerNameBecomesANode() {
        TrojanNode n = TrojanNode.parse("trojan://p%40ss@203.0.113.7:443?sni=example.org#My%20node");

        assertEquals("203.0.113.7", n.host);
        assertEquals(443, n.port);
        assertEquals("p@ss", n.password);
        assertEquals("example.org", n.serverName);
        assertEquals("My node", n.name);
    }

    @Test
    void anIpv6HostIsReadWithoutBrackets() {
        TrojanNode n = TrojanNode.parse("trojan://pw@[2001:db8::1]:8443?sni=example.org");

        assertEquals("2001:db8::1", n.host);
        assertEquals(8443, n.port);
    }

    @Test
    void sniWinsOverPeerAndPeerIsUsedAlone() {
        assertEquals("a.example", TrojanNode.parse("trojan://pw@203.0.113.7:443?peer=b.example&sni=a.example").serverName);
        assertEquals("b.example", TrojanNode.parse("trojan://pw@203.0.113.7:443?peer=b.example").serverName);
    }

    @Test
    void tcpAndTlsParametersAreAccepted() {
        TrojanNode.parse("trojan://pw@203.0.113.7:443?sni=example.org&type=tcp&network=tcp&security=tls&allowInsecure=0");
    }

    @Test
    void toUriIsReadBackAsTheSameNode() {
        TrojanNode n = TrojanNode.parse("trojan://p%40ss%2F1@[2001:db8::1]:8443?peer=example.org#a%20b");
        TrojanNode again = TrojanNode.parse(n.toUri());

        assertEquals(n.host, again.host);
        assertEquals(n.port, again.port);
        assertEquals(n.password, again.password);
        assertEquals(n.serverName, again.serverName);
        assertEquals(n.name, again.name);
    }

    @Test
    void aNodeThatSkipsTheCertificateCheckIsRefused() {
        String base = "trojan://pw@203.0.113.7:443?sni=example.org&";
        assertEquals(Reason.INSECURE_CERTIFICATE, refusedFor(base + "allowInsecure=1"));
        assertEquals(Reason.INSECURE_CERTIFICATE, refusedFor(base + "allowInsecure=true"));
        assertEquals(Reason.INSECURE_CERTIFICATE, refusedFor(base + "insecure=1"));
        assertEquals(Reason.INSECURE_CERTIFICATE, refusedFor(base + "skip-cert-verify=true"));
    }

    @Test
    void anIpHostWithoutAUsableServerNameIsRefused() {
        assertEquals(Reason.NO_SERVER_NAME, refusedFor("trojan://pw@203.0.113.7:443"));
        assertEquals(Reason.NO_SERVER_NAME, refusedFor("trojan://pw@203.0.113.7:443?sni="));
        assertEquals(Reason.NO_SERVER_NAME, refusedFor("trojan://pw@203.0.113.7:443?sni=198.51.100.9"));
        assertEquals(Reason.NO_SERVER_NAME, refusedFor("trojan://pw@203.0.113.7:443?sni=bad%20name"));
    }

    @Test
    void aDomainHostIsRefusedEvenWithAServerName() {
        assertEquals(Reason.HOST_NAME, refusedFor("trojan://pw@node.example.org:443?sni=node.example.org"));
        assertEquals(Reason.HOST_NAME, refusedFor("trojan://pw@node.example.org:443"));
    }

    @Test
    void otherTransportsAreRefused() {
        String base = "trojan://pw@203.0.113.7:443?sni=example.org&";
        assertEquals(Reason.OTHER_TRANSPORT, refusedFor(base + "type=ws&path=%2Fx"));
        assertEquals(Reason.OTHER_TRANSPORT, refusedFor(base + "type=grpc"));
        assertEquals(Reason.OTHER_TRANSPORT, refusedFor(base + "type=h2"));
        assertEquals(Reason.OTHER_TRANSPORT, refusedFor(base + "network=ws"));
        assertEquals(Reason.OTHER_TRANSPORT, refusedFor(base + "headerType=http"));
        assertEquals(Reason.OTHER_TRANSPORT, refusedFor(base + "network=grpc"));
        assertEquals(Reason.OTHER_TRANSPORT, refusedFor(base + "security=reality"));
        assertEquals(Reason.OTHER_TRANSPORT, refusedFor(base + "security=none"));
        assertEquals(Reason.OTHER_TRANSPORT, refusedFor(base + "flow=xtls-rprx-vision"));
        assertEquals(Reason.OTHER_TRANSPORT, refusedFor(base + "plugin=obfs-local"));
    }

    @Test
    void anUnusableTransportIsReportedBeforeTheOtherReasons() {
        assertEquals(Reason.OTHER_TRANSPORT, refusedFor("trojan://pw@node.example.org:443?type=ws&allowInsecure=1"));
    }

    @Test
    void anInsecureFlagIsReportedBeforeAHostNameOrMissingServerName() {
        assertEquals(Reason.INSECURE_CERTIFICATE, refusedFor("trojan://pw@node.example.org:443?allowInsecure=1"));
        assertEquals(Reason.INSECURE_CERTIFICATE, refusedFor("trojan://pw@203.0.113.7:443?allowInsecure=1"));
    }

    @Test
    void malformedLinksAreNotCountedAsAnyReason() {
        for (String bad : new String[] {
                "trojan://203.0.113.7:443?sni=example.org",         // no password
                "trojan://@203.0.113.7:443?sni=example.org",        // empty password
                "trojan://pw@203.0.113.7?sni=example.org",          // no port
                "trojan://pw@203.0.113.7:0?sni=example.org",
                "trojan://pw@203.0.113.7:65536?sni=example.org",
                "trojan://pw@203.0.113.7:abc?sni=example.org",
                "ss://aes-256-gcm:pw@203.0.113.7:443"}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> TrojanNode.parse(bad), bad);
            assertFalse(e instanceof TrojanRejectedException, bad);
        }
    }

    @Test
    void anOversizedLinkIsRefusedAndDisplayTextIsCleaned() {
        assertThrows(IllegalArgumentException.class,
                () -> TrojanNode.parse("trojan://pw@203.0.113.7:443?sni=example.org#" + "a".repeat(5000)));

        String name = TrojanNode.parse("trojan://pw@203.0.113.7:443?sni=example.org#a%00b%E2%80%AEc%0Ad").name;
        assertEquals("abcd", name);

        String longName = TrojanNode.parse("trojan://pw@203.0.113.7:443?sni=example.org#" + "n".repeat(1000)).name;
        assertEquals(100, longName.length());
    }

    @Test
    void aCappedNameNeverEndsInHalfACharacter() {
        // 99 letters then a character outside the BMP (two chars): 100 would cut it in half
        String link = "trojan://pw@203.0.113.7:443?sni=example.org#" + "n".repeat(99) + "%F0%9F%98%80";

        String name = TrojanNode.parse(link).name;

        assertEquals("n".repeat(99), name);
    }
}
