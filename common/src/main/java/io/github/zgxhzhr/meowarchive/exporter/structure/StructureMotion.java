package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.metadata.animation.AnimationFrame;
import net.minecraft.client.resources.metadata.animation.AnimationMetadataSection;
import net.minecraft.resources.Identifier;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import java.util.Map;

/** 按需采集结构中使用的动画精灵和流体。没有动态内容时省略整个 motion 字段。 */
final class StructureMotion {
    private final Map<Integer, JsonObject> clips = new LinkedHashMap<>();
    int bubble = -1;
    int overlay = -1;
    private final JsonArray spawners = new JsonArray();
    /** 状态索引 → 碰撞/遮挡标志；变体可能跳号，按索引扩展而不是假定连续追加。 */
    final JsonArray shapes = new JsonArray();
    private final java.util.List<int[]> pendingAliases = new java.util.ArrayList<>();
    private final JsonObject fluids = new JsonObject();

    void capture(int index, Identifier file, int width, int height, int tint, int opacity) {
        try {
            var resource = Minecraft.getInstance().getResourceManager().getResource(file);
            if (resource.isEmpty()) return;
            var animation = resource.get().metadata().getSection(AnimationMetadataSection.TYPE);
            if (animation.isEmpty()) return;
            try (var stream = resource.get().open()) {
                BufferedImage sheet = ImageIO.read(stream);
                if (sheet != null) add(index, sheet, animation.get(), width, height, tint, opacity);
            }
        } catch (Exception e) {
            ExporterLog.LOG.debug("无法读取结构动画 {}，保留静态贴图", file, e);
        }
    }

    void add(int index, BufferedImage sheet, AnimationMetadataSection animation,
             int width, int height, int tint, int opacity) {
        var size = animation.calculateFrameSize(sheet.getWidth(), sheet.getHeight());
        int w = size.width(), h = size.height();
        if (w <= 0 || h <= 0 || sheet.getWidth() % w != 0 || sheet.getHeight() % h != 0) return;
        int columns = sheet.getWidth() / w;
        int count = columns * (sheet.getHeight() / h);
        long bytes = 4L * width * height * count;
        if (count < 2 || width <= 0 || height <= 0 || bytes > Integer.MAX_VALUE) return;
        JsonArray order = new JsonArray();
        Optional<List<AnimationFrame>> frames = animation.frames();
        if (frames.isPresent() && !frames.get().isEmpty()) {
            for (AnimationFrame frame : frames.get()) {
                int indexFrame = frame.index();
                int time = frame.timeOr(Math.max(1, animation.defaultFrameTime()));
                if (indexFrame >= 0 && indexFrame < count && time > 0) {
                    order.add(indexFrame);
                    order.add(time);
                }
            }
        }
        if (order.isEmpty()) {
            for (int i = 0; i < count; i++) {
                order.add(i);
                order.add(Math.max(1, animation.defaultFrameTime()));
            }
        }
        if (order.size() < 4) return;

        // 所有帧统一成图集中单帧的分辨率。每个精灵只传一次，换帧时局部上传。
        byte[] rgba = new byte[(int) bytes];
        int offset = 0;
        for (int frame = 0; frame < count; frame++) {
            int left = frame % columns * w, top = frame / columns * h;
            for (int y = 0; y < height; y++) {
                for (int x = 0; x < width; x++) {
                    int p = sheet.getRGB(left + x * w / width, top + y * h / height);
                    for (int shift = 16; shift >= 0; shift -= 8) {
                        rgba[offset++] = (byte) (((p >> shift) & 255) * ((tint >> shift) & 255) / 255);
                    }
                    rgba[offset++] = (byte) ((p >>> 24) * (tint >>> 24) / 255 * opacity / 255);
                }
            }
        }
        JsonObject clip = new JsonObject();
        clip.add("order", order);
        clip.addProperty("interpolate", animation.interpolatedFrames());
        clip.addProperty("rgba", Base64.getEncoder().encodeToString(rgba));
        clips.put(index, clip);
    }

    void shapes(FluidView view) {
        // 方向位序与 Direction 一致。区分水能否流过和隔着玻璃能否看见水。
        for (var state : view.data().states) {
            int flags = state.isSolid() ? 4096 : 0;
            var pos = BlockPos.ZERO;
            try {
                var collision = state.getCollisionShape(view, pos);
                var occlusion = state.getOcclusionShape();
                for (var d : Direction.values()) {
                    int face = 1 << d.ordinal();
                    if (state.canOcclude() && Block.isFaceFull(occlusion, d)) flags |= face;
                    if (Block.isFaceFull(collision, d)) flags |= face << 6;
                }
            } catch (RuntimeException e) {
                // 某些模组形状依赖真实世界。无法查询时，实体方块按完整形状处理。
                if (state.isSolid()) flags = 8191;
            }
            if (StructureFluids.waterOverlay(state)) flags |= 8192;
            shapes.add(flags);
        }
        // 上下文模型可能在形状表采样前就追加了调色板变体，此时先登记，采样完成后按索引回填。
        if (!pendingAliases.isEmpty()) {
            var pending = new java.util.ArrayList<>(pendingAliases);
            pendingAliases.clear();
            pending.sort(java.util.Comparator.comparingInt(entry -> entry[1]));
            for (var entry : pending) growShapes(entry[0], entry[1]);
        }
    }

    void fluid(String name, int state, int level, int still, int flow) {
        if (!fluids.has(name)) {
            JsonObject kind = new JsonObject();
            kind.addProperty("still", still);
            kind.addProperty("flow", flow);
            kind.add("levels", new JsonObject());
            fluids.add(name, kind);
        }
        fluids.getAsJsonObject(name).getAsJsonObject("levels").addProperty(Integer.toString(state), level);
    }

    void alias(int base, int variant) {
        if (variant < 0 || variant < shapes.size()) return;
        // 形状表还没采样（例如上下文模型在 appendFluidCells 之前追加变体）时先登记。
        if (shapes.isEmpty()) {
            pendingAliases.add(new int[]{base, variant});
            return;
        }
        growShapes(base, variant);
    }

    /**
     * 把形状表扩展到包含 variant。染色或上下文变体可能跳过若干索引：
     * 中间空缺沿用 base 的形状，保持 shapes 下标与状态表对齐。
     */
    private void growShapes(int base, int variant) {
        if (variant < shapes.size()) return;
        int flags = base >= 0 && base < shapes.size() ? shapes.get(base).getAsInt() : 8191;
        while (shapes.size() < variant) shapes.add(flags);
        shapes.add(flags);
        for (var entry : fluids.entrySet()) {
            var levels = entry.getValue().getAsJsonObject().getAsJsonObject("levels");
            var value = levels.get(Integer.toString(base));
            if (value != null) levels.add(Integer.toString(variant), value);
        }
    }

    void waterColors(TerrainBiomes terrain) {
        if (fluids.has("water")) fluids.getAsJsonObject("water").add("biomeColors",terrain.waterColors());
    }

    void spawner(JsonArray offsets, double speed, long delay, JsonArray q, JsonArray alpha) {
        if (offsets.isEmpty() || (q.isEmpty() && alpha.isEmpty())) return;
        JsonObject display = new JsonObject();
        display.add("offsets", offsets);
        display.addProperty("speed", speed);
        display.addProperty("delay", delay);
        display.add("q", q);
        display.add("qAlpha", alpha);
        spawners.add(display);
    }

    void write(JsonObject model, java.util.function.IntFunction<JsonArray> tile) {
        if (fluids.size() == 0 && clips.isEmpty() && spawners.isEmpty()) return;
        JsonObject motion = new JsonObject();
        JsonArray frames = new JsonArray();
        clips.forEach((index, clip) -> {
            clip.add("tile", tile.apply(index));
            frames.add(clip);
        });
        for (var entry : fluids.entrySet()) {
            JsonObject kind = entry.getValue().getAsJsonObject();
            kind.add("still", tile.apply(kind.get("still").getAsInt()));
            kind.add("flow", tile.apply(kind.get("flow").getAsInt()));
        }
        if (overlay >= 0 && fluids.has("water")) fluids.getAsJsonObject("water").add("overlay", tile.apply(overlay));
        if (bubble >= 0) motion.add("bubble", tile.apply(bubble));
        if (!spawners.isEmpty()) motion.add("spawners", spawners);
        motion.add("shapes", shapes);
        motion.add("clips", frames);
        motion.add("fluids", fluids);
        model.add("motion", motion);
    }
}
