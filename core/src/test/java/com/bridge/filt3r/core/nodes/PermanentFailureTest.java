package com.bridge.filt3r.core.nodes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.io.IOException;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A failure that never fixes itself (a bad certificate) blacklists a node at once and for good; other failures take three. */
class PermanentFailureTest {

    private static final class BadCertificate extends PermanentNodeException {
        BadCertificate() {
            super("certificate check failed", null);
        }
    }

    private TestSupport.Clock clock;
    private NodeManager manager;
    private Node a;
    private Node b;

    @BeforeEach
    void setUp() {
        clock = new TestSupport.Clock();
        manager = new NodeManager(n -> { }, clock);
        a = TestSupport.node("a.example");
        b = TestSupport.node("b.example");
        manager.setNodes(List.of(a, b));
        manager.recordTest(a, 100);
        manager.recordTest(b, 300);
        assertSame(a, manager.current());
    }

    @Test
    void aCertificateFailureBlacklistsTheNodeAtOnceAndSwitches() {
        manager.recordFailure(a, "dial failed", new BadCertificate());
        assertSame(b, manager.current());
        assertEquals(1, manager.blacklistedCount());
    }

    @Test
    void theFailureIsFoundInsideAWrappingException() {
        manager.recordFailure(a, "dial failed", new IOException("node unreachable", new BadCertificate()));
        assertEquals(1, manager.blacklistedCount());
    }

    @Test
    void anOrdinaryFailureStillTakesThree() {
        IOException timeout = new IOException("timeout");
        manager.recordFailure(a, "dial failed", timeout);
        manager.recordFailure(a, "dial failed", timeout);
        assertSame(a, manager.current());
        assertEquals(0, manager.blacklistedCount());
        manager.recordFailure(a, "dial failed", timeout);
        assertSame(b, manager.current());
    }

    @Test
    void aCertificateBlacklistingOutlastsTheLongestTimedBackoff() {
        manager.recordFailure(a, "dial failed", new BadCertificate());
        clock.now += NodeManager.BLACKLIST_MAX_MS * 5;
        assertEquals(1, manager.blacklistedCount());
        assertSame(b, manager.current());
    }

    @Test
    void aCertificateBlacklistingEndsAfterTheFixedTimeAndTheNodeIsTestedAgain() {
        manager.recordFailure(a, "dial failed", new BadCertificate());
        clock.now += NodeManager.CERT_BLACKLIST_MS - 1;
        assertEquals(1, manager.blacklistedCount());
        clock.now += 1;
        assertEquals(0, manager.blacklistedCount());
        assertEquals(List.of(a), manager.standbys(1));
    }

    @Test
    void aCertificateBlacklistingEndsWhenTheNetworkComesBackOrChanges() {
        manager.recordFailure(a, "dial failed", new BadCertificate());
        manager.setOnline(false);
        manager.setOnline(true);
        assertEquals(0, manager.blacklistedCount());

        manager.recordFailure(a, "dial failed", new BadCertificate());
        assertEquals(1, manager.blacklistedCount());
        manager.networkChanged();
        assertEquals(0, manager.blacklistedCount());
    }

    @Test
    void aNetworkThatIsNotValidatedOnlyCountsACertificateFailureAsOneStrike() {
        manager.setNetworkValidated(false);
        manager.recordFailure(a, "dial failed", new BadCertificate());
        manager.recordFailure(a, "dial failed", new BadCertificate());
        assertSame(a, manager.current());
        assertEquals(0, manager.blacklistedCount());
        manager.recordFailure(a, "dial failed", new BadCertificate());
        assertSame(b, manager.current());
        clock.now += NodeManager.BLACKLIST_BASE_MS;
        assertEquals(0, manager.blacklistedCount());
    }

    @Test
    void aCertificateFailureCountsAgainOnceTheNetworkIsValidated() {
        manager.setNetworkValidated(false);
        manager.setNetworkValidated(true);
        manager.recordFailure(a, "dial failed", new BadCertificate());
        assertSame(b, manager.current());
    }

    @Test
    void aTimedBlacklistingBecomesPermanentWhenTheCertificateFails() {
        manager.markDead(a);
        manager.recordFailure(a, "standby test failed", new BadCertificate());
        clock.now += NodeManager.BLACKLIST_MAX_MS * 5;
        assertEquals(1, manager.blacklistedCount());
    }

    @Test
    void aSubscriptionUpdateGivesTheNodeAnotherChance() {
        manager.recordFailure(a, "dial failed", new BadCertificate());
        manager.setNodesAfterUpdate(List.of(a, b));
        assertEquals(0, manager.blacklistedCount());
    }

    @Test
    void addingOrRemovingAPastedNodeDoesNotGiveItAnotherChance() {
        manager.recordFailure(a, "dial failed", new BadCertificate());
        manager.setNodes(List.of(a, b, TestSupport.node("c.example")));
        assertEquals(1, manager.blacklistedCount());
        assertSame(b, manager.current());
    }

    @Test
    void aSavedPermanentBlacklistingComesBackOnANewManager() {
        manager.recordFailure(a, "dial failed", new BadCertificate());
        List<String> saved = manager.exportPermanent();
        assertEquals(List.of("a.example:" + a.port), saved);

        NodeManager fresh = new NodeManager(n -> { }, clock);
        fresh.setNodes(List.of(a, b));
        fresh.restorePermanent(saved);
        assertEquals(1, fresh.blacklistedCount());
        fresh.recordTest(b, 300);
        assertSame(b, fresh.current());
    }
}
