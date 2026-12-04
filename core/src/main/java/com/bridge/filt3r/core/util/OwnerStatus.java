package com.bridge.filt3r.core.util;

/**
 * Why Android could not name the app of a flow. The code is what a log line stores; the screens map it to words.
 * A flow whose owner is known has no status.
 */
public enum OwnerStatus {
    /** Android no longer had the socket (the app closed it first), so the lookup found nobody. */
    CLOSED("closed"),
    /** Android named uid 0 (root), which it also does for an orphaned socket: the owner is not really known. */
    ROOT("root"),
    /** The lookup threw an error. */
    FAILED("failed"),
    /** The tunnel gave no socket to look up. */
    NO_SOCKET("no_socket");

    private final String code;

    OwnerStatus(String code) {
        this.code = code;
    }

    public String code() {
        return code;
    }

    /** The status with this code; null for an empty or unknown code (a line from an older version, or a damaged one). */
    public static OwnerStatus fromCode(String code) {
        for (OwnerStatus s : values()) {
            if (s.code.equals(code)) {
                return s;
            }
        }
        return null;
    }
}
