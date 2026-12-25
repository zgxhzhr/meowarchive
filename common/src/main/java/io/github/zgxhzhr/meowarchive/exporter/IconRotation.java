package io.github.zgxhzhr.meowarchive.exporter;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 每次启动随机挑一个物品图标，并记住上次的选择，避免连续两次用同一张。
 * 状态保存在游戏目录的 config/meowarchive/last_icon.txt。
 */
public final class IconRotation {

    private static final Path STATE = Path.of("config", "meowarchive", "last_icon.txt");

    private IconRotation() {
    }

    public static int nextIndex(int count) {
        if (count <= 1) {
            return 0;
        }
        int last = readLast(count);
        int index = ThreadLocalRandom.current().nextInt(count - 1);
        if (last >= 0 && index >= last) {
            index++;
        }
        writeLast(index);
        return index;
    }

    private static int readLast(int count) {
        try {
            if (Files.isRegularFile(STATE)) {
                int value = Integer.parseInt(Files.readString(STATE).trim());
                return value >= 0 && value < count ? value : -1;
            }
        } catch (IOException | NumberFormatException ignored) {
        }
        return -1;
    }

    private static void writeLast(int index) {
        try {
            Files.createDirectories(STATE.getParent());
            Files.writeString(STATE, Integer.toString(index));
        } catch (IOException ignored) {
        }
    }
}
