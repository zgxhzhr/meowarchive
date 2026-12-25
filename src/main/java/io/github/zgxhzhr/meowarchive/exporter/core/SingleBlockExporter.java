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
import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTTagCompound;

import java.awt.image.BufferedImage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/**
 * 单方块导出：按配置的尺寸各渲染一张 PNG，同时把方块状态与方块实体 NBT 写进一份 JSON。
 *
 * <p>1.7.10 没有 IBlockState，方块状态就是 metadata；JSON 里用 metadata 字段代替 properties。
 */
public final class SingleBlockExporter {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

    private SingleBlockExporter() {
    }

    /** 返回给界面展示的结果文本。 */
    public static String export(Block block, int metadata, int x, int y, int z,
                                NBTTagCompound blockEntityTag, BlockRenderOptions options,
                                List<Integer> sizes) {
        if (block == null) {
            return "没有可导出的方块";
        }
        if (sizes == null || sizes.isEmpty()) {
            return "至少选择一个尺寸";
        }
        Path dir = ExporterConfig.get().outputPath().resolve("single").resolve("blocks");
        String base = fileName(block, metadata, blockEntityTag);
        try {
            Files.createDirectories(dir);
        } catch (Exception e) {
            return "无法创建输出目录：" + e.getMessage();
        }

        String lastError = "";
        try {
            writeJson(dir.resolve(base + ".json"), block, metadata, blockEntityTag);
        } catch (Exception e) {
            lastError = "JSON 写入失败：" + e.getMessage();
        }

        int ok = 0;
        for (int size : sizes) {
            try {
                BufferedImage image = BlockIconRenderer.render(block, metadata, x, y, z,
                        blockEntityTag, size, options);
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

    /** 方块注册名；1.7.10 的注册表返回带命名空间的字符串。 */
    public static String blockId(Block block) {
        if (block == null) {
            return "minecraft:air";
        }
        try {
            Object name = Block.blockRegistry.getNameForObject(block);
            if (name != null) {
                return name.toString();
            }
        } catch (Throwable ignored) {
            // 注册表不可用时退回类名
        }
        return "unknown:" + block.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * 把方块状态和方块实体 NBT 整理成一份 CompoundTag，界面里的“复制参数”也用它。
     */
    public static NBTTagCompound describe(Block block, int metadata, NBTTagCompound blockEntityTag) {
        NBTTagCompound out = new NBTTagCompound();
        out.setString("id", blockId(block));
        out.setInteger("metadata", metadata);
        if (blockEntityTag != null && !blockEntityTag.hasNoTags()) {
            out.setTag("block_entity", blockEntityTag);
        }
        return out;
    }

    /**
     * 生成 /setblock 能直接使用的方块参数：{@code 方块id 数据值 replace {方块实体 NBT}}。
     *
     * <p>1.7.10 的指令是 {@code /setblock <x> <y> <z> <方块> [数据值] [处理方式] [NBT]}，
     * NBT 必须放在处理方式之后，方块状态用数据值表示，也没有 /fill；
     * 界面里会提示这段参数只适用于 /setblock。
     */
    public static String commandBlock(Block block, int metadata, NBTTagCompound blockEntityTag) {
        StringBuilder sb = new StringBuilder(blockId(block));
        sb.append(' ').append(metadata);
        if (blockEntityTag != null && !blockEntityTag.hasNoTags()) {
            NBTTagCompound tag = copyWithoutPosition(blockEntityTag);
            if (!tag.hasNoTags()) {
                sb.append(" replace ").append(tag);
            }
        }
        return sb.toString();
    }

    /** 方块注册名 + 数据值 + 内容哈希，避免不同状态/NBT 导出时互相覆盖。 */
    public static String fileName(Block block, int metadata, NBTTagCompound blockEntityTag) {
        String name = blockId(block).replace(':', '_').replace('/', '_');
        String hash = Integer.toHexString(describe(block, metadata, blockEntityTag).toString().hashCode());
        return name + "_" + metadata + "_" + hash;
    }

    private static NBTTagCompound copyWithoutPosition(NBTTagCompound source) {
        NBTTagCompound copy = new NBTTagCompound();
        for (Object keyObject : source.func_150296_c()) {
            String key = String.valueOf(keyObject);
            // 方块 id 和坐标由指令自己决定，留着反而会让粘贴出来的参数冗长
            if ("id".equals(key) || "x".equals(key) || "y".equals(key) || "z".equals(key)) {
                continue;
            }
            NBTBase value = source.getTag(key);
            if (value != null) {
                copy.setTag(key, value);
            }
        }
        return copy;
    }

    private static void writeJson(Path file, Block block, int metadata,
                                  NBTTagCompound blockEntityTag) throws Exception {
        JsonObject root = new JsonObject();
        root.addProperty(io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.FIELD, io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.VERSION);
        root.addProperty("id", blockId(block));
        root.addProperty("metadata", metadata);
        if (blockEntityTag != null && !blockEntityTag.hasNoTags()) {
            root.addProperty("block_entity", blockEntityTag.toString());
        }
        Files.write(file, GSON.toJson(root).getBytes(StandardCharsets.UTF_8));
    }
}
