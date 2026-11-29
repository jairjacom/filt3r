package com.bridge.filt3r.core.nodes;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/**
 * Saves which nodes are blacklisted for good (a failed certificate check) so a reconnect does not test
 * them again: one {@code host:port} per line, no passwords. A subscription update deletes it.
 */
public final class PermanentKeyFile {

    static final int MAX_LINES = 500;

    private PermanentKeyFile() {
    }

    /** @return the saved keys; empty if the file is missing or unusable */
    public static List<String> read(File file) {
        List<String> out = new ArrayList<>();
        List<String> lines;
        try {
            lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
        } catch (IOException | RuntimeException e) {
            return out;
        }
        for (int i = 0; i < lines.size() && out.size() < MAX_LINES; i++) {
            String line = lines.get(i).trim();
            if (!line.isEmpty()) {
                out.add(line);
            }
        }
        return out;
    }

    /** Writes the keys through a temporary file; an empty list deletes the file. */
    public static void write(File file, List<String> keys) throws IOException {
        if (keys.isEmpty()) {
            delete(file);
            return;
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < keys.size() && i < MAX_LINES; i++) {
            sb.append(keys.get(i)).append('\n');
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
