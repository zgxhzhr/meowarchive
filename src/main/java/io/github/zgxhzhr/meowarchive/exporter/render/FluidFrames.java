package io.github.zgxhzhr.meowarchive.exporter.render;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;

/** 批量图标的循环时间轴。只在时间上插值，保持像素边缘和原帧顺序。 */
final class FluidFrames {
    private FluidFrames() {
    }

    static AnimatedIconRenderer.AnimatedIcon assemble(List<BufferedImage> source, List<Integer> ticks) {
        if (source.size() < 2) return null;
        List<BufferedImage> frames = new ArrayList<>();
        List<Integer> delays = new ArrayList<>();
        // 限制超长自定义动画新增的图像数量，原始关键帧仍保留。
        int extra = Math.max(1, 384 / source.size());
        for (int i = 0; i < source.size(); i++) {
            BufferedImage from = source.get(i);
            BufferedImage to = source.get((i + 1) % source.size());
            int duration = Math.multiplyExact(ticks.get(i), 5); // GIF 以 10 ms 为单位
            int steps = same(from, to) ? 1 : Math.min(1 + extra, duration * 2 / 5);
            for (int j = 0; j < steps; j++) {
                int start = (int) ((long) duration * j / steps);
                int end = (int) ((long) duration * (j + 1) / steps);
                BufferedImage frame = j == 0 ? from : blend(from, to, start / (double) duration);
                int last = frames.size() - 1;
                int ms = Math.multiplyExact(end - start, 10);
                if (last >= 0 && same(frame, frames.get(last))) {
                    delays.set(last, Math.addExact(delays.get(last), ms));
                } else {
                    frames.add(frame);
                    delays.add(ms);
                }
            }
        }
        return frames.size() < 2 ? null : new AnimatedIconRenderer.AnimatedIcon(frames, delays);
    }

    private static boolean same(BufferedImage a, BufferedImage b) {
        if (a == b) return true;
        for (int y = 0; y < a.getHeight(); y++) {
            for (int x = 0; x < a.getWidth(); x++) {
                if (a.getRGB(x, y) != b.getRGB(x, y)) return false;
            }
        }
        return true;
    }

    // 透明像素的隐藏颜色不参与混合，避免水面边缘出现灰边。
    private static BufferedImage blend(BufferedImage a, BufferedImage b, double t) {
        int w = a.getWidth(), h = a.getHeight();
        BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < h; y++) {
            for (int x = 0; x < w; x++) {
                int p = a.getRGB(x, y), q = b.getRGB(x, y);
                double left = (p >>> 24) * (1 - t), right = (q >>> 24) * t;
                double alpha = left + right;
                if (alpha < 0.5) continue;
                int argb = (int) Math.round(alpha) << 24;
                for (int shift = 0; shift <= 16; shift += 8) {
                    double sum = ((p >>> shift) & 255) * left + ((q >>> shift) & 255) * right;
                    argb |= (int) Math.round(sum / alpha) << shift;
                }
                image.setRGB(x, y, argb);
            }
        }
        return image;
    }
}
