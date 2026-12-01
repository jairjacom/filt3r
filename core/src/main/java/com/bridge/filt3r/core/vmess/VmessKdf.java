package com.bridge.filt3r.core.vmess;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * The key derivation of VMess AEAD (https://www.v2fly.org/en_US/developer/protocols/vmess.html): nested HMAC-SHA256
 * where each path component adds one layer whose hash function is the HMAC of the layer below. The JDK's HMAC
 * cannot take another HMAC as its hash, so HMAC is written out here over plain digests.
 */
final class VmessKdf {

    private static final int BLOCK = 64; // SHA-256 block size; every layer keeps it
    private static final byte[] KDF_SALT = "VMess AEAD KDF".getBytes(StandardCharsets.US_ASCII);
    private static final byte[] CMD_KEY_SALT = "c48619fe-8f02-49e0-b9e9-edf763e17e21".getBytes(StandardCharsets.US_ASCII);

    private VmessKdf() {
    }

    /** The 16-byte command key of a user id: MD5(uuid bytes + fixed salt). */
    static byte[] cmdKey(byte[] uuid) {
        MessageDigest md5 = digest("MD5");
        md5.update(uuid);
        md5.update(CMD_KEY_SALT);
        return md5.digest();
    }

    /** KDF(key, path...): 32 bytes. */
    static byte[] kdf(byte[] key, byte[]... path) {
        byte[][] salts = new byte[path.length + 1][];
        salts[0] = KDF_SALT;
        System.arraycopy(path, 0, salts, 1, path.length);
        return layer(salts, salts.length, key);
    }

    /** KDF(key, path...) cut to {@code length} bytes. */
    static byte[] kdf(int length, byte[] key, byte[]... path) {
        return java.util.Arrays.copyOf(kdf(key, path), length);
    }

    static byte[] ascii(String text) {
        return text.getBytes(StandardCharsets.US_ASCII);
    }

    /** H_level(data): level 0 is SHA-256; level i is HMAC keyed with salts[i-1] over H_(i-1). */
    private static byte[] layer(byte[][] salts, int level, byte[] data) {
        if (level == 0) {
            return digest("SHA-256").digest(data);
        }
        byte[] key = salts[level - 1];
        if (key.length > BLOCK) {
            key = layer(salts, level - 1, key);
        }
        byte[] inner = new byte[BLOCK + data.length];
        byte[] outerPad = new byte[BLOCK];
        for (int i = 0; i < BLOCK; i++) {
            byte k = i < key.length ? key[i] : 0;
            inner[i] = (byte) (k ^ 0x36);
            outerPad[i] = (byte) (k ^ 0x5c);
        }
        System.arraycopy(data, 0, inner, BLOCK, data.length);
        byte[] innerHash = layer(salts, level - 1, inner);
        byte[] outer = new byte[BLOCK + innerHash.length];
        System.arraycopy(outerPad, 0, outer, 0, BLOCK);
        System.arraycopy(innerHash, 0, outer, BLOCK, innerHash.length);
        return layer(salts, level - 1, outer);
    }

    private static MessageDigest digest(String algorithm) {
        try {
            return MessageDigest.getInstance(algorithm);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
