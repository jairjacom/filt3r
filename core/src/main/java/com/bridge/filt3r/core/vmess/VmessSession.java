package com.bridge.filt3r.core.vmess;

import static com.bridge.filt3r.core.vmess.VmessKdf.ascii;
import static com.bridge.filt3r.core.vmess.VmessKdf.kdf;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Random;
import java.util.zip.CRC32;

import javax.crypto.AEADBadTagException;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * The cryptography of one VMess AEAD connection, client side (https://www.v2fly.org/en_US/developer/protocols/vmess.html,
 * v2fly docs; reimplemented from the description). Request: authentication id, AEAD-sealed header length and header,
 * then the data as chunks. Options sent: standard chunk stream only (no masking, no padding, no authenticated
 * length), so every chunk is a 2-byte length and the sealed data. Not thread safe per direction.
 */
final class VmessSession {

    static final int TAG = 16;
    /** Largest chunk the format allows: 2^14 bytes including the tag. */
    static final int MAX_CHUNK = 1 << 14;

    private static final int VERSION = 1;
    private static final int OPT_STANDARD = 0x01;
    private static final int CMD_TCP = 1;
    private static final int ATYP_IPV4 = 1;
    private static final int ATYP_IPV6 = 3;
    private static final int HEADER_NONCE = 8;

    private final byte[] cmdKey;
    private final VmessCipher cipher;
    private final byte[] requestKey = new byte[16];
    private final byte[] requestIv = new byte[16];
    private final byte[] responseKey;
    private final byte[] responseIv;
    private final int responseV;
    private final Random random;

    VmessSession(byte[] cmdKey, VmessCipher cipher, Random random) {
        this.cmdKey = cmdKey;
        this.cipher = cipher;
        this.random = random;
        random.nextBytes(requestKey);
        random.nextBytes(requestIv);
        this.responseV = random.nextInt(256);
        this.responseKey = Arrays.copyOf(sha256(requestKey), 16);
        this.responseIv = Arrays.copyOf(sha256(requestIv), 16);
    }

    /** Authentication id, sealed length, nonce and sealed header, ready to send before the first chunk. */
    byte[] requestHeader(InetAddress destination, int port, long epochSeconds) throws IOException {
        byte[] plain = plainHeader(destination, port);
        byte[] eauid = authId(epochSeconds);
        byte[] nonce = new byte[HEADER_NONCE];
        random.nextBytes(nonce);
        return seal(eauid, nonce, plain);
    }

    /** The request header fields followed by their FNV-1a check. */
    private byte[] plainHeader(InetAddress destination, int port) {
        byte[] ip = destination.getAddress();
        ByteArrayOutputStream h = new ByteArrayOutputStream(64);
        h.write(VERSION);
        h.writeBytes(requestIv);
        h.writeBytes(requestKey);
        h.write(responseV);
        h.write(OPT_STANDARD);
        h.write(cipher.securityId); // margin 0 in the high nibble
        h.write(0); // reserved
        h.write(CMD_TCP);
        h.write(port >> 8);
        h.write(port);
        h.write(ip.length == 4 ? ATYP_IPV4 : ATYP_IPV6);
        h.writeBytes(ip);
        byte[] fields = h.toByteArray();
        int fnv = fnv1a(fields);
        byte[] plain = Arrays.copyOf(fields, fields.length + 4);
        plain[fields.length] = (byte) (fnv >>> 24);
        plain[fields.length + 1] = (byte) (fnv >>> 16);
        plain[fields.length + 2] = (byte) (fnv >>> 8);
        plain[fields.length + 3] = (byte) fnv;
        return plain;
    }

    /** The encrypted authentication id: time, 4 random bytes and a CRC32, sealed with the AES-ECB id key. */
    private byte[] authId(long epochSeconds) throws IOException {
        byte[] auth = new byte[16];
        for (int i = 0; i < 8; i++) {
            auth[i] = (byte) (epochSeconds >>> (56 - 8 * i));
        }
        byte[] rand = new byte[4];
        random.nextBytes(rand);
        System.arraycopy(rand, 0, auth, 8, 4);
        CRC32 crc = new CRC32();
        crc.update(auth, 0, 12);
        long c = crc.getValue();
        auth[12] = (byte) (c >>> 24);
        auth[13] = (byte) (c >>> 16);
        auth[14] = (byte) (c >>> 8);
        auth[15] = (byte) c;
        return aesEcb(kdf(16, cmdKey, ascii("AES Auth ID Encryption")), auth);
    }

    /** The wire bytes: authentication id, sealed length, nonce, sealed header. */
    private byte[] seal(byte[] eauid, byte[] nonce, byte[] plain) throws IOException {
        byte[] lengthPlain = {(byte) (plain.length >> 8), (byte) plain.length};
        byte[] sealedLength = gcm(true, kdf(16, cmdKey, ascii("VMess Header AEAD Key_Length"), eauid, nonce),
                kdf(12, cmdKey, ascii("VMess Header AEAD Nonce_Length"), eauid, nonce), eauid, lengthPlain);
        byte[] sealedHeader = gcm(true, kdf(16, cmdKey, ascii("VMess Header AEAD Key"), eauid, nonce),
                kdf(12, cmdKey, ascii("VMess Header AEAD Nonce"), eauid, nonce), eauid, plain);
        byte[] out = new byte[eauid.length + sealedLength.length + nonce.length + sealedHeader.length];
        int at = 0;
        for (byte[] part : new byte[][] {eauid, sealedLength, nonce, sealedHeader}) {
            System.arraycopy(part, 0, out, at, part.length);
            at += part.length;
        }
        return out;
    }

    /**
     * Reads and checks the server's response header (sealed length, sealed header). Called when the first reply
     * byte is wanted, since the server sends it together with the first data.
     *
     * @return false if the stream ended before any byte
     * @throws IOException if the header does not authenticate, or its check byte is not ours
     */
    boolean readResponseHeader(InputStream in) throws IOException {
        byte[] sealedLength = new byte[2 + TAG];
        int first = in.read(sealedLength, 0, sealedLength.length);
        if (first < 0) {
            return false;
        }
        readFully(in, sealedLength, first, sealedLength.length - first);
        byte[] length = gcm(false, kdf(16, responseKey, ascii("AEAD Resp Header Len Key")),
                kdf(12, responseIv, ascii("AEAD Resp Header Len IV")), null, sealedLength);
        int size = ((length[0] & 0xFF) << 8) | (length[1] & 0xFF);
        byte[] sealedHeader = new byte[size + TAG];
        readFully(in, sealedHeader, 0, sealedHeader.length);
        byte[] header = gcm(false, kdf(16, responseKey, ascii("AEAD Resp Header Key")),
                kdf(12, responseIv, ascii("AEAD Resp Header IV")), null, sealedHeader);
        if (header.length < 4 || (header[0] & 0xFF) != responseV) {
            throw new IOException("vmess: reply header check byte does not match");
        }
        return true;
    }

    ChunkCipher requestChunks() {
        return new ChunkCipher(cipher, requestKey, requestIv);
    }

    ChunkCipher responseChunks() {
        return new ChunkCipher(cipher, responseKey, responseIv);
    }

    /** One direction of the chunk stream: the nonce is a 2-byte big-endian chunk counter and bytes 2..12 of the iv. */
    static final class ChunkCipher {

        private final boolean chacha;
        private final SecretKeySpec key;
        private final byte[] nonce = new byte[12];
        private final Cipher cipher;
        private int counter;

        ChunkCipher(VmessCipher suite, byte[] bodyKey, byte[] iv) {
            this.chacha = suite == VmessCipher.CHACHA20_POLY1305;
            try {
                if (chacha) {
                    byte[] first = md5(bodyKey);
                    byte[] key32 = new byte[32];
                    System.arraycopy(first, 0, key32, 0, 16);
                    System.arraycopy(md5(first), 0, key32, 16, 16);
                    this.key = new SecretKeySpec(key32, "ChaCha20");
                    this.cipher = Cipher.getInstance("ChaCha20-Poly1305");
                } else {
                    this.key = new SecretKeySpec(bodyKey, "AES");
                    this.cipher = Cipher.getInstance("AES/GCM/NoPadding");
                }
            } catch (GeneralSecurityException e) {
                throw new IllegalStateException(e);
            }
            System.arraycopy(iv, 2, nonce, 2, 10);
        }

        /** Seals {@code len} bytes into {@code out} at {@code outOff}: ciphertext, then the 16-byte tag. */
        void sealInto(byte[] plain, int off, int len, byte[] out, int outOff) throws IOException {
            run(Cipher.ENCRYPT_MODE, plain, off, len, out, outOff);
        }

        /**
         * Opens {@code len} bytes (ciphertext and tag) into {@code out}.
         *
         * @return the number of plaintext bytes written
         * @throws IOException if the chunk does not authenticate
         */
        int openInto(byte[] data, int off, int len, byte[] out) throws IOException {
            return run(Cipher.DECRYPT_MODE, data, off, len, out, 0);
        }

        private int run(int mode, byte[] in, int off, int len, byte[] out, int outOff) throws IOException {
            // The counter is 16 bits on the wire. Receiving wraps with the server; sending stops instead, because
            // a repeated nonce under one key breaks AES-GCM and ChaCha20-Poly1305. The caller reconnects.
            if (mode == Cipher.ENCRYPT_MODE && counter > 0xFFFF) {
                throw new IOException("vmess: 65536 chunks sent on one connection, the nonce would repeat");
            }
            nonce[0] = (byte) (counter >> 8);
            nonce[1] = (byte) counter;
            counter++;
            try {
                cipher.init(mode, key, chacha ? new IvParameterSpec(nonce) : new GCMParameterSpec(TAG * 8, nonce));
                return cipher.doFinal(in, off, len, out, outOff);
            } catch (AEADBadTagException e) {
                throw new IOException("vmess: chunk failed authentication", e);
            } catch (GeneralSecurityException e) {
                throw new IOException("vmess: chunk cipher failed", e);
            }
        }
    }

    static void readFully(InputStream in, byte[] buf, int off, int len) throws IOException {
        while (len > 0) {
            int n = in.read(buf, off, len);
            if (n < 0) {
                throw new EOFException("vmess: stream cut short");
            }
            off += n;
            len -= n;
        }
    }

    private static int fnv1a(byte[] data) {
        int hash = 0x811c9dc5;
        for (byte b : data) {
            hash ^= b & 0xFF;
            hash *= 0x01000193;
        }
        return hash;
    }

    private static byte[] gcm(boolean encrypt, byte[] key, byte[] nonce, byte[] aad, byte[] data) throws IOException {
        try {
            Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
            c.init(encrypt ? Cipher.ENCRYPT_MODE : Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(TAG * 8, nonce));
            if (aad != null) {
                c.updateAAD(aad);
            }
            return c.doFinal(data);
        } catch (AEADBadTagException e) {
            throw new IOException("vmess: header failed authentication", e);
        } catch (GeneralSecurityException e) {
            throw new IOException("vmess: header cipher failed", e);
        }
    }

    private static byte[] aesEcb(byte[] key, byte[] block) throws IOException {
        try {
            Cipher c = Cipher.getInstance("AES/ECB/NoPadding");
            c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"));
            return c.doFinal(block);
        } catch (GeneralSecurityException e) {
            throw new IOException("vmess: auth id cipher failed", e);
        }
    }

    private static byte[] sha256(byte[] data) {
        return digest("SHA-256", data);
    }

    private static byte[] md5(byte[] data) {
        return digest("MD5", data);
    }

    private static byte[] digest(String algorithm, byte[] data) {
        try {
            return MessageDigest.getInstance(algorithm).digest(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
