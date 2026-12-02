package com.bridge.filt3r.core.filter;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.util.List;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import com.bridge.filt3r.core.util.PatternSequence;

/** The running filter: an answer the user removes stops being served at once, also for a name already looked up. */
class CustomAnswerLiveTest {

    @BeforeEach
    void filterIsRunning() {
        DNSFilterManager.publishCustomMappings(new PatternSequence());
    }

    @AfterEach
    void filterStops() {
        DNSFilterManager.publishCustomMappings(null);
    }

    @Test
    void aRemovedAnswerIsNotServedAgainForANameAlreadyLookedUp() {
        DNSFilterManager.applyAnswersLive(List.<String[]>of(new String[] {"a.test", "10.0.0.7"}));
        assertArrayEquals(new byte[] {10, 0, 0, 7}, DNSResolver.customAnswer(">4a.test"));

        DNSFilterManager.applyAnswersLive(List.of());

        assertNull(DNSResolver.customAnswer(">4a.test"));
    }

    @Test
    void aChangedAnswerReplacesTheOldOne() {
        DNSFilterManager.applyAnswersLive(List.<String[]>of(new String[] {"a.test", "10.0.0.7"}));
        DNSResolver.customAnswer(">4a.test");

        DNSFilterManager.applyAnswersLive(List.<String[]>of(new String[] {"a.test", "10.0.0.8"}));

        assertArrayEquals(new byte[] {10, 0, 0, 8}, DNSResolver.customAnswer(">4a.test"));
    }
}
