package com.bridge.filt3r.core.nodes;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The saved certificate blacklisting keeps its end time, and reads an older or damaged file without keeping anything wrong. */
class PermanentKeyFileTest {

    @TempDir
    File dir;

    private File file() {
        return new File(dir, "cert.txt");
    }

    @Test
    void theEndTimeSurvivesAWriteAndARead() throws IOException {
        Map<String, Long> saved = new LinkedHashMap<>();
        saved.put("203.0.113.9:443", 1_700_000_000_000L);
        saved.put("198.51.100.4:8443", 1_700_000_500_000L);
        PermanentKeyFile.write(file(), saved);
        assertEquals(saved, PermanentKeyFile.read(file()));
    }

    @Test
    void anOldFileWithoutEndTimesIsIgnored() throws IOException {
        Files.write(file().toPath(), "203.0.113.9:443\n198.51.100.4:8443\n".getBytes(StandardCharsets.UTF_8));
        assertTrue(PermanentKeyFile.read(file()).isEmpty());
    }

    @Test
    void damagedAndOverlongLinesAreSkippedAndTheRestIsKept() throws IOException {
        String longKey = "x".repeat(PermanentKeyFile.MAX_LINE_LENGTH);
        String text = "203.0.113.9:443\tnot-a-number\n" + longKey + "\t5\n\t5\n198.51.100.4:8443\t42\n";
        Files.write(file().toPath(), text.getBytes(StandardCharsets.UTF_8));
        assertEquals(Map.of("198.51.100.4:8443", 42L), PermanentKeyFile.read(file()));
    }

    @Test
    void aNewFileHoldsNoMoreThanTheLineCap() throws IOException {
        Map<String, Long> many = new LinkedHashMap<>();
        for (int i = 0; i < PermanentKeyFile.MAX_LINES + 20; i++) {
            many.put("10.0." + (i / 250) + "." + (i % 250) + ":443", 1L);
        }
        PermanentKeyFile.write(file(), many);
        assertEquals(PermanentKeyFile.MAX_LINES, PermanentKeyFile.read(file()).size());
    }

    @Test
    void writingNothingRemovesTheFile() throws IOException {
        PermanentKeyFile.write(file(), Map.of("203.0.113.9:443", 1L));
        assertTrue(file().exists());
        PermanentKeyFile.write(file(), Map.of());
        assertFalse(file().exists());
    }
}
