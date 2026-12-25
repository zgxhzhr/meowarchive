package io.github.zgxhzhr.meowarchive.exporter.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockIconRenderer;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockRenderOptions;
import io.github.zgxhzhr.meowarchive.exporter.render.ImageUtil;
import net.minecraft.block.properties.IProperty;
import net.minecraft.block.state.IBlockState;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;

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

    /**
     * 把方块状态和方块实体 NBT 整理成一份 NBTTagCompound，界面里的哈希/文件名也用它。
     */
    public static NBTTagCompound describe(IBlockState state, NBTTagCompound blockEntityTag) {
        NBTTagCompound out = new NBTTagCompound();
        out.setString("id", blockId(state));
        NBTTagCompound properties = new NBTTagCompound();
        for (Map.Entry<IProperty<?>, Comparable<?>> entry : state.getProperties().entrySet()) {
            properties.setString(entry.getKey().getName(), String.valueOf(entry.getValue()));
        }
        if (!properties.hasNoTags()) {
            out.setTag("properties", properties);
        }
        if (blockEntityTag != null && !blockEntityTag.hasNoTags()) {
            out.setTag("block_entity", blockEntityTag.copy());
        }
        return out;
    }

    /**
     * 生成 1.12.2 的 /setblock 方块参数：{@code id 元数据 {方块实体 NBT}}。
     *
     * <p>1.12 的指令用数字元数据而不是 {@code [属性=值]}；/fill 的参数顺序是
     * {@code id 元数据 模式 {NBT}}，需要自己把 {@code replace} 插在 NBT 前。
     */
    public static String commandBlock(IBlockState state, NBTTagCompound blockEntityTag) {
        StringBuilder sb = new StringBuilder(blockId(state));
        sb.append(' ').append(metadata(state));
        String tag = snbt(blockEntityTag);
        if (!tag.isEmpty()) {
            sb.append(' ').append(tag);
        }
        return sb.toString();
    }

    /** 复制给玩家查看的 SNBT：去掉指令自己会填的 id/x/y/z。 */
    public static String snbt(NBTTagCompound blockEntityTag) {
        if (blockEntityTag == null || blockEntityTag.hasNoTags()) {
            return "";
        }
        NBTTagCompound tag = blockEntityTag.copy();
        // 方块 id 和坐标由指令自己决定，留着反而会让粘贴出来的参数冗长
        tag.removeTag("id");
        tag.removeTag("x");
        tag.removeTag("y");
        tag.removeTag("z");
        return tag.hasNoTags() ? "" : tag.toString();
    }

    /** 方块注册名 + 关键属性值 + 内容哈希，避免不同状态/NBT 导出时互相覆盖。 */
    public static String fileName(IBlockState state, NBTTagCompound blockEntityTag) {
        String id = blockId(state);
        StringBuilder name = new StringBuilder(id.replace(':', '_').replace('/', '_'));
        StringBuilder values = new StringBuilder();
        for (Map.Entry<IProperty<?>, Comparable<?>> entry : state.getProperties().entrySet()) {
            values.append('_').append(entry.getValue());
        }
        String suffix = values.toString().replaceAll("[^a-zA-Z0-9_-]", "_");
        if (suffix.length() > 48) {
            suffix = suffix.substring(0, 48);
        }
        String hash = Integer.toHexString(describe(state, blockEntityTag).toString().hashCode());
        return name + suffix + "_" + hash;
    }

    private static void writeJson(Path file, IBlockState state, NBTTagCompound blockEntityTag)
            throws Exception {
        JsonObject root = new JsonObject();
        root.addProperty(io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.FIELD, io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.VERSION);
        root.addProperty("id", blockId(state));
        JsonObject properties = new JsonObject();
        for (Map.Entry<IProperty<?>, Comparable<?>> entry : state.getProperties().entrySet()) {
            properties.addProperty(entry.getKey().getName(), String.valueOf(entry.getValue()));
        }
        root.add("properties", properties);
        if (blockEntityTag != null && !blockEntityTag.hasNoTags()) {
            root.addProperty("block_entity", blockEntityTag.toString());
        }
        Files.write(file, GSON.toJson(root).getBytes(StandardCharsets.UTF_8));
    }

    private static String blockId(IBlockState state) {
        ResourceLocation id = state.getBlock().getRegistryName();
        return id == null ? state.getBlock().getClass().getSimpleName() : id.toString();
    }

    /** 1.12 的数字元数据；Forge 把 getMetaFromState 开成了 public。 */
    private static int metadata(IBlockState state) {
        try {
            return state.getBlock().getMetaFromState(state);
        } catch (Throwable t) {
            return 0;
        }
    }
}
