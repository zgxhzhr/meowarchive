package io.github.zgxhzhr.meowarchive.exporter.core;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** 断点续跑前检查导出器生成的动图容器，跳过空文件、截断文件和错尺寸的缓存。 */
final class IconCache {
    private IconCache() {
    }

    static boolean matches(byte[] data, String extension, int size) throws IOException {
        if (data.length < 14) return false;
        if ("gif".equals(extension)) {
            if (data[0] != 'G' || data[1] != 'I' || data[2] != 'F' || data[data.length - 1] != 0x3B) return false;
            java.awt.image.BufferedImage first = ImageIO.read(new ByteArrayInputStream(data));
            return first != null && first.getWidth() == size && first.getHeight() == size;
        }
        if (!"webp".equals(extension) || data.length < 30) return false;
        ByteBuffer header = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN);
        if (!tag(data, 0, "RIFF") || !tag(data, 8, "WEBP") || header.getInt(4) != data.length - 8) return false;
        // WebpEncoder 的动画始终包含 VP8X 画布、ANIM 和至少一帧 ANMF。
        if (!tag(data, 12, "VP8X") || header.getInt(16) != 10 || (data[20] & 2) == 0
                || uint24(data, 24) + 1 != size || uint24(data, 27) + 1 != size) return false;
        boolean animation = false, frame = false;
        for (int offset = 30; offset < data.length;) {
            if (data.length - offset < 8) return false;
            int length = header.getInt(offset + 4);
            if (length < 0 || length > data.length - offset - 8) return false;
            if (tag(data, offset, "ANIM") && length == 6) animation = true;
            if (tag(data, offset, "ANMF") && length > 24) frame = true;
            offset += 8 + length;
            if ((length & 1) != 0) {
                if (offset == data.length) return false;
                offset++;
            }
        }
        return animation && frame;
    }

    private static int uint24(byte[] data, int offset) {
        return (data[offset] & 255) | ((data[offset + 1] & 255) << 8) | ((data[offset + 2] & 255) << 16);
    }

    private static boolean tag(byte[] data, int offset, String name) {
        for (int i = 0; i < name.length(); i++) {
            if (data[offset + i] != name.charAt(i)) return false;
        }
        return true;
    }
}
