package com.bridge.filt3r.core.nodes;

import static org.junit.jupiter.api.Assertions.assertSame;

import java.io.IOException;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Ranking and failover go through the Dialer, so a Trojan node competes with Shadowsocks nodes on its time alone. */
class MixedProtocolNodesTest {

    private NodeManager manager;
    private Node ss;
    private Node trojan;

    @BeforeEach
    void setUp() {
        manager = new NodeManager(n -> { }, new TestSupport.Clock());
        ss = TestSupport.node("203.0.113.1");
        trojan = NodeUri.parse("trojan://pw@203.0.113.2:443?sni=trojan.example.org#t");
        manager.setNodes(List.of(ss, trojan));
    }

    @Test
    void theFasterNodeWinsWhateverItsProtocol() {
        manager.recordTest(ss, 400);
        manager.recordTest(trojan, 120);
        manager.selectBest();
        assertSame(trojan, manager.current());
    }

    @Test
    void failoverGoesFromShadowsocksToTrojanAndBack() {
        manager.recordTest(ss, 100);
        manager.recordTest(trojan, 300);
        assertSame(ss, manager.current());

        IOException timeout = new IOException("timeout");
        for (int i = 0; i < NodeManager.FAILURES_TO_BLACKLIST; i++) {
            manager.recordFailure(ss, "dial failed", timeout);
        }
        assertSame(trojan, manager.current());

        manager.setNodesAfterUpdate(List.of(ss, trojan)); // the next subscription update clears the blacklisting
        manager.recordTest(ss, 100);
        manager.recordTest(trojan, 300);
        for (int i = 0; i < NodeManager.FAILURES_TO_BLACKLIST; i++) {
            manager.recordFailure(trojan, "dial failed", timeout);
        }
        assertSame(ss, manager.current());
    }
}
