package com.bridge.filt3r.core.vmess;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.HexFormat;

import org.junit.jupiter.api.Test;

/**
 * Known answers produced by v2fly's own Go code (v2ray-core v5.57.2, proxy/vmess/aead.KDF and the command key of
 * common/protocol), so the nested HMAC here is checked against the real thing and not against itself.
 */
class VmessKdfTest {

    private static final byte[] UUID_BYTES = {(byte) 0xb8, 0x31, 0x38, 0x1d, 0x63, 0x24, 0x4d, 0x53,
            (byte) 0xad, 0x4f, (byte) 0x8c, (byte) 0xda, 0x48, (byte) 0xb3, 0x08, 0x11};

    private static String hex(byte[] b) {
        return HexFormat.of().formatHex(b);
    }

    @Test
    void commandKeyIsMd5OfIdAndFixedSalt() {
        assertEquals("b50d916ac0cec067981af8e5f38a758f", hex(VmessKdf.cmdKey(UUID_BYTES)));
    }

    @Test
    void noPathIsOneHmacLayer() {
        assertEquals("1e3858c2acb5e5338a1569aac055c295a0c0e2738b2d941c4bf461cdc363efb4",
                hex(VmessKdf.kdf(VmessKdf.cmdKey(UUID_BYTES))));
    }

    @Test
    void oneAndThreePathComponents() {
        byte[] cmd = VmessKdf.cmdKey(UUID_BYTES);
        assertEquals("1415ba74ca8b3d041a8f583fb4116315c589ae7b6e81765b601aa166c62871f7",
                hex(VmessKdf.kdf(cmd, VmessKdf.ascii("AES Auth ID Encryption"))));
        assertEquals("4d6e6619c8d7b43d040b265ed2f97c020cbc565ce798bc051591dece6b6f8c0e",
                hex(VmessKdf.kdf(cmd, VmessKdf.ascii("VMess Header AEAD Key"), VmessKdf.ascii("abc"),
                        VmessKdf.ascii("defgh"))));
    }

    @Test
    void pathLongerThanTheBlockIsHashedFirst() {
        byte[] longPath = new byte[100];
        for (int i = 0; i < longPath.length; i++) {
            longPath[i] = (byte) i;
        }
        assertEquals("769ae8e58ad91b92b1b061b0c9fd3c6f33beab271a8868098af654085e75a330",
                hex(VmessKdf.kdf(VmessKdf.cmdKey(UUID_BYTES), longPath)));
    }

    @Test
    void cutLengthIsAPrefixOfTheFullKey() {
        byte[] cmd = VmessKdf.cmdKey(UUID_BYTES);
        assertEquals(hex(VmessKdf.kdf(cmd, VmessKdf.ascii("x"))).substring(0, 24),
                hex(VmessKdf.kdf(12, cmd, VmessKdf.ascii("x"))));
    }
}
