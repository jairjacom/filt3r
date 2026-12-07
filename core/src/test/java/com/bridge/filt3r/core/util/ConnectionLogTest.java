package com.bridge.filt3r.core.util;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The per-app TCP connection log: one line per flow, repeats merged, kept in a small private file. */
class ConnectionLogTest {

    private static final AppId CHROME = AppId.of(new String[] {"org.example.chrome"}, 10100, "Chrome", null);

    @TempDir
    File dir;

    private final AtomicLong now = new AtomicLong(0); // epoch 0 is "01-01 00:00:00" in UTC
    private final AtomicBoolean enabled = new AtomicBoolean(true);

    private ConnectionLog newLog() {
        return new ConnectionLog(new File(dir, "connlog.txt"), enabled::get, now::get, TimeZone.getTimeZone("UTC"));
    }

    @Test
    void anAllowedConnectionIsKeptAsOneLineThatParsesBack() {
        ConnectionLog log = newLog();
        log.add(CHROME, "example.org", 443, false, null, ConnectionLog.Note.NONE);

        List<String> lines = log.lines();
        assertEquals(1, lines.size());
        ConnectionLog.Entry e = ConnectionLog.parse(lines.get(0));
        assertEquals("01-01 00:00:00", e.time);
        assertFalse(e.blocked);
        assertEquals("example.org", e.dest);
        assertEquals(443, e.port);
        assertEquals(1, e.count);
        assertNull(e.reason);
        assertEquals("org.example.chrome", e.appKey);
        assertEquals("Chrome", e.label);
    }

    @Test
    void aRepeatWithinThirtySecondsRaisesTheCountAndMovesTheLineToTheEnd() {
        ConnectionLog log = newLog();
        log.add(CHROME, "a.example", 443, false, null, ConnectionLog.Note.NONE);
        now.set(10_000);
        log.add(CHROME, "b.example", 443, false, null, ConnectionLog.Note.NONE);
        now.set(20_000);
        log.add(CHROME, "a.example", 443, false, null, ConnectionLog.Note.NONE);

        List<String> lines = log.lines();
        assertEquals(2, lines.size());
        assertEquals("b.example", ConnectionLog.parse(lines.get(0)).dest);
        ConnectionLog.Entry a = ConnectionLog.parse(lines.get(1));
        assertEquals("a.example", a.dest);
        assertEquals(2, a.count);
        assertEquals("01-01 00:00:20", a.time);

        // the window runs from the last sighting, so steady traffic stays one line
        now.set(49_000);
        log.add(CHROME, "a.example", 443, false, null, ConnectionLog.Note.NONE);
        assertEquals(3, ConnectionLog.parse(log.lines().get(1)).count);

        now.set(80_000); // 31 s after the last sighting
        log.add(CHROME, "a.example", 443, false, null, ConnectionLog.Note.NONE);
        assertEquals(3, log.lines().size());
        assertEquals(1, ConnectionLog.parse(log.lines().get(2)).count);
    }

    @Test
    void flowsThatDifferInVerdictReasonAppOrPortAreNeverMerged() {
        AppId other = AppId.of(new String[] {"org.example.other"}, 10101, "Other", null);
        ConnectionLog log = newLog();
        log.add(CHROME, "a.example", 443, false, null, ConnectionLog.Note.NONE);
        log.add(CHROME, "a.example", 443, true, "IP list", ConnectionLog.Note.NONE);
        log.add(CHROME, "a.example", 443, true, "IPv6", ConnectionLog.Note.NONE);
        log.add(other, "a.example", 443, false, null, ConnectionLog.Note.NONE);
        log.add(CHROME, "a.example", 80, false, null, ConnectionLog.Note.NONE);
        log.add(null, "a.example", 443, false, null, ConnectionLog.Note.NONE);
        assertEquals(6, log.lines().size());
    }

    @Test
    void nothingIsKeptWhileTheSwitchIsOff() {
        enabled.set(false);
        ConnectionLog log = newLog();
        log.add(CHROME, "a.example", 443, false, null, ConnectionLog.Note.NONE);
        assertEquals(0, log.lines().size());
        enabled.set(true);
        log.add(CHROME, "a.example", 443, false, null, ConnectionLog.Note.NONE);
        assertEquals(1, log.lines().size());
    }

    @Test
    void onlyTheLastThousandLinesAreKept() {
        ConnectionLog log = newLog();
        for (int i = 0; i < 1005; i++) {
            log.add(CHROME, "host" + i + ".example", 443, false, null, ConnectionLog.Note.NONE);
        }
        List<String> lines = log.lines();
        assertEquals(1000, lines.size());
        assertEquals("host5.example", ConnectionLog.parse(lines.get(0)).dest);
        assertEquals("host1004.example", ConnectionLog.parse(lines.get(999)).dest);
    }

    private List<String> fileLines() throws IOException {
        return Files.readAllLines(new File(dir, "connlog.txt").toPath(), StandardCharsets.UTF_8);
    }

    @Test
    void theFileIsRewrittenAtMostEveryFiveSecondsUnlessFlushed() throws IOException {
        ConnectionLog log = newLog();
        log.add(CHROME, "a.example", 443, false, null, ConnectionLog.Note.NONE);
        assertEquals(1, fileLines().size());

        now.set(1_000);
        log.add(CHROME, "b.example", 443, false, null, ConnectionLog.Note.NONE);
        assertEquals(1, fileLines().size()); // too soon: kept in memory only

        log.flush();
        assertEquals(2, fileLines().size());

        now.set(7_000); // 6 s after the flush
        log.add(CHROME, "c.example", 443, false, null, ConnectionLog.Note.NONE);
        assertEquals(3, fileLines().size());
    }

    @Test
    void aNewLogReadsBackWhatTheOldOneSavedAndSkipsDamagedLines() throws IOException {
        ConnectionLog log = newLog();
        log.add(CHROME, "a.example", 443, false, null, ConnectionLog.Note.NONE);
        log.add(CHROME, "a.example", 443, false, null, ConnectionLog.Note.NONE);
        log.add(CHROME, "b.example", 443, true, "IP list", ConnectionLog.Note.NONE);
        log.flush();
        List<String> saved = log.lines();
        Files.write(new File(dir, "connlog.txt").toPath(), "junk line\n".getBytes(StandardCharsets.UTF_8),
                StandardOpenOption.APPEND);

        assertEquals(saved, newLog().lines());
    }

    @Test
    void afterARestartTheSameFlowStartsANewLine() {
        ConnectionLog log = newLog();
        log.add(CHROME, "a.example", 443, false, null, ConnectionLog.Note.NONE);
        log.flush();

        ConnectionLog restarted = newLog();
        restarted.add(CHROME, "a.example", 443, false, null, ConnectionLog.Note.NONE);
        assertEquals(2, restarted.lines().size());
    }

    @Test
    void clearEmptiesTheLogAndTheFile() throws IOException {
        ConnectionLog log = newLog();
        log.add(CHROME, "a.example", 443, false, null, ConnectionLog.Note.NONE);
        log.clear();
        assertEquals(0, log.lines().size());
        assertEquals(0, newLog().lines().size());
    }

    @Test
    void aHostNameOrReasonCannotBreakTheLineFormat() {
        ConnectionLog log = newLog();
        log.add(CHROME, "evil\n.example\t", 443, true, "IP\tlist\r\nx", ConnectionLog.Note.NONE);

        List<String> lines = log.lines();
        assertEquals(1, lines.size());
        ConnectionLog.Entry e = ConnectionLog.parse(lines.get(0));
        assertEquals("evil .example", e.dest);
        assertEquals("IP list  x", e.reason);
    }

    @Test
    void removeAppsDropsOnlyThoseAppsLinesAndRewritesTheFile() throws IOException {
        AppId mail = AppId.of(new String[] {"org.example.mail"}, 10101, "Mail", null);
        ConnectionLog log = newLog();
        log.add(CHROME, "a.example", 443, false, null, ConnectionLog.Note.NONE);
        log.add(mail, "b.example", 443, true, "IP blocklist", ConnectionLog.Note.NONE);
        log.removeApps(java.util.Set.of("org.example.chrome"));

        List<String> lines = log.lines();
        assertEquals(1, lines.size());
        assertEquals("org.example.mail", ConnectionLog.parse(lines.get(0)).appKey);
        String onDisk = new String(Files.readAllBytes(new File(dir, "connlog.txt").toPath()), StandardCharsets.UTF_8);
        assertFalse(onDisk.contains("org.example.chrome"));
    }

    @Test
    void aFlowOfARemovedAppStartsAFreshLineInsteadOfMergingIntoAGoneOne() {
        ConnectionLog log = newLog();
        log.add(CHROME, "a.example", 443, false, null, ConnectionLog.Note.NONE);
        log.removeApps(java.util.Set.of("org.example.chrome"));
        now.set(5_000);
        log.add(CHROME, "a.example", 443, false, null, ConnectionLog.Note.NONE);

        List<String> lines = log.lines();
        assertEquals(1, lines.size());
        assertEquals(1, ConnectionLog.parse(lines.get(0)).count);
    }

    @Test
    void removeAppsWithNoMatchingKeyKeepsEverything() {
        ConnectionLog log = newLog();
        log.add(CHROME, "a.example", 443, false, null, ConnectionLog.Note.NONE);
        log.removeApps(java.util.Set.of("org.example.unknown"));
        assertEquals(1, log.lines().size());
    }

    @Test
    void theAddressOwnerStatusAndHintAreKeptWithTheLineAndParseBack() throws IOException {
        ConnectionLog log = newLog();
        ConnectionLog.Note note = new ConnectionLog.Note("172.217.116.4", OwnerStatus.CLOSED,
                "org.example.chrome", "Chrome");
        log.add(null, "shop.example", 443, true, "Owner unknown", note);
        log.flush();

        ConnectionLog.Entry e = ConnectionLog.parse(newLog().lines().get(0));
        assertEquals("", e.appKey);
        assertEquals("172.217.116.4", e.note.ip);
        assertEquals(OwnerStatus.CLOSED, e.note.status);
        assertEquals("org.example.chrome", e.note.hintKey);
        assertEquals("Chrome", e.note.hintLabel);
    }

    @Test
    void aLineWrittenByAnOlderVersionStillReadsAndIsRewrittenWithEmptyNotesWhenTheFileIsNextWritten() throws IOException {
        String old = "12-03 10:00:00\tBLOCKED\ta.example:443\tx2\tOwner unknown\t\t";
        Files.write(new File(dir, "connlog.txt").toPath(), (old + "\n").getBytes(StandardCharsets.UTF_8));

        ConnectionLog log = newLog();
        ConnectionLog.Entry e = ConnectionLog.parse(log.lines().get(0));
        assertEquals(2, e.count);
        assertEquals(ConnectionLog.Note.NONE.ip, e.note.ip);
        assertNull(e.note.status);
        assertEquals("", e.note.hintKey);

        log.add(CHROME, "b.example", 443, false, null, ConnectionLog.Note.NONE); // the next write rewrites the whole file
        log.flush();
        assertEquals(11, fileLines().get(0).split("\t", -1).length);
    }

    @Test
    void aNameOnARotatingAddressStillMergesAndShowsTheNewestAddress() {
        ConnectionLog log = newLog();
        log.add(CHROME, "shop.example", 443, false, null, new ConnectionLog.Note("203.0.113.7", null, "", ""));
        log.add(CHROME, "shop.example", 443, false, null, new ConnectionLog.Note("203.0.113.8", null, "", ""));

        assertEquals(1, log.lines().size());
        ConnectionLog.Entry e = ConnectionLog.parse(log.lines().get(0));
        assertEquals(2, e.count);
        assertEquals("203.0.113.8", e.note.ip);
    }

    @Test
    void flowsThatDifferOnlyInTheirStatusOrHintAreNotMerged() {
        ConnectionLog log = newLog();
        log.add(null, "a.example", 443, true, "Owner unknown", new ConnectionLog.Note("", OwnerStatus.CLOSED, "", ""));
        log.add(null, "a.example", 443, true, "Owner unknown", new ConnectionLog.Note("", OwnerStatus.ROOT, "", ""));
        log.add(null, "a.example", 443, true, "Owner unknown", new ConnectionLog.Note("", OwnerStatus.ROOT, "k", "K"));

        assertEquals(3, log.lines().size());
    }

    @Test
    void flowsWithTheSameGuessedAppsMergeEvenWhenTheShownTextDiffers() {
        ConnectionLog log = newLog();
        log.add(null, "a.example", 443, true, "Owner unknown",
                new ConnectionLog.Note("", OwnerStatus.ROOT, "k j", "K (1 min before), J (3 min before)"));
        log.add(null, "a.example", 443, true, "Owner unknown",
                new ConnectionLog.Note("", OwnerStatus.ROOT, "k j", "K (2 min before), J (4 min before)"));

        assertEquals(1, log.lines().size());
        assertEquals(2, ConnectionLog.parse(log.lines().get(0)).count);
    }

    @Test
    void aNoteCannotBreakTheLineFormat() {
        ConnectionLog log = newLog();
        ConnectionLog.Note note = new ConnectionLog.Note("1.2.3.4\n\t", OwnerStatus.FAILED, "k\t\r", "Evil\tApp\n");
        log.add(null, "a.example", 443, true, "Owner unknown", note);

        List<String> lines = log.lines();
        assertEquals(1, lines.size());
        assertEquals(11, lines.get(0).split("\t", -1).length);
        assertEquals("Evil\tApp\n".replaceAll("[\\p{Cc}\\p{Cf}]", " ").trim(), ConnectionLog.parse(lines.get(0)).note.hintLabel);
    }
}
