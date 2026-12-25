package io.github.zgxhzhr.meowarchive.exporter.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockIconRenderer;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockRenderOptions;
import io.github.zgxhzhr.meowarchive.exporter.render.ImageUtil;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/**
 * 单方块导出：按配置的尺寸各渲染一张 PNG，同时把方块状态与方块实体 NBT 写进一份 JSON。
 */
public final class SingleBlockExporter {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private SingleBlockExporter() {
    }

    /** 返回给界面展示的结果文本。 */
    public static String export(BlockState state, BlockPos pos, CompoundTag blockEntityTag,
                                BlockRenderOptions options, List<Integer> sizes) {
        if (state == null) {
            return "没有可导出的方块";
        }
        if (sizes == null || sizes.isEmpty()) {
            return "至少选择一个尺寸";
        }
        Path dir = ExporterConfig.get().outputPath().resolve("single").resolve("blocks");
        String base = fileName(state, blockEntityTag);
        try {
            Files.createDirectories(dir);
        } catch (Exception e) {
            return "无法创建输出目录：" + e.getMessage();
        }

        String lastError = "";
        try {
            writeJson(dir.resolve(base + ".json"), state, blockEntityTag);
        } catch (Exception e) {
            lastError = "JSON 写入失败：" + e.getMessage();
        }

        int ok = 0;
        for (int size : sizes) {
            try {
                BufferedImage image = BlockIconRenderer.render(state, pos, blockEntityTag, size, options);
                if (image == null) {
                    lastError = size + "px 渲染为空";
                    continue;
                }
                ExporterLog.LOG.info("单方块导出 {} {}px yaw={} pitch={} zoom={}",
                        base, size, options.yaw, options.pitch, options.zoom);
                Path file = dir.resolve(base + "_" + size + ".png");
                byte[] png = ImageUtil.png(image);
                try {
                    Files.write(file, png);
                } catch (Exception busy) {
                    // 目标文件被看图软件/编辑器占用时另存一份，避免整个导出失败
                    Path alt = dir.resolve(base + "_" + size + "_"
                            + (System.currentTimeMillis() % 100000) + ".png");
                    Files.write(alt, png);
                    file = alt;
                    lastError = size + "px 原文件被占用，已另存 " + alt.getFileName();
                }
                ok++;
            } catch (Throwable e) {
                lastError = size + "px：" + e.getMessage();
            }
        }
        if (ok == 0) {
            ExporterLog.LOG.warn("单方块导出失败：{}", lastError);
            return "导出失败：" + lastError;
        }
        String text = "已导出 " + ok + " 张 PNG + NBT → " + dir + "\\" + base + "*";
        if (!lastError.isEmpty()) {
            text += "（部分失败：" + lastError + "）";
        }
        ExporterLog.LOG.info(text);
        return text;
    }

    /**
     * 把方块状态和方块实体 NBT 整理成一份 CompoundTag，界面里的“复制 NBT”也用它。
     */
    public static CompoundTag describe(BlockState state, CompoundTag blockEntityTag) {
        CompoundTag out = new CompoundTag();
        ResourceLocation id = Registry.BLOCK.getKey(state.getBlock());
        out.putString("id", id.toString());
        CompoundTag properties = new CompoundTag();
        for (Map.Entry<Property<?>, Comparable<?>> entry : state.getValues().entrySet()) {
            properties.putString(entry.getKey().getName(), String.valueOf(entry.getValue()));
        }
        if (!properties.isEmpty()) {
            out.put("properties", properties);
        }
        if (blockEntityTag != null && !blockEntityTag.isEmpty()) {
            out.put("block_entity", blockEntityTag.copy());
        }
        return out;
    }

    /**
     * 生成 /setblock、/fill 能直接使用的方块参数：{@code id[属性]{方块实体 NBT}}。
     *
     * <p>注意和 {@link #describe} 的区别：指令要的是“方块 id + 方括号状态 + 大括号 NBT”，
     * 不能把我们归档用的 id/properties/block_entity 三层包装直接粘进去。
     */
    public static String commandBlock(BlockState state, CompoundTag blockEntityTag) {
        StringBuilder sb = new StringBuilder(Registry.BLOCK.getKey(state.getBlock()).toString());
        Map<Property<?>, Comparable<?>> values = state.getValues();
        if (!values.isEmpty()) {
            sb.append('[');
            boolean first = true;
            for (Map.Entry<Property<?>, Comparable<?>> entry : values.entrySet()) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                sb.append(entry.getKey().getName()).append('=').append(entry.getValue());
            }
            sb.append(']');
        }
        if (blockEntityTag != null && !blockEntityTag.isEmpty()) {
            CompoundTag tag = blockEntityTag.copy();
            // 方块 id 和坐标由指令自己决定，留着反而会让粘贴出来的参数冗长
            tag.remove("id");
            tag.remove("x");
            tag.remove("y");
            tag.remove("z");
            if (!tag.isEmpty()) {
                sb.append(tag);
            }
        }
        return sb.toString();
    }

    /** 方块注册名 + 关键属性值 + 内容哈希，避免不同状态/NBT 导出时互相覆盖。 */
    public static String fileName(BlockState state, CompoundTag blockEntityTag) {
        ResourceLocation id = Registry.BLOCK.getKey(state.getBlock());
        StringBuilder name = new StringBuilder(id.toString().replace(':', '_').replace('/', '_'));
        StringBuilder values = new StringBuilder();
        for (Map.Entry<Property<?>, Comparable<?>> entry : state.getValues().entrySet()) {
            values.append('_').append(entry.getValue());
        }
        String suffix = values.toString().replaceAll("[^a-zA-Z0-9_-]", "_");
        if (suffix.length() > 48) {
            suffix = suffix.substring(0, 48);
        }
        String hash = Integer.toHexString(describe(state, blockEntityTag).toString().hashCode());
        return name + suffix + "_" + hash;
    }

    private static void writeJson(Path file, BlockState state, CompoundTag blockEntityTag)
            throws Exception {
        JsonObject root = new JsonObject();
        root.addProperty(io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.FIELD, io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.VERSION);
        root.addProperty("id", Registry.BLOCK.getKey(state.getBlock()).toString());
        JsonObject properties = new JsonObject();
        for (Map.Entry<Property<?>, Comparable<?>> entry : state.getValues().entrySet()) {
            properties.addProperty(entry.getKey().getName(), String.valueOf(entry.getValue()));
        }
        root.add("properties", properties);
        if (blockEntityTag != null && !blockEntityTag.isEmpty()) {
            root.addProperty("block_entity", blockEntityTag.toString());
        }
        Files.write(file, GSON.toJson(root).getBytes(StandardCharsets.UTF_8));
    }
}
