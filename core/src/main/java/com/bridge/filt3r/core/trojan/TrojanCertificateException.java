package com.bridge.filt3r.core.trojan;

import java.io.IOException;

/**
 * The server's certificate did not pass the check against its server name. This never fixes itself,
 * so a node that throws it is blacklisted at once (ADR 0007).
 */
public final class TrojanCertificateException extends IOException {

    TrojanCertificateException(Throwable cause) {
        super("certificate check failed", cause);
    }
}
