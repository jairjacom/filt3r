package com.bridge.filt3r.core.http;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.security.cert.CertPathValidatorException;
import java.security.cert.CertificateException;
import java.security.cert.CertificateExpiredException;
import java.security.cert.CertificateNotYetValidException;

import javax.net.ssl.SSLHandshakeException;
import javax.net.ssl.SSLPeerUnverifiedException;

import org.junit.jupiter.api.Test;

/** Only a name mismatch or an untrusted chain is a permanent node failure; a wrong phone clock is not. */
class CertificateFailureTest {

    private static SSLHandshakeException handshake(Throwable cause) {
        SSLHandshakeException e = new SSLHandshakeException("handshake failed");
        e.initCause(cause);
        return e;
    }

    @Test
    void aHostnameMismatchIsPermanent() {
        assertTrue(LinkSocket.isPermanentCertificateFailure(
                handshake(new CertificateException("No subject alternative DNS name matching node.example found"))));
        assertTrue(LinkSocket.isPermanentCertificateFailure(new SSLPeerUnverifiedException("Hostname node.example not verified")));
    }

    @Test
    void anUntrustedChainIsPermanent() {
        assertTrue(LinkSocket.isPermanentCertificateFailure(handshake(new CertificateException(
                "path validation failed", new CertPathValidatorException("Trust anchor for certification path not found")))));
    }

    @Test
    void anExpiredCertificateIsNotPermanent() {
        assertFalse(LinkSocket.isPermanentCertificateFailure(
                handshake(new CertificateException("validation failed", new CertificateExpiredException("expired")))));
        assertFalse(LinkSocket.isPermanentCertificateFailure(handshake(new CertificateExpiredException("expired"))));
    }

    @Test
    void aCertificateNotYetValidIsNotPermanent() {
        assertFalse(LinkSocket.isPermanentCertificateFailure(handshake(new CertificateNotYetValidException("not yet valid"))));
    }

    @Test
    void aValidationFailureWithAnExpiredReasonIsNotPermanent() {
        assertFalse(LinkSocket.isPermanentCertificateFailure(handshake(new CertificateException("path validation failed",
                new CertPathValidatorException("timestamp check failed", null, null, -1,
                        CertPathValidatorException.BasicReason.EXPIRED)))));
        assertFalse(LinkSocket.isPermanentCertificateFailure(handshake(new CertificateException("path validation failed",
                new CertPathValidatorException("timestamp check failed", null, null, -1,
                        CertPathValidatorException.BasicReason.NOT_YET_VALID)))));
    }

    @Test
    void aFailureThatIsNotAboutTheCertificateIsNotPermanent() {
        assertFalse(LinkSocket.isPermanentCertificateFailure(new SSLHandshakeException("Received fatal alert: handshake_failure")));
    }
}
