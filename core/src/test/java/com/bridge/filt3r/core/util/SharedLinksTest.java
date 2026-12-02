package com.bridge.filt3r.core.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

class SharedLinksTest {

    @Test
    void aDottedCapitalIBeforeTheLinkDoesNotShiftTheCut() {
        // Lowercased, "\u0130" becomes two chars, so offsets taken from a lowercased copy slide by one each.
        assertEquals("vmess://abc", SharedLinks.firstLink("\u0130\u0130\u0130 vmess://abc"));
        assertEquals("ss://YWJj@1.2.3.4:5#n", SharedLinks.firstLink("\u0130stanbul ss://YWJj@1.2.3.4:5#n now"));
    }

    @Test
    void aNodeLinkWinsOverAnEarlierWebLinkAndPunctuationIsCut() {
        assertEquals("trojan://p@1.2.3.4:443", SharedLinks.firstLink("see https://t.me/x then (trojan://p@1.2.3.4:443)."));
    }

    @Test
    void ssInsideVlessIsNotTakenAsSs() {
        assertEquals("vless://u@1.2.3.4:443", SharedLinks.firstLink("vless://u@1.2.3.4:443"));
    }

    @Test
    void schemeMatchesInAnyCaseAndNoLinkGivesNull() {
        assertEquals("HTTPS://example.com/a", SharedLinks.firstLink("go HTTPS://example.com/a"));
        assertNull(SharedLinks.firstLink("nothing here"));
        assertNull(SharedLinks.firstLink(null));
    }
}
