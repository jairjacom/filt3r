package com.bridge.filt3r.core.backup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.bridge.filt3r.core.nodes.NodeUri;

/** Pasted VLESS nodes in the settings backup: they round trip, and one the rules refuse is skipped, not fatal. */
class BackupVlessNodesTest {

    private static final String ID = "b831381d-6324-4d53-ad4f-8cda48b30811";
    private static final String SS = "ss://aes-256-gcm:pw@203.0.113.1:8388#ss-node";
    private static final String VLESS = NodeUri.parse(
            "vless://" + ID + "@203.0.113.2:443?security=tls&sni=v.example.org#my%20node").toUri();

    @Test
    void vlessLinesComeBackExactlyAsWritten() {
        BackupFormat.Backup b = new BackupFormat.Backup();
        b.manualNodes.addAll(List.of(SS, VLESS));

        BackupFormat.Backup read = BackupFormat.parse(BackupFormat.write(b, "test"));

        assertEquals(List.of(SS, VLESS), read.manualNodes);
        assertEquals(0, read.manualNodesSkipped);
    }

    @Test
    void aVlessLineThatFailsTheRulesIsSkippedAndCounted() {
        BackupFormat.Backup read = BackupFormat.parse("{\"app\":\"filt3r\",\"format\":1,\"manual_nodes\":["
                + "\"" + VLESS + "\","
                + "\"vless://" + ID + "@203.0.113.3:443?security=tls&sni=a.example.org&flow=xtls-rprx-vision\","
                + "\"vless://" + ID + "@203.0.113.4:443?sni=a.example.org\"]}");

        assertEquals(List.of(VLESS), read.manualNodes);
        assertEquals(2, read.manualNodesSkipped);
    }

    @Test
    void aMalformedVlessLineStillRefusesTheFile() {
        assertThrows(IllegalArgumentException.class, () -> BackupFormat.parse(
                "{\"app\":\"filt3r\",\"format\":1,\"manual_nodes\":[\"vless://no-at-sign\"]}"));
    }
}
