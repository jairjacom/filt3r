package com.bridge.filt3r.core.vmess;

import java.util.Locale;

/** The data ciphers of VMess we speak. {@code auto} in a link becomes AES-128-GCM. */
public enum VmessCipher {
    AES_128_GCM("aes-128-gcm", 3),
    CHACHA20_POLY1305("chacha20-poly1305", 4);

    /** The name in a vmess:// link. */
    public final String linkName;
    /** The "Encryption Sec" value of the request header. */
    final int securityId;

    VmessCipher(String linkName, int securityId) {
        this.linkName = linkName;
        this.securityId = securityId;
    }

    /**
     * @param name a cipher name from a link or Clash file; empty or "auto" means AES-128-GCM
     * @return the cipher, or null for one we do not speak (none, zero, the legacy ones)
     */
    public static VmessCipher fromLinkName(String name) {
        String n = name == null ? "" : name.trim().toLowerCase(Locale.ROOT);
        if (n.isEmpty() || n.equals("auto")) {
            return AES_128_GCM;
        }
        for (VmessCipher c : values()) {
            if (c.linkName.equals(n)) {
                return c;
            }
        }
        return null;
    }
}
