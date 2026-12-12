package io.github.zgxhzhr.meowarchive.exporter.recipe;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageWriter;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.metadata.IIOMetadataNode;
import javax.imageio.stream.ImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.Iterator;

/**
 * 把若干帧合成 GIF 动图（纯 ImageIO，无第三方依赖）。
 *
 * <p>用于导出带动画的配方界面：箭头脉动、序列推进等。
 * 帧数上限由调用方控制；相同相邻帧会被跳过以避免无意义的体积。
 */
public final class GifEncoder {

    private GifEncoder() {
    }

    /**
     * @param frames 帧序列（已按播放顺序）
     * @param delayMs 每帧显示时长（毫秒）
     * @return GIF 字节；帧不足 2 或编码失败时返回 null
     */
    public static byte[] encode(java.util.List<BufferedImage> frames, int delayMs) {
        java.util.List<Integer> delays = new java.util.ArrayList<>(frames.size());
        for (int i = 0; i < frames.size(); i++) {
            delays.add(delayMs);
        }
        return encode(frames, delays);
    }

    /** 直接从 PNG 字节流编码：逐帧解码，避免同时持有几百张 BufferedImage。 */
    public static byte[] encodeFromPngs(java.util.List<byte[]> pngs,
            java.util.List<Integer> delays) {
        if (pngs == null || pngs.size() < 2) {
            return null;
        }
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("gif");
        if (!writers.hasNext()) {
            return null;
        }
        ImageWriter writer = writers.next();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ImageOutputStream out = ImageIO.createImageOutputStream(bytes)) {
            writer.setOutput(out);
            writer.prepareWriteSequence(null);
            boolean metaReady = false;
            ImageTypeSpecifier type = null;
            for (int i = 0; i < pngs.size(); i++) {
                BufferedImage raw = javax.imageio.ImageIO.read(
                        new java.io.ByteArrayInputStream(pngs.get(i)));
                if (raw == null) {
                    continue;
                }
                BufferedImage rgb = toRgb(raw);
                if (!metaReady) {
                    type = ImageTypeSpecifier.createFromRenderedImage(rgb);
                    metaReady = true;
                }
                IIOMetadata meta = writer.getDefaultImageMetadata(type, null);
                int delay = delays != null && i < delays.size() ? delays.get(i) : 5;
                configure(meta, delay, pngs.size());
                writer.writeToSequence(new IIOImage(rgb, null, meta), null);
                raw = null;
                rgb = null;
            }
            writer.endWriteSequence();
            out.flush();
            return bytes.toByteArray();
        } catch (Throwable t) {
            io.github.zgxhzhr.meowarchive.exporter.ExporterLog.LOG.warn(
                    "GIF 流式编码失败: {}", t.toString());
            return null;
        } finally {
            try {
                writer.dispose();
            } catch (Throwable ignored) {
                // 忽略关闭期异常
            }
        }
    }

    /** 逐帧时长版本：合并相同帧后可以把时长累加到前一帧。 */
    public static byte[] encode(java.util.List<BufferedImage> frames,
            java.util.List<Integer> delays) {
        if (frames == null || frames.size() < 2) {
            return null;
        }
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("gif");
        if (!writers.hasNext()) {
            return null;
        }
        ImageWriter writer = writers.next();
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ImageOutputStream out = ImageIO.createImageOutputStream(bytes)) {
            writer.setOutput(out);
            writer.prepareWriteSequence(null);

            BufferedImage first = frames.get(0);
            // 用图像自身推导类型：直接给 ARGB 的 TypeSpecifier 会让部分 GIF 写出器抛异常
            ImageTypeSpecifier type = ImageTypeSpecifier.createFromRenderedImage(first);

            for (int i = 0; i < frames.size(); i++) {
                // 逐帧元数据：相同帧合并到前一帧后，时长会不同
                IIOMetadata meta = writer.getDefaultImageMetadata(type, null);
                int delay = delays != null && i < delays.size() ? delays.get(i) : 5;
                configure(meta, delay, frames.size());
                BufferedImage rgb = toRgb(frames.get(i));
                writer.writeToSequence(new IIOImage(rgb, null, meta), null);
            }
            writer.endWriteSequence();
            // 必须 flush：ImageOutputStream 有缓冲，直接取数组会得到空字节
            out.flush();
            return bytes.toByteArray();
        } catch (Throwable t) {
            io.github.zgxhzhr.meowarchive.exporter.ExporterLog.LOG.warn("GIF 编码失败: {}", t.toString());
            return null;
        } finally {
            try {
                writer.dispose();
            } catch (Throwable ignored) {
                // 关闭期异常不影响已生成的字节
            }
        }
    }

    /** GIF 不支持 alpha：把透明像素合成到白色底上，避免出现全黑边。 */
    private static BufferedImage toRgb(BufferedImage frame) {
        BufferedImage out = new BufferedImage(frame.getWidth(), frame.getHeight(),
                BufferedImage.TYPE_INT_RGB);
        java.awt.Graphics2D g = out.createGraphics();
        g.setColor(java.awt.Color.WHITE);
        g.fillRect(0, 0, out.getWidth(), out.getHeight());
        g.drawImage(frame, 0, 0, null);
        g.dispose();
        return out;
    }

    /** 写入帧延迟与无限循环。 */
    private static void configure(IIOMetadata meta, int delayMs, int frameCount) {
        String format = meta.getNativeMetadataFormatName();
        if (format == null) {
            return;
        }
        IIOMetadataNode root = (IIOMetadataNode) meta.getAsTree(format);
        IIOMetadataNode gce = child(root, "GraphicControlExtension");
        gce.setAttribute("disposalMethod", "none");
        gce.setAttribute("userInputFlag", "FALSE");
        gce.setAttribute("transparentColorFlag", "TRUE");
        gce.setAttribute("delayTime", String.valueOf(Math.max(1, delayMs / 10)));
        gce.setAttribute("transparentColorIndex", "0");

        IIOMetadataNode appExtensions = child(root, "ApplicationExtensions");
        IIOMetadataNode netscape = new IIOMetadataNode("ApplicationExtension");
        netscape.setAttribute("applicationID", "NETSCAPE");
        netscape.setAttribute("authenticationCode", "2.0");
        // 循环播放：0 表示无限
        netscape.setUserObject(new byte[]{1, 0, 0});
        appExtensions.appendChild(netscape);

        try {
            meta.setFromTree(format, root);
        } catch (Exception ignored) {
            // 元数据写不进去时仍输出静态 GIF，不影响主流程
        }
    }

    private static IIOMetadataNode child(IIOMetadataNode root, String name) {
        for (int i = 0; i < root.getLength(); i++) {
            if (root.item(i).getNodeName().equalsIgnoreCase(name)) {
                return (IIOMetadataNode) root.item(i);
            }
        }
        IIOMetadataNode node = new IIOMetadataNode(name);
        root.appendChild(node);
        return node;
    }
}
