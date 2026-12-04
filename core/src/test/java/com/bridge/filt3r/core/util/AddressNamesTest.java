package com.bridge.filt3r.core.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

/** The app-independent memory of "which name was answered for this IP": it speaks only when it is sure. */
class AddressNamesTest {

    private static final String IP = "203.0.113.7";

    private final AtomicLong now = new AtomicLong(0);
    private final AddressNames names = new AddressNames(now::get);

    @Test
    void anAnsweredNameAndItsOneAskingAppComeBack() {
        names.note(IP, "shop.example", "org.example.chrome", "Chrome");

        AddressNames.Hint hint = names.find(IP);
        assertEquals("shop.example", hint.name);
        assertEquals("org.example.chrome", hint.appKey);
        assertEquals("Chrome", hint.appLabel);
        assertNull(names.find("203.0.113.8"));
    }

    @Test
    void twoDifferentNamesForOneAddressLeaveNoName() {
        // a CDN address: showing either site would be a guess that is often wrong
        names.note(IP, "a.example", "org.example.chrome", "Chrome");
        names.note(IP, "b.example", "org.example.chrome", "Chrome");

        AddressNames.Hint hint = names.find(IP);
        assertNull(hint.name);
        assertEquals("org.example.chrome", hint.appKey);
    }

    @Test
    void twoDifferentAppsForOneAddressLeaveNoApp() {
        names.note(IP, "shop.example", "org.example.chrome", "Chrome");
        names.note(IP, "shop.example", "org.example.mail", "Mail");

        AddressNames.Hint hint = names.find(IP);
        assertEquals("shop.example", hint.name);
        assertNull(hint.appKey);
        assertNull(hint.appLabel);
    }

    @Test
    void aMemoryWithNeitherAUsableNameNorAnAppSaysNothing() {
        names.note(IP, "a.example", "org.example.chrome", "Chrome");
        names.note(IP, "b.example", "org.example.mail", "Mail");

        assertNull(names.find(IP));
    }

    @Test
    void anAnswerForAnUnknownOwnerGivesANameButNoApp() {
        names.note(IP, "shop.example", null, null);

        AddressNames.Hint hint = names.find(IP);
        assertEquals("shop.example", hint.name);
        assertNull(hint.appKey);
    }

    @Test
    void anAnswerForAnUnknownOwnerDoesNotEraseTheAppAlreadyRemembered() {
        names.note(IP, "shop.example", "org.example.chrome", "Chrome");
        names.note(IP, "shop.example", null, null);

        assertEquals("org.example.chrome", names.find(IP).appKey);
    }

    @Test
    void everythingIsForgottenTenMinutesAfterTheLastAnswer() {
        names.note(IP, "shop.example", "a", "A");

        now.set(599_999);
        assertNotNull(names.find(IP));
        now.set(600_000);
        assertNull(names.find(IP));

        // an old disagreement does not outlive its ten minutes
        names.note(IP, "x.example", "a", "A");
        now.set(1_300_000);
        names.note(IP, "y.example", "b", "B");
        AddressNames.Hint fresh = names.find(IP);
        assertEquals("y.example", fresh.name);
        assertEquals("b", fresh.appKey);
    }

    @Test
    void aDisagreementClearsTenMinutesAfterItHappenedEvenWhileTheAddressIsStillAsked() {
        names.note(IP, "x.example", "a", "A");
        now.set(300_000);
        names.note(IP, "y.example", "b", "B"); // the disagreement
        now.set(899_999);
        names.note(IP, "y.example", "b", "B");
        assertNull(names.find(IP)); // still inside its ten minutes

        now.set(900_000);
        names.note(IP, "y.example", "b", "B");
        AddressNames.Hint hint = names.find(IP);
        assertEquals("y.example", hint.name);
        assertEquals("b", hint.appKey);
    }

    @Test
    void atTwoThousandAddressesTheLongestUnansweredOneGoesFirst() {
        for (int i = 0; i < 2000; i++) {
            names.note("ip" + i, "name" + i, "a", "A");
        }
        names.note("ip0", "name0", "a", "A"); // answered again: now the newest
        names.note("ip2000", "name2000", "a", "A");

        assertEquals("name0", names.find("ip0").name);
        assertNull(names.find("ip1"));
        assertEquals("name2000", names.find("ip2000").name);
    }
}
