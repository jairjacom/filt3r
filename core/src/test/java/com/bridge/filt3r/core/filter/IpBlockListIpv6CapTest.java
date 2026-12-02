package com.bridge.filt3r.core.filter;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

import org.junit.jupiter.api.Test;

/** A hostile list of short IPv6 literals near the 8 MB size cap must not cost hundreds of MB of heap. */
class IpBlockListIpv6CapTest {

    private static IpBlockList parse(int ipv6Lines) throws IOException {
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < ipv6Lines; i++) {
            text.append("2001:db8::").append(Integer.toHexString(i)).append('\n');
        }
        return IpBlockList.parse(new ByteArrayInputStream(text.toString().getBytes(StandardCharsets.US_ASCII)));
    }

    @Test
    void aRealisticNumberOfSingleIpv6AddressesIsKept() throws IOException {
        assertEquals(20_000, parse(20_000).size());
    }

    @Test
    void tooManySingleIpv6AddressesAreRefusedLikeAnyOtherOversizedList() {
        IOException e = assertThrows(IOException.class, () -> parse(200_000));
        assertEquals("IP list has too many entries", e.getMessage());
    }
}
