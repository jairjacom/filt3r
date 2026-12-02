package com.bridge.filt3r.core.vless;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import com.bridge.filt3r.core.nodes.Node;
import com.bridge.filt3r.core.nodes.NodeUri;
import com.bridge.filt3r.core.vless.VlessRejectedException.Reason;

/** Which VLESS links become nodes and why the others are refused. */
class VlessNodeTest {

    private static final String ID = "b831381d-6324-4d53-ad4f-8cda48b30811";
    private static final String BASE = "vless://" + ID + "@203.0.113.7:443?security=tls&sni=example.org";

    private static Reason refusedFor(String link) {
        return assertThrows(VlessRejectedException.class, () -> VlessNode.parse(link)).reason();
    }

    @Test
    void anIpHostWithTlsAndAServerNameBecomesANode() {
        VlessNode n = VlessNode.parse(BASE + "&type=tcp&encryption=none&fp=chrome&alpn=h2#My%20node");

        assertEquals(ID, n.uuid);
        assertEquals("203.0.113.7", n.host);
        assertEquals(443, n.port);
        assertEquals("example.org", n.serverName);
        assertEquals("My node", n.name);
        assertEquals(Node.Protocol.VLESS, n.protocol());
    }

    @Test
    void anIpv6HostIsReadWithoutBrackets() {
        VlessNode n = VlessNode.parse("vless://" + ID + "@[2001:db8::7]:8443?security=tls&sni=example.org");

        assertEquals("2001:db8::7", n.host);
        assertEquals(8443, n.port);
    }

    @Test
    void theServerNameComesFromSniThenPeerThenHost() {
        String link = "vless://" + ID + "@203.0.113.7:443?security=tls";

        assertEquals("a.example.org", VlessNode.parse(link + "&sni=a.example.org&host=c.example.org").serverName);
        assertEquals("b.example.org", VlessNode.parse(link + "&peer=b.example.org&host=c.example.org").serverName);
        assertEquals("c.example.org", VlessNode.parse(link + "&host=c.example.org").serverName);
    }

    @Test
    void anUppercaseIdIsStoredInLowerCase() {
        assertEquals(ID, VlessNode.parse(BASE.replace(ID, ID.toUpperCase())).uuid);
    }

    @Test
    void toUriIsReadBackAsTheSameNodeAndNodeUriPicksVless() {
        VlessNode n = VlessNode.parse("vless://" + ID + "@[2001:db8::7]:8443?security=tls&sni=example.org#a%20b%23c");

        Node back = NodeUri.parse(n.toUri());

        assertEquals(n.toUri(), back.toUri());
        assertEquals("a b#c", back.name);
        assertEquals("2001:db8::7", back.host);
        assertEquals("example.org", ((VlessNode) back).serverName);
    }

    @Test
    void aLinkWithoutTlsIsRefused() {
        assertEquals(Reason.NO_TLS, refusedFor("vless://" + ID + "@203.0.113.7:443?sni=example.org"));
        assertEquals(Reason.NO_TLS, refusedFor("vless://" + ID + "@203.0.113.7:443?security=none&sni=example.org"));
    }

    @Test
    void otherTransportsAndRealityAreRefused() {
        assertEquals(Reason.OTHER_TRANSPORT, refusedFor(BASE + "&type=h2"));
        assertEquals(Reason.OTHER_TRANSPORT, refusedFor(BASE + "&type=grpc"));
        assertEquals(Reason.OTHER_TRANSPORT, refusedFor(BASE + "&type=kcp"));
        assertEquals(Reason.OTHER_TRANSPORT, refusedFor(BASE + "&headerType=http"));
        assertEquals(Reason.OTHER_TRANSPORT, refusedFor(BASE.replace("security=tls", "security=reality")));
    }

    @Test
    void anyFlowIsRefused() {
        assertEquals(Reason.FLOW, refusedFor(BASE + "&flow=xtls-rprx-vision"));
    }

    @Test
    void anEncryptionOtherThanNoneIsRefused() {
        assertEquals(Reason.ENCRYPTION, refusedFor(BASE + "&encryption=mlkem768x25519plus.native.0rtt.abc"));
    }

    @Test
    void aNodeThatSkipsTheCertificateCheckIsRefused() {
        assertEquals(Reason.INSECURE_CERTIFICATE, refusedFor(BASE + "&allowInsecure=1"));
        assertEquals(Reason.INSECURE_CERTIFICATE, refusedFor(BASE + "&insecure=true"));
        assertFalse(VlessNode.parse(BASE + "&allowInsecure=0").serverName.isEmpty());
    }

    @Test
    void aDomainHostIsRefusedEvenWithAServerName() {
        assertEquals(Reason.HOST_NAME, refusedFor("vless://" + ID + "@node.example.org:443?security=tls&sni=example.org"));
    }

    @Test
    void anIpHostWithoutAUsableServerNameIsRefused() {
        assertEquals(Reason.NO_SERVER_NAME, refusedFor("vless://" + ID + "@203.0.113.7:443?security=tls"));
        assertEquals(Reason.NO_SERVER_NAME, refusedFor("vless://" + ID + "@203.0.113.7:443?security=tls&sni=198.51.100.1"));
    }

    @Test
    void reasonsAreReportedInTheDocumentedOrder() {
        assertEquals(Reason.OTHER_TRANSPORT, refusedFor("vless://" + ID + "@node.example.org:443?type=grpc&flow=x&allowInsecure=1"));
        assertEquals(Reason.NO_TLS, refusedFor("vless://" + ID + "@node.example.org:443?flow=xtls-rprx-vision"));
        assertEquals(Reason.FLOW, refusedFor(BASE + "&flow=x&encryption=aes&allowInsecure=1"));
        assertEquals(Reason.INSECURE_CERTIFICATE, refusedFor("vless://" + ID + "@node.example.org:443?security=tls&allowInsecure=1"));
    }

    @Test
    void malformedLinksAreNotCountedAsAnyReason() {
        String[] bad = {
            "vless://203.0.113.7:443?security=tls&sni=example.org", // no id
            "vless://not-a-uuid@203.0.113.7:443?security=tls&sni=example.org",
            "vless://" + ID + "@203.0.113.7?security=tls&sni=example.org", // no port
            "vless://" + ID + "@203.0.113.7:0?security=tls&sni=example.org",
            "vless://" + ID + "@203.0.113.7:99999?security=tls&sni=example.org",
            "trojan://pw@203.0.113.7:443",
        };
        for (String link : bad) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> VlessNode.parse(link), link);
            assertFalse(e instanceof VlessRejectedException, link);
        }
    }

    @Test
    void anOversizedLinkIsRefusedAndDisplayTextIsCleaned() {
        assertThrows(IllegalArgumentException.class, () -> VlessNode.parse(BASE + "#" + "a".repeat(NodeUri.MAX_LINK)));

        VlessNode n = VlessNode.parse(BASE + "#%E2%80%AEevil%0Aname" + "x".repeat(200));

        assertFalse(n.name.contains("\n"));
        assertFalse(n.name.contains("\u202E"));
        assertEquals(100, n.name.length());
    }

    @Test
    void aWebSocketLinkKeepsItsPathAndHostHeader() {
        VlessNode n = VlessNode.parse(BASE + "&type=ws&host=cdn.example.org&path=%2Fchat%3Fa%3Db");

        assertTrue(n.webSocket);
        assertEquals("cdn.example.org", n.wsHost);
        assertEquals("/chat?a=b", n.wsPath);
    }

    @Test
    void aWebSocketLinkWithoutPathOrHostUsesRootAndTheServerNameLater() {
        VlessNode n = VlessNode.parse(BASE + "&type=ws");

        assertEquals("/", n.wsPath);
        assertEquals("", n.wsHost);
        assertEquals("/p", VlessNode.parse(BASE + "&type=ws&path=p").wsPath);
    }

    @Test
    void aWebSocketNodeComesBackFromToUriUnchanged() {
        VlessNode n = VlessNode.parse(BASE + "&type=ws&host=cdn.example.org&path=%2Fchat%3Fa%3Db#n");

        VlessNode back = (VlessNode) NodeUri.parse(n.toUri());

        assertEquals(n.toUri(), back.toUri());
        assertTrue(back.webSocket);
        assertEquals("/chat?a=b", back.wsPath);
        assertEquals("cdn.example.org", back.wsHost);
        assertFalse(VlessNode.parse(BASE).webSocket);
    }

    @Test
    void earlyDataIsRefusedWhereverItIsAsked() {
        assertEquals(Reason.EARLY_DATA, refusedFor(BASE + "&type=ws&path=%2Fws%3Fed%3D2048"));
        assertEquals(Reason.EARLY_DATA, refusedFor(BASE + "&type=ws&ed=2048"));
        assertEquals(Reason.EARLY_DATA, refusedFor(BASE + "&type=ws&max-early-data=2048"));
        assertEquals("/ws?ed=0", VlessNode.parse(BASE + "&type=ws&path=%2Fws%3Fed%3D0").wsPath);
    }

    @Test
    void aPathOrHostThatCouldInjectHeadersIsMalformedNotAccepted() {
        for (String bad : new String[] {"&path=%2Fa%20b", "&path=%2Fa%0D%0AX%3A1", "&path=%2F%C3%A9", "&host=a.example.org%0D%0AX%3A1",
                "&host=a%20b"}) {
            IllegalArgumentException e = assertThrows(IllegalArgumentException.class,
                    () -> VlessNode.parse(BASE + "&type=ws" + bad), bad);
            assertFalse(e instanceof VlessRejectedException, bad);
        }
    }
}
