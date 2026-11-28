package com.bridge.filt3r.core.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The DNS query log: each line keeps the asking app's name and package name (the key) when known. */
class QueryLogTest {

    @TempDir
    File dir;

    private QueryLog log() {
        return new QueryLog(new File(dir, "query.log"), () -> true);
    }

    @Test
    void appNameFollowsTheHostAfterATabAndSurvivesAReload() {
        File file = new File(dir, "q.txt");
        QueryLog log = new QueryLog(file, () -> true);
        log.add("example.org", false, "Chrome", null);
        log.add("ads.example", true, null, null);

        List<String> lines = new QueryLog(file, () -> true).lines();
        assertEquals(2, lines.size());
        QueryLog.Entry first = QueryLog.parse(lines.get(0));
        assertEquals("example.org", first.host);
        assertEquals("Chrome", first.app);
        assertFalse(first.blocked);
        QueryLog.Entry second = QueryLog.parse(lines.get(1));
        assertEquals("ads.example", second.host);
        assertNull(second.app);
        assertTrue(second.blocked);
    }

    @Test
    void anAppLabelCannotSplitOrCorruptTheLine() {
        QueryLog log = log();
        log.add("example.org", false, "Evil\nApp\tName\u202Egnp", null);

        List<String> lines = log.lines();
        assertEquals(1, lines.size());
        assertEquals("Evil App Name gnp", QueryLog.parse(lines.get(0)).app);
    }

    @Test
    void aVeryLongAppLabelIsCutAndAnEmptyOneIsDropped() {
        QueryLog log = log();
        log.add("a.example", false, "x".repeat(500), null);
        log.add("b.example", false, " \n ", null);

        List<String> lines = log.lines();
        assertEquals(64, QueryLog.parse(lines.get(0)).app.length());
        assertNull(QueryLog.parse(lines.get(1)).app);
    }

    @Test
    void aLineWithoutAnAppStillParsesAndGarbageDoesNot() {
        QueryLog.Entry e = QueryLog.parse("11-26 12:03:44 BLOCKED ads.example");
        assertEquals("11-26 12:03:44", e.time);
        assertEquals("ads.example", e.host);
        assertNull(e.app);
        assertNull(QueryLog.parse("11-26 12:03:44 MAYBE ads.example"));
        assertNull(QueryLog.parse("short"));
    }

    @Test
    void aQueryKeepsItsAppKeyAfterTheName() {
        QueryLog log = log();
        log.add("a.example", false, "Chat", "org.example.chat");
        QueryLog.Entry entry = QueryLog.parse(log.lines().get(0));
        assertEquals("Chat", entry.app);
        assertEquals("org.example.chat", entry.key);
    }

    @Test
    void aLineWrittenBeforeTheKeyFieldStillParsesWithNoKey() {
        QueryLog.Entry entry = QueryLog.parse("12-01 10:00:00 ALLOWED a.example\tChat");
        assertEquals("Chat", entry.app);
        assertNull(entry.key);
    }

    @Test
    void aKeyWithNoLabelStillRoundTrips() {
        QueryLog log = log();
        log.add("a.example", true, null, "org.example.chat");
        QueryLog.Entry entry = QueryLog.parse(log.lines().get(0));
        assertNull(entry.app);
        assertEquals("org.example.chat", entry.key);
    }

    @Test
    void aRefusedQueryKeepsItsReasonAfterTheKeyAndSurvivesAReload() {
        File file = new File(dir, "q.txt");
        new QueryLog(file, () -> true).add("a.example", true, "Chat", "org.example.chat", "App rule");

        QueryLog.Entry entry = QueryLog.parse(new QueryLog(file, () -> true).lines().get(0));

        assertTrue(entry.blocked);
        assertEquals("Chat", entry.app);
        assertEquals("org.example.chat", entry.key);
        assertEquals("App rule", entry.reason);
    }

    @Test
    void aReasonWithNoAppStillParsesAndAReasonCannotSplitTheLine() {
        QueryLog log = log();
        log.add("a.example", true, null, null, "App\trule\n2");

        QueryLog.Entry entry = QueryLog.parse(log.lines().get(0));

        assertEquals(1, log.lines().size());
        assertNull(entry.app);
        assertNull(entry.key);
        assertEquals("App rule 2", entry.reason);
    }

    @Test
    void aLineWithNoReasonHasNone() {
        assertNull(QueryLog.parse("12-01 10:00:00 BLOCKED a.example\tChat\torg.example.chat").reason);
        assertNull(QueryLog.parse("12-01 10:00:00 BLOCKED a.example\tChat\torg.example.chat\t").reason);
    }

    private static byte[] query(String name, int type) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        out.write(new byte[] {0x12, 0x34, 0x01, 0x00, 0, 1, 0, 0, 0, 0, 0, 0}, 0, 12);
        for (String label : name.split("\\.")) {
            byte[] bytes = label.getBytes(StandardCharsets.UTF_8);
            out.write(bytes.length);
            out.write(bytes, 0, bytes.length);
        }
        out.write(0);
        out.write(type >> 8);
        out.write(type);
        out.write(0);
        out.write(1);
        return out.toByteArray();
    }

    @Test
    void aRefusedAddressQuestionIsLoggedBlockedWithTheAppAndTheReason() {
        QueryLog log = log();
        log.addRefused(query("Ads.Example.org", 1), "Chat", "org.example.chat", "App rule");
        log.addRefused(query("ads.example.org", 28), null, null, "Device locked");

        QueryLog.Entry a = QueryLog.parse(log.lines().get(0));
        QueryLog.Entry aaaa = QueryLog.parse(log.lines().get(1));
        assertEquals(2, log.lines().size());
        assertTrue(a.blocked);
        assertEquals("ads.example.org", a.host);
        assertEquals("Chat", a.app);
        assertEquals("org.example.chat", a.key);
        assertEquals("App rule", a.reason);
        assertEquals("Device locked", aaaa.reason);
        assertNull(aaaa.app);
    }

    @Test
    void aRefusedQuestionOfAnotherTypeOrNotAQuestionLeavesNoLine() {
        QueryLog log = log();
        log.addRefused(query("ads.example.org", 65), "Chat", "org.example.chat", "App rule"); // HTTPS
        log.addRefused(new byte[3], "Chat", "org.example.chat", "App rule");

        assertEquals(0, log.lines().size());
    }

    @Test
    void aNameTheAppSentCannotSplitTheLineOrGrowWithoutLimit() {
        QueryLog log = log();
        log.addRefused(query("evil\tfake.org", 1), "Chat", "org.example.chat", "App rule");
        log.add("x".repeat(400) + ".org", true, null, null);

        assertEquals(2, log.lines().size());
        QueryLog.Entry evil = QueryLog.parse(log.lines().get(0));
        assertEquals("evil fake.org", evil.host);
        assertEquals("Chat", evil.app);
        assertEquals("App rule", evil.reason);
        assertEquals(253, QueryLog.parse(log.lines().get(1)).host.length());
    }

    @Test
    void removeAppsDropsOnlyThatAppsLinesAndRewritesTheFile() throws IOException {
        QueryLog log = log();
        log.add("a.example", false, "Chat", "org.example.chat");
        log.add("b.example", false, "Mail", "org.example.mail");
        log.removeApps(Set.of("org.example.chat"));
        assertEquals(1, log.lines().size());
        assertEquals("org.example.mail", QueryLog.parse(log.lines().get(0)).key);
        String onDisk = new String(Files.readAllBytes(new File(dir, "query.log").toPath()),
                StandardCharsets.UTF_8);
        assertFalse(onDisk.contains("org.example.chat"));
        assertTrue(onDisk.contains("org.example.mail"));
    }

    @Test
    void removeAppsWithNoMatchingKeyKeepsEverything() {
        QueryLog log = log();
        log.add("a.example", false, "Chat", "org.example.chat");
        log.removeApps(Set.of("org.example.unknown"));
        assertEquals(1, log.lines().size());
    }
}
