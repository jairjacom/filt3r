package com.bridge.filt3r.core.vmess;

import static com.bridge.filt3r.core.vmess.VmessKdf.ascii;
import static com.bridge.filt3r.core.vmess.VmessKdf.kdf;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.zip.CRC32;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * The server half of VMess AEAD, written from the v2fly description for the tests. The same wire format was
 * checked once against v2fly's own Go server (v2ray-core v5.57.2) for both ciphers.
 */
final class VmessTestServer {

    /** What the client's header said. */
    record Request(byte[] iv, byte[] key, int responseV, int option, int security, int command, int port,
            byte[] address, long timestamp) {
    }

    private VmessTestServer() {
    }

    static Request readRequest(InputStream in, byte[] cmdKey) throws IOException {
        byte[] eauid = in.readNBytes(16);
        byte[] auth = crypt(Cipher.DECRYPT_MODE, "AES/ECB/NoPadding", kdf(16, cmdKey, ascii("AES Auth ID Encryption")),
                null, null, eauid);
        CRC32 crc = new CRC32();
        crc.update(auth, 0, 12);
        long want = crc.getValue();
        long got = ((auth[12] & 0xFFL) << 24) | ((auth[13] & 0xFFL) << 16) | ((auth[14] & 0xFFL) << 8) | (auth[15] & 0xFFL);
        if (want != got) {
            throw new IOException("auth id checksum");
        }
        long timestamp = 0;
        for (int i = 0; i < 8; i++) {
            timestamp = (timestamp << 8) | (auth[i] & 0xFF);
        }
        byte[] sealedLength = in.readNBytes(18);
        byte[] nonce = in.readNBytes(8);
        byte[] length = gcm(Cipher.DECRYPT_MODE, kdf(16, cmdKey, ascii("VMess Header AEAD Key_Length"), eauid, nonce),
                kdf(12, cmdKey, ascii("VMess Header AEAD Nonce_Length"), eauid, nonce), eauid, sealedLength);
        int size = ((length[0] & 0xFF) << 8) | (length[1] & 0xFF);
        byte[] header = gcm(Cipher.DECRYPT_MODE, kdf(16, cmdKey, ascii("VMess Header AEAD Key"), eauid, nonce),
                kdf(12, cmdKey, ascii("VMess Header AEAD Nonce"), eauid, nonce), eauid, in.readNBytes(size + 16));
        int fnv = 0x811c9dc5;
        for (int i = 0; i < header.length - 4; i++) {
            fnv = (fnv ^ (header[i] & 0xFF)) * 0x01000193;
        }
        int sent = ((header[header.length - 4] & 0xFF) << 24) | ((header[header.length - 3] & 0xFF) << 16)
                | ((header[header.length - 2] & 0xFF) << 8) | (header[header.length - 1] & 0xFF);
        if (fnv != sent) {
            throw new IOException("header checksum");
        }
        if ((header[0] & 0xFF) != 1) {
            throw new IOException("version " + (header[0] & 0xFF));
        }
        // 1 version, 16 iv, 16 key, 1 V, 1 opt, 1 sec, 1 reserved, 1 cmd, 2 port, 1 address type, address
        int port = ((header[38] & 0xFF) << 8) | (header[39] & 0xFF);
        int addressLength = (header[40] & 0xFF) == 1 ? 4 : 16;
        return new Request(Arrays.copyOfRange(header, 1, 17), Arrays.copyOfRange(header, 17, 33), header[33] & 0xFF,
                header[34] & 0xFF, header[35] & 0x0F, header[37] & 0xFF, port,
                Arrays.copyOfRange(header, 41, 41 + addressLength), timestamp);
    }

    /** The sealed reply header with its check byte, as the server sends it before the first data. */
    static byte[] responseHeader(Request r, int checkByte) throws IOException {
        byte[] key = Arrays.copyOf(sha256(r.key()), 16);
        byte[] iv = Arrays.copyOf(sha256(r.iv()), 16);
        byte[] header = {(byte) checkByte, 0, 0, 0};
        byte[] sealedLength = gcm(Cipher.ENCRYPT_MODE, kdf(16, key, ascii("AEAD Resp Header Len Key")),
                kdf(12, iv, ascii("AEAD Resp Header Len IV")), null, new byte[] {0, (byte) header.length});
        byte[] sealedHeader = gcm(Cipher.ENCRYPT_MODE, kdf(16, key, ascii("AEAD Resp Header Key")),
                kdf(12, iv, ascii("AEAD Resp Header IV")), null, header);
        byte[] out = Arrays.copyOf(sealedLength, sealedLength.length + sealedHeader.length);
        System.arraycopy(sealedHeader, 0, out, sealedLength.length, sealedHeader.length);
        return out;
    }

    static VmessSession.ChunkCipher requestChunks(Request r, VmessCipher cipher) {
        return new VmessSession.ChunkCipher(cipher, r.key(), r.iv());
    }

    static VmessSession.ChunkCipher responseChunks(Request r, VmessCipher cipher) {
        return new VmessSession.ChunkCipher(cipher, Arrays.copyOf(sha256(r.key()), 16),
                Arrays.copyOf(sha256(r.iv()), 16));
    }

    /** Reads one request chunk and returns its data; an empty array is the end chunk. */
    static byte[] readChunk(InputStream in, VmessSession.ChunkCipher cipher) throws IOException {
        byte[] length = in.readNBytes(2);
        int size = ((length[0] & 0xFF) << 8) | (length[1] & 0xFF);
        byte[] out = new byte[size - 16];
        cipher.openInto(in.readNBytes(size), 0, size, out);
        return out;
    }

    static void writeChunk(OutputStream out, VmessSession.ChunkCipher cipher, byte[] data) throws IOException {
        byte[] sealed = new byte[data.length + 16];
        cipher.sealInto(data, 0, data.length, sealed, 0);
        out.write(new byte[] {(byte) (sealed.length >> 8), (byte) sealed.length});
        out.write(sealed);
    }

    private static byte[] gcm(int mode, byte[] key, byte[] nonce, byte[] aad, byte[] data) throws IOException {
        return crypt(mode, "AES/GCM/NoPadding", key, nonce, aad, data);
    }

    private static byte[] crypt(int mode, String transformation, byte[] key, byte[] nonce, byte[] aad, byte[] data)
            throws IOException {
        try {
            Cipher c = Cipher.getInstance(transformation);
            if (nonce == null) {
                c.init(mode, new SecretKeySpec(key, "AES"));
            } else {
                c.init(mode, new SecretKeySpec(key, "AES"), new GCMParameterSpec(128, nonce));
            }
            if (aad != null) {
                c.updateAAD(aad);
            }
            return c.doFinal(data);
        } catch (GeneralSecurityException e) {
            throw new IOException(e);
        }
    }

    private static byte[] sha256(byte[] data) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(data);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }
}
