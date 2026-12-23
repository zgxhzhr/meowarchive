package io.github.zgxhzhr.meowarchive.exporter.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockIconRenderer;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockRenderOptions;
import io.github.zgxhzhr.meowarchive.exporter.render.ImageUtil;
import net.minecraft.block.Block;
import net.minecraft.block.properties.IProperty;
import net.minecraft.block.state.IBlockState;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.BlockPos;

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
    public static String export(IBlockState state, BlockPos pos, NBTTagCompound blockEntityTag,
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

    /** 方块注册名；1.8.9 的 Block#getRegistryName 已经带命名空间。 */
    public static String blockId(Block block) {
        if (block == null) {
            return "minecraft:air";
        }
        try {
            String name = block.getRegistryName();
            if (name != null) {
                return name;
            }
        } catch (Throwable ignored) {
            // 注册表不可用时退回类名
        }
        Object name = Block.blockRegistry.getNameForObject(block);
        return name == null ? "unknown:" + block.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT)
                : name.toString();
    }

    /**
     * 把方块状态和方块实体 NBT 整理成一份 CompoundTag，界面里的“复制参数”也用它。
     */
    public static NBTTagCompound describe(IBlockState state, NBTTagCompound blockEntityTag) {
        NBTTagCompound out = new NBTTagCompound();
        out.setString("id", blockId(state.getBlock()));
        NBTTagCompound properties = new NBTTagCompound();
        for (Map.Entry entry : state.getProperties().entrySet()) {
            IProperty property = (IProperty) entry.getKey();
            properties.setString(property.getName(), String.valueOf(entry.getValue()));
        }
        if (!properties.hasNoTags()) {
            out.setTag("properties", properties);
        }
        if (blockEntityTag != null && !blockEntityTag.hasNoTags()) {
            out.setTag("block_entity", blockEntityTag);
        }
        return out;
    }

    /**
     * 生成 /setblock 能直接使用的方块参数：{@code 方块id 数据值 replace {方块实体 NBT}}。
     *
     * <p>1.8.9 的 {@code /setblock} 仍然只接受“方块 id + 数字 metadata”，
     * 不解析 1.13 之后的方括号状态（{@code id[prop=value]}），
     * 而且 NBT 必须放在处理方式之后；/fill 也不支持 NBT。界面里会一并提示。
     */
    public static String commandBlock(IBlockState state, NBTTagCompound blockEntityTag) {
        StringBuilder sb = new StringBuilder(blockId(state.getBlock()));
        int metadata;
        try {
            metadata = state.getBlock().getMetaFromState(state);
        } catch (Throwable t) {
            metadata = 0;
        }
        sb.append(' ').append(metadata);
        if (blockEntityTag != null && !blockEntityTag.hasNoTags()) {
            NBTTagCompound tag = copyWithoutPosition(blockEntityTag);
            if (!tag.hasNoTags()) {
                sb.append(" replace ").append(tag);
            }
        }
        return sb.toString();
    }

    /** 方块注册名 + 关键属性值 + 内容哈希，避免不同状态/NBT 导出时互相覆盖。 */
    public static String fileName(IBlockState state, NBTTagCompound blockEntityTag) {
        StringBuilder name = new StringBuilder(blockId(state.getBlock())
                .replace(':', '_').replace('/', '_'));
        StringBuilder values = new StringBuilder();
        for (Map.Entry entry : state.getProperties().entrySet()) {
            values.append('_').append(String.valueOf(entry.getValue()));
        }
        String suffix = values.toString().replaceAll("[^a-zA-Z0-9_-]", "_");
        if (suffix.length() > 48) {
            suffix = suffix.substring(0, 48);
        }
        String hash = Integer.toHexString(describe(state, blockEntityTag).toString().hashCode());
        return name + suffix + "_" + hash;
    }

    private static NBTTagCompound copyWithoutPosition(NBTTagCompound source) {
        NBTTagCompound copy = (NBTTagCompound) source.copy();
        // 方块 id 和坐标由指令自己决定，留着反而会让粘贴出来的参数冗长
        copy.removeTag("id");
        copy.removeTag("x");
        copy.removeTag("y");
        copy.removeTag("z");
        return copy;
    }

    private static void writeJson(Path file, IBlockState state, NBTTagCompound blockEntityTag)
            throws Exception {
        JsonObject root = new JsonObject();
        root.addProperty(io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.FIELD, io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.VERSION);
        root.addProperty("id", blockId(state.getBlock()));
        JsonObject properties = new JsonObject();
        for (Map.Entry entry : state.getProperties().entrySet()) {
            IProperty property = (IProperty) entry.getKey();
            properties.addProperty(property.getName(), String.valueOf(entry.getValue()));
        }
        root.add("properties", properties);
        if (blockEntityTag != null && !blockEntityTag.hasNoTags()) {
            root.addProperty("block_entity", blockEntityTag.toString());
        }
        Files.write(file, GSON.toJson(root).getBytes(StandardCharsets.UTF_8));
    }
}
