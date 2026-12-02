package com.bridge.filt3r.core.util;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import org.junit.jupiter.api.Test;

/** The custom DNS answers are a PatternSequence: what was removed must stop being served at once. */
class PatternSequenceTest {

    private static final byte[] ANSWER = {10, 0, 0, 7};

    @Test
    void anAnswerIsServedAfterItIsAdded() {
        PatternSequence answers = new PatternSequence();
        answers.addPattern(">4example.test", ANSWER);

        assertArrayEquals(ANSWER, (byte[]) answers.match(">4example.test"));
    }

    @Test
    void aNameLookedUpBeforeClearIsNotServedAfterwards() {
        PatternSequence answers = new PatternSequence();
        answers.addPattern(">4example.test", ANSWER);
        answers.match(">4example.test"); // a real lookup: the result is remembered

        answers.clear();

        assertNull(answers.match(">4example.test"));
    }

    @Test
    void aNameThatHadNoAnswerGetsOneOnceItIsAdded() {
        PatternSequence answers = new PatternSequence();
        assertNull(answers.match(">4example.test")); // remembered as "no answer"

        answers.addPattern(">4example.test", ANSWER);

        assertArrayEquals(ANSWER, (byte[]) answers.match(">4example.test"));
    }

    @Test
    void aRemovedPatternIsNotServedAfterwards() {
        PatternSequence answers = new PatternSequence();
        answers.addPattern(">4example.test", ANSWER);
        answers.match(">4example.test");

        answers.removePattern(">4example.test", ANSWER);

        assertNull(answers.match(">4example.test"));
    }
}
