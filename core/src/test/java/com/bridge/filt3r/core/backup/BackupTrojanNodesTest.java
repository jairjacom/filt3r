package com.bridge.filt3r.core.backup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.junit.jupiter.api.Test;

import com.bridge.filt3r.core.nodes.NodeUri;

/** Pasted nodes in the settings backup: Trojan lines round trip, and a Trojan line the rules refuse is skipped, not fatal. */
class BackupTrojanNodesTest {

    private static final String SS = "ss://aes-256-gcm:pw@203.0.113.1:8388#ss-node";
    private static final String TROJAN = NodeUri.parse("trojan://s%2Bec@203.0.113.2:443?sni=trojan.example.org#my%20node").toUri();

    @Test
    void trojanLinesComeBackExactlyAsWritten() {
        BackupFormat.Backup b = new BackupFormat.Backup();
        b.manualNodes.addAll(List.of(SS, TROJAN));

        BackupFormat.Backup read = BackupFormat.parse(BackupFormat.write(b, "test"));

        assertEquals(List.of(SS, TROJAN), read.manualNodes);
        assertEquals(0, read.manualNodesSkipped);
    }

    @Test
    void anOldBackupWithOnlyShadowsocksNodesLoadsAsBefore() {
        BackupFormat.Backup read = BackupFormat.parse(
                "{\"app\":\"filt3r\",\"format\":1,\"manual_nodes\":[\"" + SS + "\"]}");

        assertEquals(List.of(SS), read.manualNodes);
        assertEquals(0, read.manualNodesSkipped);
    }

    @Test
    void aTrojanLineThatFailsTheRulesIsSkippedAndCounted() {
        BackupFormat.Backup read = BackupFormat.parse("{\"app\":\"filt3r\",\"format\":1,\"manual_nodes\":["
                + "\"" + TROJAN + "\","
                + "\"trojan://pw@203.0.113.3:443?sni=a.example.org&allowInsecure=1\","
                + "\"trojan://pw@node.example.org:443?sni=a.example.org\"]}");

        assertEquals(List.of(TROJAN), read.manualNodes);
        assertEquals(2, read.manualNodesSkipped);
    }

    @Test
    void aMalformedNodeLineStillRefusesTheFile() {
        assertThrows(IllegalArgumentException.class, () -> BackupFormat.parse(
                "{\"app\":\"filt3r\",\"format\":1,\"manual_nodes\":[\"trojan://no-at-sign\"]}"));
    }
}
