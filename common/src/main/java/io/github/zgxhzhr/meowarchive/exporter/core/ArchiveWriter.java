package io.github.zgxhzhr.meowarchive.exporter.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterVersion;
import io.github.zgxhzhr.meowarchive.exporter.render.ImageUtil;
import net.minecraft.world.item.BlockItem;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 按命名空间分目录输出导出 JSON：&lt;ns&gt;/&lt;ns&gt;_items.json、&lt;ns&gt;/&lt;ns&gt;_entities.json、
 * &lt;ns&gt;/&lt;ns&gt;_fluids.json 为每行一条；效果列表 &lt;ns&gt;/&lt;ns&gt;_effects.json 为一个 JSON 数组。
 */
public final class ArchiveWriter {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private ArchiveWriter() {
    }

    private record Archive(String namespace, Target.Kind kind) {
        Path file(Path root) {
            return root.resolve(namespace).resolve(namespace + "_" + kind.key + ".json");
        }
    }

    public static void write(Path root, List<Target> targets, boolean includeIcons, String neutralAs) throws IOException {
        Map<Archive, List<Target>> archives = new LinkedHashMap<>();
        for (Target target : targets) {
            Archive key = new Archive(target.namespace(), target.kind);
            archives.computeIfAbsent(key, ignored -> new ArrayList<>()).add(target);
        }
        for (var entry : archives.entrySet()) {
            Archive archive = entry.getKey();
            List<Target> sorted = entry.getValue();
            sorted.sort(Comparator.comparing(t -> t.id.toString()));
            // 同时只持有一条记录的 Base64。效果沿用缩进数组，另外三类沿用逐行 JSON。
            ExportFiles.writeText(archive.file(root), writer -> {
                if (archive.kind() == Target.Kind.EFFECT) {
                    var array = GSON.newJsonWriter(writer);
                    array.setIndent("  ");
                    array.beginArray();
                    for (Target t : sorted) {
                        GSON.toJson(ExporterVersion.stamp(entryJson(t, includeIcons, neutralAs)), array);
                    }
                    array.endArray();
                } else {
                    for (Target t : sorted) {
                        GSON.toJson(ExporterVersion.stamp(entryJson(t, includeIcons, neutralAs)), writer);
                        writer.write('\n');
                    }
                }
            });
        }
    }

    static JsonObject entryJson(Target t, boolean includeIcons, String neutralAs) {
        return switch (t.kind) {
            case ITEM -> itemJson(t, includeIcons);
            case ENTITY -> entityJson(t, includeIcons);
            case EFFECT -> effectJson(t, includeIcons, neutralAs);
            case FLUID -> fluidJson(t, includeIcons);
        };
    }

    private static JsonObject itemJson(Target t, boolean includeIcons) {
        JsonObject o = new JsonObject();
        o.addProperty("name", displayName(t));
        o.addProperty("englishName", t.nameEn);
        o.addProperty("registerName", PreviewWriter.giveName(t.stack));
        o.addProperty("type", t.stack.getItem() instanceof BlockItem ? "Block" : "Item");
        o.addProperty("maxStacksSize", t.stack.getMaxStackSize());
        o.addProperty("maxDurability", t.stack.getMaxDamage());
        o.addProperty("CreativeTabName", t.creativeTab);
        o.addProperty("OredictList", t.tags);
        o.addProperty("smallIcon", icon(t, 32, includeIcons));
        o.addProperty("largeIcon", icon(t, 128, includeIcons));
        return o;
    }

    private static JsonObject entityJson(Target t, boolean includeIcons) {
        JsonObject o = new JsonObject();
        o.addProperty("name", displayName(t));
        o.addProperty("Englishname", t.nameEn);
        o.addProperty("mod", t.namespace());
        o.addProperty("registerName", t.id.toString());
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
        o.addProperty("registerName", t.id.toString());
        String category = switch (t.effectCategory) {
            case "BENEFICIAL" -> "BUFF";
            case "HARMFUL" -> "DEBUFF";
            default -> "skip".equalsIgnoreCase(neutralAs) ? "BUFF" : neutralAs;
        };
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

    /** 流体：名字、着色、桶与静止贴图，有动画纹理时只输出一对动图，否则只输出一对静态图（静止贴图优先，退回桶物品）。 */
    private static JsonObject fluidJson(Target t, boolean includeIcons) {
        JsonObject o = new JsonObject();
        o.addProperty("name", displayName(t));
        o.addProperty("Englishname", t.nameEn);
        o.addProperty("mod", t.namespace());
        o.addProperty("registerName", t.id.toString());
        o.addProperty("color", t.effectiveFluidColor());
        if (t.fluidVariant != null && !t.fluidVariant.isBlank()) {
            o.addProperty("variant", t.fluidVariant);
        }
        o.addProperty("bucket", t.bucket.isEmpty()
                ? "" : net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(t.bucket.getItem()).toString());
        o.addProperty("stillTexture", t.stillTexture == null ? "" : t.stillTexture.toString());
        o.addProperty("flowingTexture", t.flowingTexture == null ? "" : t.flowingTexture.toString());
        o.addProperty("Icon", icon(t, 128, includeIcons));
        o.addProperty("IconSmall", icon(t, 32, includeIcons));
        o.addProperty("iconSource", t.icons.isEmpty() && t.animatedGifs.isEmpty() ? "" : t.fluidIconSource);
        o.addProperty("iconMode", "nearest");
        return o;
    }

    /** 优先中文名，缺失时回退英文名，避免只有 en_us 的模组导出空 name。 */
    private static String displayName(Target t) {
        return t.nameZh.isEmpty() ? t.nameEn : t.nameZh;
    }

    /** 物品和流体优先使用动图，其余使用 PNG。 */
    private static String icon(Target t, int size, boolean includeIcons) {
        if (!includeIcons) {
            return "";
        }
        byte[] gif = t.animatedGifs.get(size);
        if (gif != null) {
            return ImageUtil.base64Animated(gif);
        }
        var image = t.icons.get(size);
        return image == null ? "" : ImageUtil.base64(image);
    }

    private static String base64(Target t, int size, boolean includeIcons) {
        if (!includeIcons) {
            return "";
        }
        var image = t.icons.get(size);
        return image == null ? "" : ImageUtil.base64(image);
    }
}
