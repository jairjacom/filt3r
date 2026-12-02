package com.bridge.filt3r.core.nodes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

/** A cancelled test round frees whoever waits for it at once, even while a probe is stuck in a read that cannot be interrupted. */
class NodeTesterRoundTest {

    /** A probe that sits in an uninterruptible wait, like a socket read, until released. */
    private static final class StuckProbe implements NodeProbe {
        final CountDownLatch entered = new CountDownLatch(2);
        final CountDownLatch release = new CountDownLatch(1);

        @Override
        public long test(Node node) throws IOException {
            entered.countDown();
            boolean interrupted = false;
            while (true) {
                try {
                    release.await();
                    break;
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
            throw new IOException("released");
        }

        @Override
        public boolean works(Node node) {
            return false;
        }
    }

    @Test
    void cancellingARoundEndsTheWaitForTheFirstAnswerAndForTheEnd() throws Exception {
        NodeManager manager = new NodeManager(n -> { });
        List<Node> nodes = List.of(TestSupport.node("a.example"), TestSupport.node("b.example"));
        manager.setNodes(nodes);
        StuckProbe probe = new StuckProbe();
        NodeTester.Round round = NodeTester.start(manager, nodes, 2, probe);
        try {
            assertTrue(probe.entered.await(5, TimeUnit.SECONDS));
            CompletableFuture<Boolean> first = CompletableFuture.supplyAsync(() -> round.awaitFirstSuccess(1000));
            CompletableFuture<Void> done = CompletableFuture.runAsync(round::awaitDone);

            round.cancel();

            assertFalse(first.get(5, TimeUnit.SECONDS));
            done.get(5, TimeUnit.SECONDS);
        } finally {
            probe.release.countDown();
        }
    }

    /** Answers or fails only after release: node a works, node b fails with a certificate-type error. */
    private static final class LateProbe implements NodeProbe {
        final CountDownLatch entered = new CountDownLatch(2);
        final CountDownLatch release = new CountDownLatch(1);
        final CountDownLatch leaving = new CountDownLatch(2);

        private static final class BadCertificate extends PermanentNodeException {
            BadCertificate() {
                super("certificate check failed", null);
            }
        }

        @Override
        public long test(Node node) throws IOException {
            entered.countDown();
            boolean interrupted = false;
            while (true) {
                try {
                    release.await();
                    break;
                } catch (InterruptedException e) {
                    interrupted = true;
                }
            }
            leaving.countDown();
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
            if (node.host.equals("a.example")) {
                return 100;
            }
            throw new BadCertificate();
        }

        @Override
        public boolean works(Node node) {
            return false;
        }
    }

    @Test
    void aProbeThatFinishesAfterTheCancelRecordsNothing() throws Exception {
        NodeManager manager = new NodeManager(n -> { });
        List<Node> nodes = List.of(TestSupport.node("a.example"), TestSupport.node("b.example"));
        manager.setNodes(nodes);
        LateProbe probe = new LateProbe();
        NodeTester.Round round = NodeTester.start(manager, nodes, 2, probe);
        assertTrue(probe.entered.await(5, TimeUnit.SECONDS));

        round.cancel();
        probe.release.countDown();
        assertTrue(probe.leaving.await(5, TimeUnit.SECONDS));
        Thread.sleep(300); // the probes' threads now run their recording code, if they still do

        assertNull(manager.current(), "a success of a cancelled round must not be recorded");
        assertEquals(0, manager.blacklistedCount(), "a failure of a cancelled round must not be recorded");
        assertEquals(0, manager.lastRoundMs());
    }
}
