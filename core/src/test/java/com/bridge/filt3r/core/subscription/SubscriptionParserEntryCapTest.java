package com.bridge.filt3r.core.subscription;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import org.junit.jupiter.api.Test;

/** A hostile list can hold millions of entries; the parser reads a fixed number and ignores the rest, in every format. */
class SubscriptionParserEntryCapTest {

    private static final int TOO_MANY = SubscriptionParser.MAX_ENTRIES + 2_000;
    private static final String USERINFO = Base64.getUrlEncoder().withoutPadding()
            .encodeToString("aes-256-gcm:secret".getBytes(StandardCharsets.UTF_8));

    /** A distinct address for every index, so none is dropped as a duplicate. */
    private static String host(int i) {
        return "10." + (i / 65536 % 256) + "." + (i / 256 % 256) + "." + (i % 256);
    }

    @Test
    void aLinkListIsReadUpToTheCap() {
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < TOO_MANY; i++) {
            body.append("ss://").append(USERINFO).append('@').append(host(i)).append(":8388\n");
        }
        assertEquals(SubscriptionParser.MAX_ENTRIES, SubscriptionParser.parse(body.toString()).nodes.size());
    }

    @Test
    void aJsonListIsReadUpToTheCap() {
        StringBuilder body = new StringBuilder("[");
        for (int i = 0; i < TOO_MANY; i++) {
            body.append(i == 0 ? "" : ",").append("{\"server\":\"").append(host(i))
                    .append("\",\"server_port\":8388,\"password\":\"p\",\"method\":\"aes-256-gcm\"}");
        }
        body.append(']');
        assertEquals(SubscriptionParser.MAX_ENTRIES, SubscriptionParser.parse(body.toString()).nodes.size());
    }

    @Test
    void aClashFileIsReadUpToTheCap() {
        StringBuilder body = new StringBuilder("proxies:\n");
        for (int i = 0; i < TOO_MANY; i++) {
            body.append("  - {name: n").append(i).append(", type: ss, server: ").append(host(i))
                    .append(", port: 8388, cipher: aes-256-gcm, password: p}\n");
        }
        assertEquals(SubscriptionParser.MAX_ENTRIES, SubscriptionParser.parse(body.toString()).nodes.size());
    }

    @Test
    void linesThatAreNotLinksCountAgainstTheCapToo() {
        StringBuilder body = new StringBuilder();
        for (int i = 0; i < TOO_MANY; i++) {
            body.append("garbage line ").append(i).append("\n");
        }
        body.append("ss://").append(USERINFO).append("@10.9.9.9:8388\n");
        // The one real link is past the cap, so it is never read.
        SubscriptionParser.Result result = SubscriptionParser.parse(body.toString());
        assertEquals(0, result.nodes.size());
    }
}
