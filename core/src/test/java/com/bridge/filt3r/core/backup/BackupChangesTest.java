package com.bridge.filt3r.core.backup;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;

class BackupChangesTest {

    private static final Set<String> ALL_ON = Set.of(BackupChanges.IP_BLOCK, BackupChanges.FRAGMENT_HELLO,
            BackupChanges.ENABLED_LISTS);
    private static final String STAMP =
            "sdns://AQcAAAAAAAAADjE5OC4xNDAuMTQxLjQ2IFqbafOxgXuKwOgYxQ6XUqHWkMUt_5LI2nDkdVFU5hm7GTIuZG5zY3J5cHQtY2VydC5kbnNjcnkucHQ";

    @Test
    void showsTheRealHostNotTheLabelTheFileGivesIt() {
        BackupFormat.Backup b = new BackupFormat.Backup();
        b.settings.put("resolver_name", "Cloudflare (trusted)");
        b.settings.put("resolver_stamp", STAMP);
        BackupChanges c = BackupChanges.of(b, ALL_ON);
        assertEquals("Cloudflare (trusted)", c.resolverName);
        assertEquals("198.140.141.46", c.resolverHost);
    }

    @Test
    void listsFailOpenAnswersExemptAppsFilterHostsAndWhatItTurnsOff() {
        BackupFormat.Backup b = new BackupFormat.Backup();
        b.settings.put("failure_mode", "FAIL_OPEN");
        b.settings.put("ip_block", false);
        b.settings.put("fragment_hello", false);
        b.settings.put("enabled_lists", List.of());
        b.settings.put("filter_url", "https://lists.example.net/a.txt https://other.example.org/b;https://lists.example.net/c");
        b.answers.add(new BackupFormat.Answer("bank.example", "10.0.0.7"));
        b.exemptApps = List.of("org.z.app", "com.a.app");
        BackupChanges c = BackupChanges.of(b, ALL_ON);
        assertTrue(c.setsFailureMode && c.failsOpen);
        assertEquals(1, c.answers.size());
        assertEquals("bank.example", c.answers.get(0).host);
        assertEquals(List.of("com.a.app", "org.z.app"), c.exemptApps);
        assertEquals(List.of("lists.example.net", "other.example.org"), c.filterHosts);
        assertEquals(List.of("ip_block", "fragment_hello", "enabled_lists"), c.turnedOff);
    }

    @Test
    void aProtectionThatIsAlreadyOffIsNotReportedAsTurnedOff() {
        BackupFormat.Backup b = new BackupFormat.Backup();
        b.settings.put("ip_block", false);
        b.settings.put("fragment_hello", false);
        assertTrue(BackupChanges.of(b, Set.of()).turnedOff.isEmpty());
        assertEquals(List.of("ip_block"), BackupChanges.of(b, Set.of(BackupChanges.IP_BLOCK)).turnedOff);
    }

    @Test
    void aFilterAddressWithOddCharactersIsStillListed() {
        BackupFormat.Backup b = new BackupFormat.Backup();
        b.settings.put("filter_url", "https://my_lists.example.net/a.txt");
        assertEquals(List.of("my_lists.example.net"), BackupChanges.of(b, ALL_ON).filterHosts);
    }

    @Test
    void aFileThatSetsNoneOfThemReportsNone() {
        BackupChanges c = BackupChanges.of(new BackupFormat.Backup(), ALL_ON);
        assertFalse(c.setsFailureMode || c.failsOpen);
        assertNull(c.resolverStamp);
        assertNull(c.exemptApps);
        assertTrue(c.answers.isEmpty() && c.filterHosts.isEmpty() && c.turnedOff.isEmpty());
    }
}
