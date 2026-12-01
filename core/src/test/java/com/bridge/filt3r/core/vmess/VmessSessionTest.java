package com.bridge.filt3r.core.vmess;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetAddress;
import java.util.Arrays;
import java.util.Random;

import org.junit.jupiter.api.Test;

class VmessSessionTest {

    private static final byte[] CMD_KEY = VmessKdf.cmdKey(new byte[] {(byte) 0xb8, 0x31, 0x38, 0x1d, 0x63, 0x24, 0x4d,
            0x53, (byte) 0xad, 0x4f, (byte) 0x8c, (byte) 0xda, 0x48, (byte) 0xb3, 0x08, 0x11});
    private static final long NOW = 1_700_000_000L;

    private static VmessSession session(VmessCipher cipher) {
        return new VmessSession(CMD_KEY, cipher, new Random(7));
    }

    private static VmessTestServer.Request read(byte[] header) throws IOException {
        return VmessTestServer.readRequest(new ByteArrayInputStream(header), CMD_KEY);
    }

    @Test
    void headerCarriesAddressPortTimeAndTheChosenCipher() throws Exception {
        byte[] ip = {(byte) 203, 0, 113, 9};
        VmessTestServer.Request r = read(session(VmessCipher.CHACHA20_POLY1305)
                .requestHeader(InetAddress.getByAddress(ip), 8443, NOW));
        assertEquals(1, r.command());
        assertEquals(8443, r.port());
        assertArrayEquals(ip, r.address());
        assertEquals(NOW, r.timestamp());
        assertEquals(4, r.security());
        assertEquals(1, r.option(), "only the standard chunk stream is asked for");
    }

    @Test
    void headerCarriesAnIpv6Destination() throws Exception {
        InetAddress v6 = InetAddress.getByName("2001:db8::7");
        VmessTestServer.Request r = read(session(VmessCipher.AES_128_GCM).requestHeader(v6, 443, NOW));
        assertArrayEquals(v6.getAddress(), r.address());
        assertEquals(3, r.security());
    }

    @Test
    void aServerWithAnotherUserCannotReadTheHeader() throws Exception {
        byte[] header = session(VmessCipher.AES_128_GCM).requestHeader(InetAddress.getByName("203.0.113.9"), 80, NOW);
        byte[] other = VmessKdf.cmdKey(new byte[16]);
        assertThrows(IOException.class,
                () -> VmessTestServer.readRequest(new ByteArrayInputStream(header), other));
    }

    @Test
    void sendingStopsBeforeTheChunkCounterWrapsButReceivingWrapsWithTheServer() throws Exception {
        for (VmessCipher cipher : VmessCipher.values()) {
            VmessSession s = session(cipher);
            byte[] plain = new byte[1];
            byte[] sealed = new byte[1 + VmessSession.TAG];
            VmessSession.ChunkCipher send = s.requestChunks();
            for (int i = 0; i < 65536; i++) {
                send.sealInto(plain, 0, 1, sealed, 0);
            }
            assertThrows(IOException.class, () -> send.sealInto(plain, 0, 1, sealed, 0));

            // the receiving side of the same cipher keeps working past 65536 chunks, as the server's counter does
            VmessSession.ChunkCipher seal = s.responseChunks();
            VmessSession.ChunkCipher open = s.responseChunks();
            byte[] back = new byte[1];
            for (int i = 0; i < 65537; i++) {
                if (i < 65536) {
                    seal.sealInto(plain, 0, 1, sealed, 0);
                } else {
                    // the server's 65537th chunk reuses counter 0: build it from a fresh cipher
                    s.responseChunks().sealInto(plain, 0, 1, sealed, 0);
                }
                assertEquals(1, open.openInto(sealed, 0, sealed.length, back));
            }
        }
    }

    @Test
    void dataTravelsBothWaysAsChunksForBothCiphers() throws Exception {
        for (VmessCipher cipher : VmessCipher.values()) {
            VmessSession s = session(cipher);
            VmessTestServer.Request r = read(s.requestHeader(InetAddress.getByName("203.0.113.9"), 80, NOW));

            // client to server: a write larger than one chunk is split, then the end chunk
            ByteArrayOutputStream wire = new ByteArrayOutputStream();
            VmessLink.ChunkOutput out = new VmessLink.ChunkOutput(wire, s.requestChunks());
            byte[] big = new byte[40000];
            new Random(3).nextBytes(big);
            out.write(big, 0, big.length);
            out.finish();
            ByteArrayInputStream atServer = new ByteArrayInputStream(wire.toByteArray());
            VmessSession.ChunkCipher serverIn = VmessTestServer.requestChunks(r, cipher);
            ByteArrayOutputStream got = new ByteArrayOutputStream();
            for (byte[] chunk = VmessTestServer.readChunk(atServer, serverIn); chunk.length > 0;
                    chunk = VmessTestServer.readChunk(atServer, serverIn)) {
                assertEquals(true, chunk.length <= VmessSession.MAX_CHUNK - VmessSession.TAG);
                got.write(chunk);
            }
            assertArrayEquals(big, got.toByteArray(), cipher.linkName);

            // server to client: reply header, two chunks, end chunk
            ByteArrayOutputStream reply = new ByteArrayOutputStream();
            reply.write(VmessTestServer.responseHeader(r, r.responseV()));
            VmessSession.ChunkCipher serverOut = VmessTestServer.responseChunks(r, cipher);
            VmessTestServer.writeChunk(reply, serverOut, "echo:".getBytes());
            VmessTestServer.writeChunk(reply, serverOut, "hello".getBytes());
            VmessTestServer.writeChunk(reply, serverOut, new byte[0]);
            VmessLink.ChunkInput in = new VmessLink.ChunkInput(new ByteArrayInputStream(reply.toByteArray()), s);
            assertEquals("echo:hello", new String(in.readAllBytes()), cipher.linkName);
        }
    }

    @Test
    void aReplyWithTheWrongCheckByteIsRejected() throws Exception {
        VmessSession s = session(VmessCipher.AES_128_GCM);
        VmessTestServer.Request r = read(s.requestHeader(InetAddress.getByName("203.0.113.9"), 80, NOW));
        byte[] reply = VmessTestServer.responseHeader(r, (r.responseV() + 1) & 0xFF);
        VmessLink.ChunkInput in = new VmessLink.ChunkInput(new ByteArrayInputStream(reply), s);
        assertThrows(IOException.class, in::read);
    }

    @Test
    void aTamperedChunkIsRejectedForBothCiphers() throws Exception {
        for (VmessCipher cipher : VmessCipher.values()) {
            VmessSession s = session(cipher);
            VmessTestServer.Request r = read(s.requestHeader(InetAddress.getByName("203.0.113.9"), 80, NOW));
            ByteArrayOutputStream reply = new ByteArrayOutputStream();
            reply.write(VmessTestServer.responseHeader(r, r.responseV()));
            VmessTestServer.writeChunk(reply, VmessTestServer.responseChunks(r, cipher), "data".getBytes());
            byte[] bytes = reply.toByteArray();
            bytes[bytes.length - 1] ^= 1;
            VmessLink.ChunkInput in = new VmessLink.ChunkInput(new ByteArrayInputStream(bytes), s);
            assertThrows(IOException.class, in::read, cipher.linkName);
        }
    }

    @Test
    void aStreamThatEndsBetweenChunksReadsAsEndButOneCutInsideAChunkFails() throws Exception {
        VmessSession s = session(VmessCipher.AES_128_GCM);
        VmessTestServer.Request r = read(s.requestHeader(InetAddress.getByName("203.0.113.9"), 80, NOW));
        ByteArrayOutputStream reply = new ByteArrayOutputStream();
        reply.write(VmessTestServer.responseHeader(r, r.responseV()));
        VmessTestServer.writeChunk(reply, VmessTestServer.responseChunks(r, VmessCipher.AES_128_GCM), "data".getBytes());
        byte[] whole = reply.toByteArray();

        VmessLink.ChunkInput clean = new VmessLink.ChunkInput(new ByteArrayInputStream(whole), s);
        assertEquals("data", new String(clean.readAllBytes()));

        VmessLink.ChunkInput cut = new VmessLink.ChunkInput(
                new ByteArrayInputStream(Arrays.copyOf(whole, whole.length - 3)), s);
        assertThrows(EOFException.class, cut::readAllBytes);

        VmessLink.ChunkInput silent = new VmessLink.ChunkInput(new ByteArrayInputStream(new byte[0]), s);
        assertEquals(-1, silent.read(), "the server closed before answering");
    }

    @Test
    void chunkLengthsOutsideTheFormatAreRejected() throws Exception {
        VmessSession s = session(VmessCipher.AES_128_GCM);
        VmessTestServer.Request r = read(s.requestHeader(InetAddress.getByName("203.0.113.9"), 80, NOW));
        for (int size : new int[] {3, VmessSession.MAX_CHUNK + 1}) {
            ByteArrayOutputStream reply = new ByteArrayOutputStream();
            reply.write(VmessTestServer.responseHeader(r, r.responseV()));
            reply.write(new byte[] {(byte) (size >> 8), (byte) size});
            VmessLink.ChunkInput in = new VmessLink.ChunkInput(new ByteArrayInputStream(reply.toByteArray()), s);
            assertThrows(IOException.class, in::read, "size " + size);
        }
    }
}
