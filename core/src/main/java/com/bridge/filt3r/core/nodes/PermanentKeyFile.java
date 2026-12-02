package com.bridge.filt3r.core.nodes;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Saves which nodes are blacklisted after a failed certificate check, and until when, so a reconnect does not test
 * them again: one {@code host:port}, a tab and the wall-clock end in ms per line, no passwords. A line without the
 * tab (the older format, which had no end time) is ignored. A subscription update deletes the file.
 */
public final class PermanentKeyFile {

    static final int MAX_LINES = 500;
    static final int MAX_LINE_LENGTH = 300;

    private PermanentKeyFile() {
    }

    /** @return key to end time (wall-clock ms) of the saved entries; empty if the file is missing or unusable */
    public static Map<String, Long> read(File file) {
        Map<String, Long> out = new LinkedHashMap<>();
        List<String> lines;
        try {
            lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            return out;
        }
        for (int i = 0; i < lines.size() && out.size() < MAX_LINES; i++) {
            String line = lines.get(i);
            int tab = line.indexOf('\t');
            if (tab <= 0 || line.length() > MAX_LINE_LENGTH) {
                continue;
            }
            try {
                out.put(line.substring(0, tab).trim(), Long.parseLong(line.substring(tab + 1).trim()));
            } catch (NumberFormatException e) {
                // a damaged line is skipped
            }
        }
        return out;
    }

    /** Writes the entries through a temporary file; an empty map deletes the file. */
    public static void write(File file, Map<String, Long> untilWallMs) throws IOException {
        if (untilWallMs.isEmpty()) {
            delete(file);
            return;
        }
        StringBuilder sb = new StringBuilder();
        int lines = 0;
        for (Map.Entry<String, Long> e : untilWallMs.entrySet()) {
            if (lines++ >= MAX_LINES) {
                break;
            }
            sb.append(e.getKey()).append('\t').append(e.getValue()).append('\n');
        }
        File tmp = new File(file.getPath() + ".tmp");
        Files.write(tmp.toPath(), sb.toString().getBytes(StandardCharsets.UTF_8));
        Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

    /** Deletes the file and its temporary file; failures are ignored. */
    public static void delete(File file) {
        file.delete();
        new File(file.getPath() + ".tmp").delete();
    }
}
