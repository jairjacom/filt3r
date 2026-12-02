package com.bridge.filt3r.core.filter;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

import com.bridge.filt3r.core.util.PatternSequence;

/** A custom answer's address is a literal; text that is not one must never be looked up through the system resolver. */
class CustomAnswerParseTest {

    @Test
    void anIpv4AndAnIpv6LiteralAreStoredUnderTheirOwnRecordType() {
        PatternSequence m = new PatternSequence();
        DNSFilterManager.addCustomIpMapping(m, "a.test", "10.0.0.7");
        DNSFilterManager.addCustomIpMapping(m, "b.test", "2001:db8::7");

        assertArrayEquals(new byte[] {10, 0, 0, 7}, (byte[]) m.match(">4a.test"));
        assertNull(m.match(">6a.test"));
        assertEquals(16, ((byte[]) m.match(">6b.test")).length);
    }

    @Test
    void aHostNameIsNotAnAddress() {
        PatternSequence m = new PatternSequence();
        assertThrows(IllegalArgumentException.class, () -> DNSFilterManager.addCustomIpMapping(m, "a.test", "localhost"));
        assertNull(m.match(">4a.test"));
    }

    @Test
    void malformedLiteralsAreRefused() {
        PatternSequence m = new PatternSequence();
        for (String bad : new String[] {"999.1.1.1", "a:b:c", "1.2.3", "", "fe80::1%eth0", "[::1]"}) {
            assertThrows(IllegalArgumentException.class, () -> DNSFilterManager.addCustomIpMapping(m, "a.test", bad), bad);
        }
    }
}
