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
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * 单方块导出：按配置的尺寸各渲染一张 PNG，同时把方块状态与方块实体 NBT 写进一份 JSON。
 * 26.x 的离屏渲染是异步的，所以逐尺寸渲染也走回调。
 */
public final class SingleBlockExporter {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private SingleBlockExporter() {
    }

    /** 逐尺寸渲染并写盘，全部结束后回调结果文本。 */
    public static void exportAsync(BlockState state, BlockPos pos, CompoundTag blockEntityTag,
                                   BlockRenderOptions options, List<Integer> sizes,
                                   Consumer<String> done) {
        if (state == null) {
            done.accept("没有可导出的方块");
            return;
        }
        if (sizes == null || sizes.isEmpty()) {
            done.accept("至少选择一个尺寸");
            return;
        }
        Path dir = ExporterConfig.get().outputPath().resolve("single").resolve("blocks");
        String base = fileName(state, blockEntityTag);
        try {
            Files.createDirectories(dir);
        } catch (Exception e) {
            done.accept("无法创建输出目录：" + e.getMessage());
            return;
        }
        try {
            writeJson(dir.resolve(base + ".json"), state, blockEntityTag);
        } catch (Exception e) {
            ExporterLog.LOG.warn("单方块 JSON 写入失败: {}", e.toString());
        }
        List<Integer> list = new ArrayList<>(sizes);
        exportOne(state, pos, blockEntityTag, options, list, 0, dir, base, 0, "", done);
    }

    private static void exportOne(BlockState state, BlockPos pos, CompoundTag blockEntityTag,
                                  BlockRenderOptions options, List<Integer> sizes, int index,
                                  Path dir, String base, int ok, String lastError,
                                  Consumer<String> done) {
        if (index >= sizes.size()) {
            if (ok == 0) {
                ExporterLog.LOG.warn("单方块导出失败：{}", lastError);
                done.accept("导出失败：" + lastError);
                return;
            }
            String text = "已导出 " + ok + " 张 PNG + NBT → " + dir + "\\" + base + "*";
            if (!lastError.isEmpty()) {
                text += "（部分失败：" + lastError + "）";
            }
            ExporterLog.LOG.info(text);
            done.accept(text);
            return;
        }
        int size = sizes.get(index);
        BlockIconRenderer.renderAsync(state, pos, blockEntityTag, size, options, image -> {
            int nextOk = ok;
            String nextError = lastError;
            if (image == null) {
                nextError = size + "px 渲染为空";
            } else {
                try {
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
                        nextError = size + "px 原文件被占用，已另存 " + alt.getFileName();
                    }
                    nextOk++;
                } catch (Throwable e) {
                    nextError = size + "px：" + e.getMessage();
                }
            }
            exportOne(state, pos, blockEntityTag, options, sizes, index + 1, dir, base,
                    nextOk, nextError, done);
        });
    }

    /**
     * 把方块状态和方块实体 NBT 整理成一份 CompoundTag，界面里的“复制 NBT”也用它。
     */
    public static CompoundTag describe(BlockState state, CompoundTag blockEntityTag) {
        CompoundTag out = new CompoundTag();
        out.putString("id", BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
        CompoundTag properties = new CompoundTag();
        for (Property.Value<?> value : state.getValues().toList()) {
            properties.putString(value.property().getName(), value.value().toString());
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
        StringBuilder sb = new StringBuilder(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
        var values = state.getValues().toList();
        if (!values.isEmpty()) {
            sb.append('[');
            boolean first = true;
            for (Property.Value<?> value : values) {
                if (!first) {
                    sb.append(',');
                }
                first = false;
                sb.append(value.property().getName()).append('=').append(value.value());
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
        StringBuilder name = new StringBuilder(BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString()
                .replace(':', '_').replace('/', '_'));
        StringBuilder values = new StringBuilder();
        for (Property.Value<?> value : state.getValues().toList()) {
            values.append('_').append(value.value());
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
        root.addProperty("id", BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString());
        JsonObject properties = new JsonObject();
        for (Property.Value<?> value : state.getValues().toList()) {
            properties.addProperty(value.property().getName(), value.value().toString());
        }
        root.add("properties", properties);
        if (blockEntityTag != null && !blockEntityTag.isEmpty()) {
            root.addProperty("block_entity", blockEntityTag.toString());
        }
        Files.write(file, GSON.toJson(root).getBytes(StandardCharsets.UTF_8));
    }
}
