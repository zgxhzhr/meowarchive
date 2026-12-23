package io.github.zgxhzhr.meowarchive.exporter.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.render.ImageUtil;
import net.minecraft.item.ItemBlock;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;

/**
 * 按命名空间分目录输出导出 JSON：&lt;ns&gt;/&lt;ns&gt;_items.json、&lt;ns&gt;/&lt;ns&gt;_entities.json、
 * &lt;ns&gt;/&lt;ns&gt;_fluids.json 为每行一条；效果列表 &lt;ns&gt;/&lt;ns&gt;_effects.json 为一个 JSON 数组。
 */
public final class ArchiveWriter {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private ArchiveWriter() {
    }

    public static void write(Path root, List<Target> targets, boolean includeIcons, String neutralAs)
            throws IOException {
        Map<String, List<Target>> items = new LinkedHashMap<>();
        Map<String, List<Target>> entities = new LinkedHashMap<>();
        Map<String, List<Target>> effects = new LinkedHashMap<>();
        Map<String, List<Target>> fluids = new LinkedHashMap<>();
        for (Target target : targets) {
            if (target.kind == Target.Kind.ITEM) {
                group(items, target.namespace()).add(target);
            } else if (target.kind == Target.Kind.ENTITY) {
                group(entities, target.namespace()).add(target);
            } else if (target.kind == Target.Kind.EFFECT) {
                group(effects, target.namespace()).add(target);
            } else if (target.kind == Target.Kind.FLUID) {
                group(fluids, target.namespace()).add(target);
            }
        }
        for (Map.Entry<String, List<Target>> entry : items.entrySet()) {
            writeJsonl(root.resolve(entry.getKey()).resolve(entry.getKey() + "_items.json"),
                    itemLines(entry.getValue(), includeIcons));
        }
        for (Map.Entry<String, List<Target>> entry : entities.entrySet()) {
            writeJsonl(root.resolve(entry.getKey()).resolve(entry.getKey() + "_entities.json"),
                    entityLines(entry.getValue(), includeIcons));
        }
        for (Map.Entry<String, List<Target>> entry : effects.entrySet()) {
            writeJsonArray(root.resolve(entry.getKey()).resolve(entry.getKey() + "_effects.json"),
                    effectLines(entry.getValue(), includeIcons, neutralAs));
        }
        for (Map.Entry<String, List<Target>> entry : fluids.entrySet()) {
            writeJsonl(root.resolve(entry.getKey()).resolve(entry.getKey() + "_fluids.json"),
                    fluidLines(entry.getValue(), includeIcons));
        }
        // 合并文件：物品 → 实体 → 效果依次排列，每条补 kind 字段
//         // 合并文件默认不产出，需要时在配置里把 writeAllJson 设为 true
//         if (!ExporterConfig.get().writeAllJson) {
//             return;
//         }
//         TreeSet<String> namespaces = new TreeSet<>();
//         namespaces.addAll(items.keySet());
//         namespaces.addAll(entities.keySet());
//         namespaces.addAll(effects.keySet());
//         for (String ns : namespaces) {
//             List<JsonObject> lines = new ArrayList<>();
//             appendMerged(lines, items.get(ns), includeIcons, neutralAs);
//             appendMerged(lines, entities.get(ns), includeIcons, neutralAs);
//             appendMerged(lines, effects.get(ns), includeIcons, neutralAs);
//             writeJsonl(root.resolve(ns).resolve(ns + "_all.json"), lines);
//         }
    }

    private static List<Target> group(Map<String, List<Target>> map, String ns) {
        List<Target> list = map.get(ns);
        if (list == null) {
            list = new ArrayList<>();
            map.put(ns, list);
        }
        return list;
    }

    private static List<JsonObject> itemLines(List<Target> targets, boolean includeIcons) {
        List<JsonObject> lines = new ArrayList<>();
        for (Target t : sorted(targets)) {
            lines.add(itemJson(t, includeIcons));
        }
        return lines;
    }

    private static List<JsonObject> entityLines(List<Target> targets, boolean includeIcons) {
        List<JsonObject> lines = new ArrayList<>();
        for (Target t : sorted(targets)) {
            lines.add(entityJson(t, includeIcons));
        }
        return lines;
    }

    private static List<JsonObject> effectLines(List<Target> targets, boolean includeIcons, String neutralAs) {
        List<JsonObject> lines = new ArrayList<>();
        for (Target t : sorted(targets)) {
            lines.add(effectJson(t, includeIcons, neutralAs));
        }
        return lines;
    }

    private static List<JsonObject> fluidLines(List<Target> targets, boolean includeIcons) {
        List<JsonObject> lines = new ArrayList<>();
        for (Target t : sorted(targets)) {
            lines.add(fluidJson(t, includeIcons));
        }
        return lines;
    }

    private static List<Target> sorted(List<Target> targets) {
        List<Target> copy = new ArrayList<>(targets);
        copy.sort(Comparator.comparing((Target t) -> t.registerName())
                .thenComparingInt(t -> t.stack == null ? 0 : t.stack.getItemDamage()));
        return copy;
    }

    private static void appendMerged(List<JsonObject> lines, List<Target> targets,
                                     boolean includeIcons, String neutralAs) {
        if (targets == null) {
            return;
        }
        for (Target t : sorted(targets)) {
            JsonObject o;
            if (t.kind == Target.Kind.ITEM) {
                o = itemJson(t, includeIcons);
            } else if (t.kind == Target.Kind.ENTITY) {
                o = entityJson(t, includeIcons);
            } else if (t.kind == Target.Kind.FLUID) {
                o = fluidJson(t, includeIcons);
            } else {
                o = effectJson(t, includeIcons, neutralAs);
            }
            o.addProperty("kind", t.kind.name().toLowerCase(Locale.ROOT));
            lines.add(o);
        }
    }

    private static JsonObject itemJson(Target t, boolean includeIcons) {
        JsonObject o = new JsonObject();
        o.addProperty("name", displayName(t));
        o.addProperty("englishName", t.nameEn);
        // 物品写 /give 写法（含元数据与 NBT），与预览页保持一致
        o.addProperty("registerName", PreviewWriter.giveName(t.stack));
        o.addProperty("metadata", t.stack.getItemDamage());
        o.addProperty("type", t.stack.getItem() instanceof ItemBlock ? "Block" : "Item");
        o.addProperty("maxStacksSize", t.stack.getMaxStackSize());
        // 部分下游流水线读 maxStackSize，这里同时输出一份别名；maxStacksSize 仍是正式字段
        o.addProperty("maxStackSize", t.stack.getMaxStackSize());
        o.addProperty("maxDurability", t.stack.getMaxDamage());
        o.addProperty("CreativeTabName", t.creativeTab);
        o.addProperty("OredictList", t.tags);
        o.addProperty("smallIcon", itemIcon(t, 32, includeIcons));
        o.addProperty("largeIcon", itemIcon(t, 128, includeIcons));
        return o;
    }

    private static JsonObject entityJson(Target t, boolean includeIcons) {
        JsonObject o = new JsonObject();
        o.addProperty("name", displayName(t));
        o.addProperty("Englishname", t.nameEn);
        o.addProperty("mod", t.namespace());
        o.addProperty("registerName", t.registerName());
        o.addProperty("Icon", base64(t, 128, includeIcons));
        o.addProperty("IconSmall", base64(t, 32, includeIcons));
        o.addProperty("iconSource", t.icons.isEmpty() ? "" : "render");
        o.addProperty("noVisual", t.noVisual);
        o.addProperty("suspect", t.suspect);
        if (t.suspect && !t.suspectReason.isEmpty()) {
            o.addProperty("suspectReason", t.suspectReason);
        }
        if (!t.renderer.isEmpty()) {
            o.addProperty("renderer", t.renderer);
        }
        return o;
    }

    private static JsonObject effectJson(Target t, boolean includeIcons, String neutralAs) {
        JsonObject o = new JsonObject();
        o.addProperty("name", displayName(t));
        o.addProperty("Englishname", t.nameEn);
        o.addProperty("mod", t.namespace());
        o.addProperty("registerName", t.registerName());
        String category;
        if ("BENEFICIAL".equals(t.effectCategory)) {
            category = "BUFF";
        } else if ("HARMFUL".equals(t.effectCategory)) {
            category = "DEBUFF";
        } else {
            category = "skip".equalsIgnoreCase(neutralAs) ? "BUFF" : neutralAs;
        }
        o.addProperty("category", category);
        o.addProperty("effectCategory", t.effectCategory);
        o.addProperty("color", t.color);
        o.addProperty("instant", t.instant);
        o.addProperty("Icon", base64(t, 128, includeIcons));
        o.addProperty("IconSmall", base64(t, 32, includeIcons));
        o.addProperty("iconSource", "sprite");
        o.addProperty("iconMode", "nearest");
        int actual = t.icons.containsKey(128) ? ImageUtil.colorCount(t.icons.get(128)) : 0;
        o.addProperty("iconColorCount", actual);
        o.addProperty("iconExpectedColorCount", t.expectedColorCount);
        o.addProperty("nameSource", !t.nameZh.isEmpty() ? "zh_cn" : (!t.nameEn.isEmpty() ? "en_us" : "none"));
        o.add("warnings", new JsonArray());
        return o;
    }

    /** 流体：名字、着色、桶与静止贴图，主图标与 IconStill 同源（静止贴图优先，退回桶物品）。 */
    private static JsonObject fluidJson(Target t, boolean includeIcons) {
        JsonObject o = new JsonObject();
        o.addProperty("name", displayName(t));
        o.addProperty("Englishname", t.nameEn);
        o.addProperty("mod", t.namespace());
        o.addProperty("registerName", t.registerName());
        o.addProperty("color", t.fluidColor);
        o.addProperty("bucket", bucketName(t));
        o.addProperty("stillTexture", t.stillTexture == null ? "" : t.stillTexture.toString());
        o.addProperty("flowingTexture", t.flowingTexture == null ? "" : t.flowingTexture.toString());
        o.addProperty("Icon", itemIcon(t, 128, includeIcons));
        o.addProperty("IconSmall", stillSmallIcon(t, 32, includeIcons));
        o.addProperty("iconSource", t.icons.isEmpty() ? "" : t.fluidIconSource);
        o.addProperty("iconMode", "nearest");
        // 平面图标（静止贴图/桶）也保留一份
        o.addProperty("IconStill", stillBase64(t, 128, includeIcons));
        o.addProperty("IconStillSmall", stillBase64(t, 32, includeIcons));
        o.addProperty("stillIconSource", t.stillIcons.isEmpty() ? "" : t.fluidStillIconSource);
        return o;
    }

    private static String bucketName(Target t) {
        if (t.bucket == null || t.bucket.getItem() == null) {
            return "";
        }
        try {
            net.minecraft.util.ResourceLocation id =
                    net.minecraft.item.Item.itemRegistry.getNameForObject(t.bucket.getItem());
            return id == null ? "" : id.toString();
        } catch (Throwable e) {
            return "";
        }
    }

    /** 流体主图标：动画流体的 GIF 优先，其余维持 PNG。 */
    private static String fluidIcon(Target t, int size, boolean includeIcons) {
        return itemIcon(t, size, includeIcons);
    }

    private static String stillBase64(Target t, int size, boolean includeIcons) {
        if (!includeIcons) {
            return "";
        }
        byte[] animated = t.stillAnimatedGifs.get(size);
        if (animated != null) {
            return ImageUtil.base64Animated(animated);
        }
        java.awt.image.BufferedImage image = t.stillIcons.get(size);
        return image == null ? "" : ImageUtil.base64(image);
    }

    /** 流体小图标：动画静止贴图优先输出动图，其次平面 PNG，最后退回主图标。 */
    private static String stillSmallIcon(Target t, int size, boolean includeIcons) {
        String still = stillBase64(t, size, includeIcons);
        return still.isEmpty() ? fluidIcon(t, size, includeIcons) : still;
    }

    /** 优先中文名，缺失时回退英文名，避免只有 en_us 的模组导出空 name。 */
    private static String displayName(Target t) {
        return t.nameZh.isEmpty() ? t.nameEn : t.nameZh;
    }

    /** 物品图标：动画物品优先输出动图裸 base64，其余维持 PNG。 */
    private static String itemIcon(Target t, int size, boolean includeIcons) {
        if (!includeIcons) {
            return "";
        }
        byte[] animated = t.animatedGifs.get(size);
        if (animated != null) {
            return ImageUtil.base64Animated(animated);
        }
        java.awt.image.BufferedImage image = t.icons.get(size);
        return image == null ? "" : ImageUtil.base64(image);
    }

    private static String base64(Target t, int size, boolean includeIcons) {
        if (!includeIcons) {
            return "";
        }
        java.awt.image.BufferedImage image = t.icons.get(size);
        return image == null ? "" : ImageUtil.base64(image);
    }

    private static void writeJsonl(Path file, List<JsonObject> lines) throws IOException {
        Files.createDirectories(file.getParent());
        StringBuilder sb = new StringBuilder();
        for (JsonObject line : lines) {
            io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.stamp(line);
            sb.append(GSON.toJson(line)).append('\n');
        }
        Files.write(file, sb.toString().getBytes(StandardCharsets.UTF_8));
    }

    /** 写成缩进良好的 JSON 数组，效果列表整份读取更方便。 */
    private static void writeJsonArray(Path file, List<JsonObject> entries) throws IOException {
        Files.createDirectories(file.getParent());
        JsonArray array = new JsonArray();
        for (JsonObject entry : entries) {
            array.add(io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.stamp(entry));
        }
        Files.write(file,
                new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(array)
                        .getBytes(StandardCharsets.UTF_8));
    }
}
