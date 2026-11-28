package com.bridge.filt3r.core.backup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.bridge.filt3r.core.firewall.AppRule;

import java.util.Map;

import org.junit.jupiter.api.Test;

/** The firewall's app rules in the settings backup: written, read back, and checked like other imported data. */
class BackupAppRulesTest {

    private static String backupWithRules(String rulesJson) {
        return "{\"app\":\"filt3r\",\"format\":1,\"app_rules\":" + rulesJson + "}";
    }

    @Test
    void rulesComeBackExactlyAsWritten() {
        BackupFormat.Backup b = new BackupFormat.Backup();
        b.appRules = Map.of(
                "com.example.chat", AppRule.of(true, false, true),
                "org.example.video", AppRule.of(false, true, false));

        BackupFormat.Backup read = BackupFormat.parse(BackupFormat.write(b, "test"));

        assertEquals(b.appRules, read.appRules);
        assertEquals(0, read.appRulesSkipped);
    }

    @Test
    void anOldFileWithoutRulesLeavesThemAlone() {
        BackupFormat.Backup read = BackupFormat.parse("{\"app\":\"filt3r\",\"format\":1}");

        assertNull(read.appRules); // null: the phone's rules are not touched
    }

    @Test
    void aBackupWithNoRulesAtAllIsDistinctFromNoList() {
        BackupFormat.Backup b = new BackupFormat.Backup();
        b.appRules = Map.of();

        BackupFormat.Backup read = BackupFormat.parse(BackupFormat.write(b, "test"));

        assertEquals(Map.of(), read.appRules); // empty list: restoring clears the phone's rules
    }

    @Test
    void anEmptyRuleIsSkippedAndCounted() {
        BackupFormat.Backup read = BackupFormat.parse(backupWithRules(
                "{\"com.example.a\":\"WIFI\",\"com.example.c\":\"\"}"));

        assertEquals(Map.of("com.example.a", AppRule.of(true, false, false)), read.appRules);
        assertEquals(1, read.appRulesSkipped);
    }

    @Test
    void aRuleWithAnUnknownWordIsSkippedWholeNotHalfApplied() {
        BackupFormat.Backup read = BackupFormat.parse(backupWithRules(
                "{\"com.example.a\":\"WIFI,ROAMING\",\"com.example.b\":\"BLOCK_BOTH\",\"com.example.c\":\"MOBILE,LOCKED\"}"));

        assertEquals(Map.of("com.example.c", AppRule.of(false, true, true)), read.appRules);
        assertEquals(2, read.appRulesSkipped);
    }

    @Test
    void aKeyThatIsNotAPackageNameIsSkippedAndCounted() {
        BackupFormat.Backup read = BackupFormat.parse(backupWithRules(
                "{\"com.example.a\":\"MOBILE\",\"../x\":\"WIFI\",\"uid:10123\":\"WIFI\",\"a\\tb.c\":\"WIFI\"}"));

        assertEquals(Map.of("com.example.a", AppRule.of(false, true, false)), read.appRules);
        assertEquals(3, read.appRulesSkipped);
    }

    @Test
    void theSystemPackageWithNoDotInItsNameIsAValidKey() {
        BackupFormat.Backup read = BackupFormat.parse(backupWithRules("{\"android\":\"LOCKED\"}"));

        assertEquals(Map.of("android", AppRule.of(false, false, true)), read.appRules);
    }

    @Test
    void aRuleValueThatIsNotTextIsSkippedButAListOfRulesIsRefused() {
        BackupFormat.Backup read = BackupFormat.parse(backupWithRules("{\"com.example.a\":5,\"com.example.b\":\"WIFI\"}"));
        IllegalArgumentException list = assertThrows(IllegalArgumentException.class,
                () -> BackupFormat.parse(backupWithRules("[\"com.example.a\"]")));

        assertEquals(Map.of("com.example.b", AppRule.of(true, false, false)), read.appRules);
        assertEquals(1, read.appRulesSkipped);
        assertEquals("app_rules", list.getMessage());
    }
}
