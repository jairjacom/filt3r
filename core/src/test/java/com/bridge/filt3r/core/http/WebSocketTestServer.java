package com.bridge.filt3r.core.http;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Base64;

/** The server half of the WebSocket upgrade, for tests of the dialers that run a protocol inside WebSocket. */
public final class WebSocketTestServer {

    private WebSocketTestServer() {
    }

    /**
     * Reads the client's upgrade request one byte at a time (so no frame byte is consumed) and answers it with
     * status 101 and the matching Sec-WebSocket-Accept.
     *
     * @return the request head, request line and headers
     */
    public static String acceptUpgrade(InputStream in, OutputStream out) throws IOException {
        StringBuilder head = new StringBuilder();
        while (!head.toString().endsWith("\r\n\r\n")) {
            int b = in.read();
            if (b < 0) {
                throw new IOException("client closed during the upgrade");
            }
            head.append((char) b);
        }
        String key = null;
        for (String line : head.toString().split("\r\n")) {
            if (line.startsWith("Sec-WebSocket-Key: ")) {
                key = line.substring("Sec-WebSocket-Key: ".length());
            }
        }
        String accept;
        try {
            accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1")
                    .digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII)));
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
        out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        out.flush();
        return head.toString();
    }
}
