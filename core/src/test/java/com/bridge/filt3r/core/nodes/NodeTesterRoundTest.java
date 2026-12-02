package com.bridge.filt3r.core.nodes;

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
}
