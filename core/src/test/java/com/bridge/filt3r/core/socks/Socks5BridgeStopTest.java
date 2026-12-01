package com.bridge.filt3r.core.socks;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

/**
 * Stopping the bridge runs on the Android main thread. Closing a live TLS node link writes the close_notify, which
 * Android refuses on that thread (NetworkOnMainThreadException killed the app on every Stop with a TLS node
 * connection open). So stop() must hand the closing to another thread and return without waiting for it.
 */
class Socks5BridgeStopTest {

    private static final byte[] OUR_DNS = {10, 0, 0, 2};
    private static final byte[] DESTINATION = {(byte) 198, 51, 100, 7};

    /** A node link that reads nothing until closed, and whose close can be held up like a slow TLS close_notify. */
    private static final class SlowClosingLink implements Link {
        final AtomicReference<Thread> closedOn = new AtomicReference<>();
        final CountDownLatch closeMayFinish = new CountDownLatch(1);
        final CountDownLatch closed = new CountDownLatch(1);

        @Override
        public InputStream in() {
            return new InputStream() {
                @Override
                public int read() throws IOException {
                    try {
                        closed.await();
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    return -1;
                }
            };
        }

        @Override
        public OutputStream out() {
            return OutputStream.nullOutputStream();
        }

        @Override
        public void setReadTimeout(int ms) {
        }

        @Override
        public void shutdownOutput() {
        }

        @Override
        public void close() {
            closedOn.compareAndSet(null, Thread.currentThread());
            try {
                closeMayFinish.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            closed.countDown();
        }
    }

    @Test
    void stopReturnsAtOnceAndClosesTheNodeLinkOnAnotherThread() throws Exception {
        SlowClosingLink link = new SlowClosingLink();
        CountDownLatch dialled = new CountDownLatch(1);
        Dialer dialer = (address, port, timeoutMs) -> {
            dialled.countDown();
            return link;
        };
        Socks5Bridge bridge = new Socks5Bridge(OUR_DNS, (client, query) -> new byte[0], dialer, null, () -> false);
        bridge.start();
        try (Socket s = new Socket(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), bridge.getPort())) {
            s.setSoTimeout(5_000);
            connect(s, bridge);
            assertTrue(dialled.await(5, TimeUnit.SECONDS));

            long start = System.nanoTime();
            bridge.stop(); // the caller stands for the Android main thread
            long tookMs = (System.nanoTime() - start) / 1_000_000;

            assertTrue(tookMs < 1_500, "stop() waited " + tookMs + " ms for a slow node-link close");
            link.closeMayFinish.countDown();
            assertTrue(link.closed.await(5, TimeUnit.SECONDS), "the node link is closed after stop()");
            assertNotSame(Thread.currentThread(), link.closedOn.get(), "the link was closed on the thread that called stop()");
        } finally {
            link.closeMayFinish.countDown();
        }
    }

    @Test
    void stopStillClosesEveryOpenConnection() throws Exception {
        SlowClosingLink link = new SlowClosingLink();
        link.closeMayFinish.countDown();
        Dialer dialer = (address, port, timeoutMs) -> link;
        Socks5Bridge bridge = new Socks5Bridge(OUR_DNS, (client, query) -> new byte[0], dialer, null, () -> false);
        bridge.start();
        try (Socket s = new Socket(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), bridge.getPort())) {
            s.setSoTimeout(5_000);
            connect(s, bridge);
            bridge.stop();
            assertTrue(link.closed.await(5, TimeUnit.SECONDS), "the node link is closed after stop()");
            assertEquals(-1, s.getInputStream().read(), "the app side of the connection ends too");
        }
    }

    /** Greeting, login, CONNECT to the destination; the bridge answers with success once the dialer returned a link. */
    private static void connect(Socket s, Socks5Bridge bridge) throws IOException {
        OutputStream out = s.getOutputStream();
        DataInputStream in = new DataInputStream(s.getInputStream());
        out.write(new byte[] {5, 1, 2});
        in.readFully(new byte[2]);
        byte[] user = (bridge.getUsername() + "#10.0.2.15#40001").getBytes(StandardCharsets.US_ASCII);
        byte[] pass = bridge.getPassword().getBytes(StandardCharsets.US_ASCII);
        out.write(1);
        out.write(user.length);
        out.write(user);
        out.write(pass.length);
        out.write(pass);
        in.readFully(new byte[2]);
        out.write(new byte[] {5, 1, 0, 1});
        out.write(DESTINATION);
        out.write(new byte[] {0x01, (byte) 0xBB});
        out.flush();
        byte[] reply = new byte[10];
        in.readFully(reply);
        assertEquals(0, reply[1], "the connection was accepted");
    }
}
