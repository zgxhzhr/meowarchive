package io.github.zgxhzhr.meowarchive.exporter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.concurrent.ThreadLocalRandom;

public final class IconRotation {
    private static final Path STATE = Paths.get("config", "meowarchive", "last_icon.txt");

    private IconRotation() {}

    public static int nextIndex(int count) {
        if (count <= 1) return 0;
        int last = readLast(count);
        int index = ThreadLocalRandom.current().nextInt(count - 1);
        if (last >= 0 && index >= last) index++;
        writeLast(index);
        return index;
    }

    private static int readLast(int count) {
        try {
            if (Files.isRegularFile(STATE)) {
                int value = Integer.parseInt(
                        new String(Files.readAllBytes(STATE), StandardCharsets.UTF_8).trim());
                return value >= 0 && value < count ? value : -1;
            }
        } catch (IOException | NumberFormatException ignored) {}
        return -1;
    }

    private static void writeLast(int index) {
        try {
            Files.createDirectories(STATE.getParent());
            Files.write(STATE, Integer.toString(index).getBytes(StandardCharsets.UTF_8));
        } catch (IOException ignored) {}
    }
}