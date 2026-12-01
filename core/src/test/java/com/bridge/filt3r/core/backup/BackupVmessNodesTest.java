package com.bridge.filt3r.core.backup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import org.junit.jupiter.api.Test;

import com.bridge.filt3r.core.nodes.NodeUri;

/** Pasted VMess nodes in the settings backup: they round trip, and one the rules refuse is skipped, not fatal. */
class BackupVmessNodesTest {

    private static final String ID = "b831381d-6324-4d53-ad4f-8cda48b30811";
    private static final String SS = "ss://aes-256-gcm:pw@203.0.113.1:8388#ss-node";

    private static String link(String host, String extra) {
        String json = "{\"ps\":\"my node\",\"add\":\"" + host + "\",\"port\":\"443\",\"id\":\"" + ID
                + "\",\"aid\":\"0\",\"net\":\"tcp\",\"tls\":\"tls\",\"sni\":\"v.example.org\"" + extra + "}";
        return "vmess://" + Base64.getEncoder().encodeToString(json.getBytes(StandardCharsets.UTF_8));
    }

    private static final String VMESS = NodeUri.parse(link("203.0.113.2", "")).toUri();

    @Test
    void vmessLinesComeBackExactlyAsWritten() {
        BackupFormat.Backup b = new BackupFormat.Backup();
        b.manualNodes.addAll(List.of(SS, VMESS));

        BackupFormat.Backup read = BackupFormat.parse(BackupFormat.write(b, "test"));

        assertEquals(List.of(SS, VMESS), read.manualNodes);
        assertEquals(0, read.manualNodesSkipped);
    }

    @Test
    void aVmessLineThatFailsTheRulesIsSkippedAndCounted() {
        BackupFormat.Backup read = BackupFormat.parse("{\"app\":\"filt3r\",\"format\":1,\"manual_nodes\":["
                + "\"" + VMESS + "\","
                + "\"" + link("203.0.113.3", ",\"tls\":\"\"") + "\","
                + "\"" + link("203.0.113.4", ",\"aid\":\"2\"") + "\"]}");

        assertEquals(List.of(VMESS), read.manualNodes);
        assertEquals(2, read.manualNodesSkipped);
    }

    @Test
    void aMalformedVmessLineStillRefusesTheFile() {
        assertThrows(IllegalArgumentException.class, () -> BackupFormat.parse(
                "{\"app\":\"filt3r\",\"format\":1,\"manual_nodes\":[\"vmess://!!!\"]}"));
    }

    @Test
    void aWebSocketLinkLongerThanTheUrlCapStillRestores() {
        String longLink = NodeUri.parse(link("203.0.113.5", ",\"net\":\"ws\",\"path\":\"/" + "a".repeat(2500) + "\"")).toUri();
        BackupFormat.Backup b = new BackupFormat.Backup();
        b.manualNodes.add(longLink);

        BackupFormat.Backup read = BackupFormat.parse(BackupFormat.write(b, "test"));

        assertEquals(List.of(longLink), read.manualNodes);
    }

    @Test
    void aBackupFromBeforeVmessStillRestores() {
        BackupFormat.Backup read = BackupFormat.parse(
                "{\"app\":\"filt3r\",\"format\":1,\"manual_nodes\":[\"" + SS + "\"]}");

        assertEquals(List.of(SS), read.manualNodes);
        assertEquals(0, read.manualNodesSkipped);
    }
}
