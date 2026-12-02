package com.bridge.filt3r.core.socks;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.DataInputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Test;

/**
 * Any app on the phone can open connections to the bridge port. Each one used to get a thread before it had logged
 * in, with no limit, so a flood of silent connections could exhaust the process. Connections beyond the limit are
 * now closed at once, and the bridge serves real flows again as soon as the silent ones are gone.
 */
class Socks5BridgeHandshakeFloodTest {

    private static final byte[] OUR_DNS = {10, 0, 0, 2};
    private static final byte[] DESTINATION = {(byte) 198, 51, 100, 7};
    private static final InetAddress LOOPBACK = InetAddress.getLoopbackAddress();

    @Test
    void connectionsBeyondTheLimitAreClosedAtOnceAndARealFlowWorksAfterwards() throws Exception {
        Socks5Bridge bridge = new Socks5Bridge(OUR_DNS, (client, query) -> new byte[0], (address, port, timeoutMs) -> {
            throw new IOException("no node in this test");
        }, null, () -> false);
        bridge.start();
        List<Socket> silent = new ArrayList<>();
        try {
            int extra = 20;
            for (int i = 0; i < Socks5Bridge.MAX_PENDING_HANDSHAKES + extra; i++) {
                Socket s = new Socket(LOOPBACK, bridge.getPort());
                s.setSoTimeout(1_500);
                silent.add(s);
            }
            // The bridge accepts in connection order: the first ones wait for their login, the last ones are over the limit.
            for (Socket s : silent.subList(silent.size() - extra, silent.size())) {
                assertTrue(closedByBridge(s), "a connection over the limit is closed at once");
            }
            Socket firstOne = silent.get(0);
            firstOne.setSoTimeout(200);
            assertThrows(SocketTimeoutException.class, () -> firstOne.getInputStream().read(),
                    "a connection within the limit waits for its login");

            for (Socket s : silent) {
                s.close();
            }
            // The silent ones are gone; a real login must be served (the dialer refuses, which answers with a failure).
            try (Socket real = loginAfterFlood(bridge)) {
                byte[] reply = new byte[10];
                new DataInputStream(real.getInputStream()).readFully(reply);
                assertTrue(reply[1] != 0, "the bridge answered the CONNECT");
            }
        } finally {
            for (Socket s : silent) {
                s.close();
            }
            bridge.stop();
        }
    }

    private static boolean closedByBridge(Socket s) {
        try {
            return s.getInputStream().read() < 0;
        } catch (SocketTimeoutException e) {
            return false;
        } catch (IOException e) {
            return true; // reset by the bridge
        }
    }

    /** Logs in and sends a CONNECT; retries for a few seconds, as the bridge frees a slot once it sees each silent connection close. */
    private static Socket loginAfterFlood(Socks5Bridge bridge) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (true) {
            Socket s = new Socket(LOOPBACK, bridge.getPort());
            s.setSoTimeout(2_000);
            try {
                OutputStream out = s.getOutputStream();
                DataInputStream in = new DataInputStream(s.getInputStream());
                out.write(new byte[] {5, 1, 2});
                in.readFully(new byte[2]);
                byte[] user = bridge.getUsername().getBytes(StandardCharsets.US_ASCII);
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
                return s;
            } catch (IOException e) {
                s.close();
                if (System.nanoTime() > deadline) {
                    throw e;
                }
                Thread.sleep(50);
            }
        }
    }
}
