package com.bridge.filt3r.core.nodes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import com.bridge.filt3r.core.vless.VlessRejectedException;

/** What the user is told about a link that cannot be added is a reason code, whatever the protocol. */
class MalformedLinkTest {

    private static final String UUID = "11111111-2222-3333-4444-555555555555";

    private static void assertMalformed(MalformedLinkException.Reason expected, String link) {
        MalformedLinkException e = assertThrows(MalformedLinkException.class, () -> NodeUri.parse(link), link);
        assertEquals(expected, e.reason(), link);
    }

    @Test
    void malformedLinksCarryAReasonNotAText() {
        assertMalformed(MalformedLinkException.Reason.NOT_A_LINK, "hello");
        assertMalformed(MalformedLinkException.Reason.TOO_LONG, "vless://" + "a".repeat(5000));
        assertMalformed(MalformedLinkException.Reason.MISSING_CREDENTIAL, "trojan://1.2.3.4:443");
        assertMalformed(MalformedLinkException.Reason.BAD_ADDRESS, "trojan://pw@1.2.3.4:99999");
        assertMalformed(MalformedLinkException.Reason.BAD_CREDENTIAL, "vless://not-a-uuid@1.2.3.4:443?security=tls");
        assertMalformed(MalformedLinkException.Reason.BAD_ENCODING, "vless://" + UUID + "%zz@1.2.3.4:443");
        assertMalformed(MalformedLinkException.Reason.BAD_ENCODING, "vmess://!!!");
        assertMalformed(MalformedLinkException.Reason.PLUGIN, "ss://Zm9vOnB3@1.2.3.4:8388?plugin=x");
        assertMalformed(MalformedLinkException.Reason.UNSUPPORTED_METHOD, "ss://Zm9vOnB3@1.2.3.4:8388");
    }

    @Test
    void aReadableLinkTheRulesRefuseIsStillItsOwnKind() {
        NodeRejectedException e = assertThrows(NodeRejectedException.class,
                () -> NodeUri.parse("vless://" + UUID + "@1.2.3.4:443?security=none"));
        assertEquals(VlessRejectedException.Reason.NO_TLS, e.reason());
    }
}
