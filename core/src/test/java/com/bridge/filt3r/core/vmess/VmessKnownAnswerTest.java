package com.bridge.filt3r.core.vmess;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.net.InetAddress;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Random;

import org.junit.jupiter.api.Test;

/**
 * Bytes pinned from v2fly's own Go code (v2ray-core v5.57.2), so a mistake in both our client and our test server
 * cannot hide. The request headers were produced by this client with fixed seeds and a fixed clock, then accepted by
 * v2fly's server-side decoder (AEAD forced) with the destination, port and cipher below. The chunk bytes come from
 * v2fly's own AEAD and chunk-nonce code for a fixed key and iv.
 */
class VmessKnownAnswerTest {

    private static final byte[] CMD_KEY = VmessKdf.cmdKey(new byte[] {(byte) 0xb8, 0x31, 0x38, 0x1d, 0x63, 0x24, 0x4d,
            0x53, (byte) 0xad, 0x4f, (byte) 0x8c, (byte) 0xda, 0x48, (byte) 0xb3, 0x08, 0x11});
    private static final long NOW = 1_796_088_645L;

    private static String hex(byte[] b) {
        return HexFormat.of().formatHex(b);
    }

    @Test
    void anIpv4RequestHeaderForAesGcmIsTheOneV2flyAccepted() throws Exception {
        byte[] header = new VmessSession(CMD_KEY, VmessCipher.AES_128_GCM, new Random(7))
                .requestHeader(InetAddress.getByName("203.0.113.9"), 8443, NOW);
        assertEquals("a340d329f7db09cfb1a4707972c10b5347be059fd6d08e65f71b76ac5a5f58b72d010016175aa147e1f3f9c0ab45771f"
                + "33b4fdbbf827159d98be09611ee7d69c190612b05d4337a3849e63713c17750107177a0c376355e262a706650000efface"
                + "8bb3cbbd9b602cbd66e8", hex(header));
    }

    @Test
    void anIpv6RequestHeaderForChachaIsTheOneV2flyAccepted() throws Exception {
        byte[] header = new VmessSession(CMD_KEY, VmessCipher.CHACHA20_POLY1305, new Random(8))
                .requestHeader(InetAddress.getByName("2001:db8::7"), 443, NOW);
        assertEquals("8b21477e55ea892b17f682abe5daec8b40703bc3ac906d86307bae3604fa5e36dd2f648f66b7842ed473dc8c968325b4"
                + "34edd38679c08715395fcf75330e542ee1fc35637153f1b99151a13142cf3eaa32a5e21a6be1d06772c06d97c3f735be"
                + "b981506aff423a562c6ed62920d5ef7936fa382d151a5f", hex(header));
    }

    private static final byte[] KEY = HexFormat.of().parseHex("000102030405060708090a0b0c0d0e0f");
    private static final byte[] IV = HexFormat.of().parseHex("101112131415161718191a1b1c1d1e1f");

    private static String sealed(VmessSession.ChunkCipher c, String text) throws Exception {
        byte[] plain = text.getBytes();
        byte[] out = new byte[plain.length + VmessSession.TAG];
        c.sealInto(plain, 0, plain.length, out, 0);
        return hex(out);
    }

    private static byte[] sha256Head(byte[] data) throws Exception {
        return Arrays.copyOf(MessageDigest.getInstance("SHA-256").digest(data), 16);
    }

    @Test
    void aesGcmChunksMatchV2fly() throws Exception {
        VmessSession.ChunkCipher request = new VmessSession.ChunkCipher(VmessCipher.AES_128_GCM, KEY, IV);
        assertEquals("a316c4d586054e854b4a74fc9040de5bd5eb74d177", sealed(request, "hello"));
        assertEquals("40387f89434ee97dd99074bd1202a99f22eba9ce8c", sealed(request, "world"));
        assertEquals("841527decc4faf420d9a660346dd1a99", sealed(request, ""));

        VmessSession.ChunkCipher response = new VmessSession.ChunkCipher(VmessCipher.AES_128_GCM, sha256Head(KEY),
                sha256Head(IV));
        assertEquals("62e34344a95acc03b00c9bed009ca512aff91935ff", sealed(response, "hello"));
        assertEquals("2df810676defe42c9fca09fed89d77bcf493dda41b", sealed(response, "world"));
        assertEquals("910ed6ef5d19b32c05a89a80a5bdc744", sealed(response, ""));
    }

    @Test
    void chachaChunksMatchV2fly() throws Exception {
        VmessSession.ChunkCipher request = new VmessSession.ChunkCipher(VmessCipher.CHACHA20_POLY1305, KEY, IV);
        assertEquals("d7f66656047edbebabfc02352cca6f96fcc82771bc", sealed(request, "hello"));
        assertEquals("dbb86cef3e60338ad4b7e9cb4d3e28cd9e6e73c258", sealed(request, "world"));
        assertEquals("efb4cd2947151b8998fda86a89156277", sealed(request, ""));

        VmessSession.ChunkCipher response = new VmessSession.ChunkCipher(VmessCipher.CHACHA20_POLY1305,
                sha256Head(KEY), sha256Head(IV));
        assertEquals("ea314ea9cfcf32104a43c9c7d64a2d99000455bf3e", sealed(response, "hello"));
        assertEquals("7d20838df7d90023de42435f797cf924fe48b24b16", sealed(response, "world"));
        assertEquals("c9be38897db58b5dc46719637546a6be", sealed(response, ""));
    }
}
