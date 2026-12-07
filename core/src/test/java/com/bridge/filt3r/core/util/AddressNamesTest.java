package com.bridge.filt3r.core.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.ArrayList;
import java.util.List;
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
        assertEquals(1, hint.askers.size());
        assertEquals("org.example.chrome", hint.askers.get(0).key);
        assertEquals("Chrome", hint.askers.get(0).label);
        assertEquals(0, hint.askers.get(0).ageMs);
        assertNull(names.find("203.0.113.8"));
    }

    @Test
    void twoDifferentNamesForOneAddressLeaveNoName() {
        // a CDN address: showing either site would be a guess that is often wrong
        names.note(IP, "a.example", "org.example.chrome", "Chrome");
        names.note(IP, "b.example", "org.example.chrome", "Chrome");

        AddressNames.Hint hint = names.find(IP);
        assertNull(hint.name);
        assertEquals("org.example.chrome", hint.askers.get(0).key);
    }

    @Test
    void appsThatAskedForOneAddressAreAllListedNewestFirstWithHowLongBefore() {
        names.note(IP, "shop.example", "org.example.chrome", "Chrome");
        now.set(120_000);
        names.note(IP, "shop.example", "org.example.mail", "Mail");
        now.set(180_000);

        AddressNames.Hint hint = names.find(IP);
        assertEquals("shop.example", hint.name);
        assertEquals(2, hint.askers.size());
        assertEquals("org.example.mail", hint.askers.get(0).key);
        assertEquals("Mail", hint.askers.get(0).label);
        assertEquals(60_000, hint.askers.get(0).ageMs);
        assertEquals("org.example.chrome", hint.askers.get(1).key);
        assertEquals(180_000, hint.askers.get(1).ageMs);
    }

    @Test
    void onlyTheThreeNewestAskersAreKeptAndAskingAgainMakesAnAppTheNewest() {
        names.note(IP, "shop.example", "a", "A");
        names.note(IP, "shop.example", "b", "B");
        names.note(IP, "shop.example", "c", "C");
        names.note(IP, "shop.example", "a", "A"); // a again
        names.note(IP, "shop.example", "d", "D"); // pushes out the oldest, b

        List<String> keys = new ArrayList<>();
        for (AddressNames.Asker asker : names.find(IP).askers) {
            keys.add(asker.key);
        }
        assertEquals(List.of("d", "a", "c"), keys);
    }

    @Test
    void anAskerOlderThanTenMinutesDropsOutWhileTheAddressIsStillAnswered() {
        names.note(IP, "shop.example", "old", "Old");
        now.set(400_000);
        names.note(IP, "shop.example", "new", "New");
        now.set(650_000);

        AddressNames.Hint hint = names.find(IP);
        assertEquals(1, hint.askers.size());
        assertEquals("new", hint.askers.get(0).key);
    }

    @Test
    void anAskerStaysUntilItsTenthMinuteAndThenGoesWhileANewerOneStays() {
        names.note(IP, "shop.example", "old", "Old");
        now.set(300_000);
        names.note(IP, "shop.example", "new", "New");

        now.set(599_999);
        assertEquals("new old", names.find(IP).keys());
        now.set(600_000);
        assertEquals("new", names.find(IP).keys());
    }

    @Test
    void twoDifferentNamesAndNoAskerLeaveNothingToSay() {
        names.note(IP, "a.example", null, null);
        names.note(IP, "b.example", null, null);

        assertNull(names.find(IP));
    }

    @Test
    void anAnswerForAnUnknownOwnerGivesANameButNoApp() {
        names.note(IP, "shop.example", null, null);

        AddressNames.Hint hint = names.find(IP);
        assertEquals("shop.example", hint.name);
        assertEquals(0, hint.askers.size());
    }

    @Test
    void anAnswerForAnUnknownOwnerDoesNotEraseTheAppAlreadyRemembered() {
        names.note(IP, "shop.example", "org.example.chrome", "Chrome");
        names.note(IP, "shop.example", null, null);

        assertEquals("org.example.chrome", names.find(IP).askers.get(0).key);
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
        assertEquals(1, fresh.askers.size());
        assertEquals("b", fresh.askers.get(0).key);
    }

    @Test
    void aDisagreementClearsTenMinutesAfterItHappenedEvenWhileTheAddressIsStillAsked() {
        names.note(IP, "x.example", "a", "A");
        now.set(300_000);
        names.note(IP, "y.example", "b", "B"); // the disagreement
        now.set(899_999);
        names.note(IP, "y.example", "b", "B");
        assertNull(names.find(IP).name); // still inside its ten minutes

        now.set(900_000);
        names.note(IP, "y.example", "b", "B");
        AddressNames.Hint hint = names.find(IP);
        assertEquals("y.example", hint.name);
        assertEquals(1, hint.askers.size());
        assertEquals("b", hint.askers.get(0).key);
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
