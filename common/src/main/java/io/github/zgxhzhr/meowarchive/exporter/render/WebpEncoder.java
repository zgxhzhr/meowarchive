package io.github.zgxhzhr.meowarchive.exporter.render;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Iterator;
import java.util.List;

/**
 * 无损动画 WebP 编码器。
 *
 * <p>单帧交给 ImageIO 的 WebP writer 做 VP8L 无损压缩（带完整 alpha），
 * 多帧则按 WebP 容器规范自行拼 RIFF / VP8X / ANIM / ANMF，
 * 不依赖任何第三方动画书写实现。
 *
 * <p>运行环境若没有可用的原生 WebP 编码器（例如 arm64 平台），
 * {@link #available()} 返回 false、编码抛异常，调用方应回退到 GIF。
 */
public final class WebpEncoder {
    private static final String MIME = "image/webp";
    private static final String LOSSLESS = "Lossless";
    /** VP8X 特性位：alpha 与动画。 */
    private static final int VP8X_ALPHA = 0x10;
    private static final int VP8X_ANIMATION = 0x02;
    /** ANMF 帧标志：不混合、不丢弃，每帧整幅覆盖。 */
    private static final int ANMF_REPLACE = 0x02;
    /** WebP 帧时长以毫秒计，不允许为 0。 */
    private static final int MIN_DURATION_MS = 10;

    private WebpEncoder() {
    }

    /** 当前环境能否编码 WebP；探测失败（缺原生库）返回 false。 */
    public static boolean available() {
        try {
            return ImageIO.getImageWritersByMIMEType(MIME).hasNext();
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 编码动画 WebP：所有帧必须同尺寸，延时按毫秒给出，末尾不足时沿用最后一帧的延时。
     *
     * @return 完整的 .webp 文件字节
     */
    public static byte[] animate(List<BufferedImage> frames, List<Integer> delaysMillis) {
        if (frames.isEmpty()) {
            throw new IllegalStateException("WebP 没有帧");
        }
        BufferedImage first = frames.get(0);
        int width = first.getWidth();
        int height = first.getHeight();
        ByteArrayOutputStream chunks = new ByteArrayOutputStream();

        ByteArrayOutputStream header = new ByteArrayOutputStream();
        header.write(VP8X_ANIMATION | VP8X_ALPHA);
        header.write(0);
        header.write(0);
        header.write(0);
        writeUInt24(header, width - 1);
        writeUInt24(header, height - 1);
        writeChunk(chunks, "VP8X", header.toByteArray());

        ByteArrayOutputStream loop = new ByteArrayOutputStream();
        // 背景色 BGRA 全 0（透明），循环次数 0 表示无限循环
        loop.write(0);
        loop.write(0);
        loop.write(0);
        loop.write(0);
        loop.write(0);
        loop.write(0);
        writeChunk(chunks, "ANIM", loop.toByteArray());

        for (int i = 0; i < frames.size(); i++) {
            BufferedImage frame = frames.get(i);
            if (frame.getWidth() != width || frame.getHeight() != height) {
                throw new IllegalStateException("WebP 各帧尺寸不一致");
            }
            byte[] frameData = frameChunk(still(frame));
            int duration = delaysMillis.isEmpty()
                    ? 50
                    : delaysMillis.get(Math.min(i, delaysMillis.size() - 1));
            ByteArrayOutputStream anmf = new ByteArrayOutputStream();
            writeUInt24(anmf, 0);
            writeUInt24(anmf, 0);
            writeUInt24(anmf, width - 1);
            writeUInt24(anmf, height - 1);
            writeUInt24(anmf, Math.max(MIN_DURATION_MS, duration));
            anmf.write(ANMF_REPLACE);
            anmf.write(frameData, 0, frameData.length);
            writeChunk(chunks, "ANMF", anmf.toByteArray());
        }

        byte[] body = chunks.toByteArray();
        ByteArrayOutputStream file = new ByteArrayOutputStream();
        writeAscii(file, "RIFF");
        writeUInt32(file, body.length + 4);
        writeAscii(file, "WEBP");
        file.write(body, 0, body.length);
        return file.toByteArray();
    }

    /** 单帧无损 WebP 文件字节。 */
    public static byte[] still(BufferedImage image) {
        BufferedImage argb = toArgb(image);
        ImageWriter writer = null;
        try {
            Iterator<ImageWriter> writers = ImageIO.getImageWritersByMIMEType(MIME);
            if (!writers.hasNext()) {
                throw new IllegalStateException("当前平台没有可用的 WebP 编码器");
            }
            writer = writers.next();
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (param.canWriteCompressed()) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                for (String type : param.getCompressionTypes()) {
                    if (LOSSLESS.equalsIgnoreCase(type)) {
                        param.setCompressionType(type);
                        break;
                    }
                }
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (ImageOutputStream stream = ImageIO.createImageOutputStream(out)) {
                writer.setOutput(stream);
                writer.write(null, new IIOImage(argb, null, null), param);
            }
            return out.toByteArray();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        } finally {
            if (writer != null) {
                writer.dispose();
            }
        }
    }

    /**
     * 从单帧 WebP 容器里取出完整的 VP8L（或 VP8）数据块，包含四字符标识、长度与补零。
     * ANMF 帧数据要求带子块头，因此这里保留原样切片而不是只取负载。
     */
    private static byte[] frameChunk(byte[] container) {
        if (container.length < 16
                || !matches(container, 0, "RIFF")
                || !matches(container, 8, "WEBP")) {
            throw new IllegalStateException("单帧 WebP 头部异常");
        }
        int pos = 12;
        while (pos + 8 <= container.length) {
            String fourcc = new String(container, pos, 4, StandardCharsets.US_ASCII);
            int size = readUInt32(container, pos + 4);
            int start = pos + 8;
            if (size < 0 || start + size > container.length) {
                throw new IllegalStateException("单帧 WebP 数据块长度异常");
            }
            if ("VP8L".equals(fourcc) || "VP8 ".equals(fourcc)) {
                int end = start + size + (size & 1);
                byte[] chunk = new byte[end - pos];
                System.arraycopy(container, pos, chunk, 0, chunk.length);
                return chunk;
            }
            pos = start + size + (size & 1);
        }
        throw new IllegalStateException("单帧 WebP 里没有 VP8L 数据块");
    }

    private static BufferedImage toArgb(BufferedImage image) {
        if (image.getType() == BufferedImage.TYPE_INT_ARGB) {
            return image;
        }
        BufferedImage copy = new BufferedImage(image.getWidth(), image.getHeight(),
                BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = copy.createGraphics();
        g.drawImage(image, 0, 0, null);
        g.dispose();
        return copy;
    }

    /** 写一个 RIFF 数据块：四字符标识 + 小端长度 + 负载 + 奇数长度补零。 */
    private static void writeChunk(ByteArrayOutputStream out, String fourcc, byte[] payload) {
        writeAscii(out, fourcc);
        writeUInt32(out, payload.length);
        out.write(payload, 0, payload.length);
        if ((payload.length & 1) != 0) {
            out.write(0);
        }
    }

    private static void writeAscii(ByteArrayOutputStream out, String text) {
        byte[] bytes = text.getBytes(StandardCharsets.US_ASCII);
        out.write(bytes, 0, bytes.length);
    }

    private static void writeUInt32(ByteArrayOutputStream out, int value) {
        out.write(value & 0xFF);
        out.write((value >>> 8) & 0xFF);
        out.write((value >>> 16) & 0xFF);
        out.write((value >>> 24) & 0xFF);
    }

    private static void writeUInt24(ByteArrayOutputStream out, int value) {
        out.write(value & 0xFF);
        out.write((value >>> 8) & 0xFF);
        out.write((value >>> 16) & 0xFF);
    }

    private static int readUInt32(byte[] data, int offset) {
        return (data[offset] & 0xFF)
                | (data[offset + 1] & 0xFF) << 8
                | (data[offset + 2] & 0xFF) << 16
                | (data[offset + 3] & 0xFF) << 24;
    }

    private static boolean matches(byte[] data, int offset, String text) {
        for (int i = 0; i < text.length(); i++) {
            if (data[offset + i] != (byte) text.charAt(i)) {
                return false;
            }
        }
        return true;
    }
}
