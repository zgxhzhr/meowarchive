package io.github.zgxhzhr.meowarchive.exporter.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.render.ImageUtil;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;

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

    public static void write(Path root, List<Target> targets, boolean includeIcons, String neutralAs)
            throws IOException {
        Map<Path, List<Target>> groups = new LinkedHashMap<>();
        for (Target target : targets) {
            String ns = target.namespace();
            Path file = root.resolve(ns).resolve(ns + "_" + target.kind.key + ".json");
            groups.computeIfAbsent(file, ignored -> new ArrayList<>()).add(target);
        }
        for (Map.Entry<Path, List<Target>> group : groups.entrySet()) {
            List<Target> entries = group.getValue();
            entries.sort(Comparator.comparing((Target t) -> t.id.toString())
                    .thenComparingInt(t -> t.stack == null ? 0 : t.stack.getMetadata()));
            // 保留老版本的效果数组，其余按行写入，避免同时保留所有图标的 Base64。
            boolean array = entries.get(0).kind == Target.Kind.EFFECT;
            ExportFiles.writeText(group.getKey(), writer -> {
                if (array) writer.write("[\n");
                for (int i = 0; i < entries.size(); i++) {
                    if (array && i != 0) writer.write(",\n");
                    JsonObject entry = entryJson(entries.get(i), includeIcons, neutralAs);
                    io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.stamp(entry);
                    GSON.toJson(entry, writer);
                    if (!array) writer.write('\n');
                }
                if (array) writer.write("\n]");
            });
        }
    }

    private static JsonObject entryJson(Target t, boolean icons, String neutralAs) {
        switch (t.kind) {
            case ITEM: return itemJson(t, icons);
            case ENTITY: return entityJson(t, icons);
            case EFFECT: return effectJson(t, icons, neutralAs);
            case FLUID: return fluidJson(t, icons);
            default: throw new IllegalArgumentException(t.kind.name());
        }
    }

    private static JsonObject itemJson(Target t, boolean includeIcons) {
        JsonObject o = new JsonObject();
        o.addProperty("name", displayName(t));
        o.addProperty("englishName", t.nameEn);
        // 物品写 /give 写法（含元数据与 NBT），与预览页保持一致
        o.addProperty("registerName", PreviewWriter.giveName(t.stack));
        o.addProperty("metadata", t.stack.getMetadata());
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

    /** 流体：名字、着色、桶与静止贴图，有动画纹理时只输出一对动图，否则只输出一对静态图（静止贴图优先，退回桶物品）。 */
    private static JsonObject fluidJson(Target t, boolean includeIcons) {
        JsonObject o = new JsonObject();
        o.addProperty("name", displayName(t));
        o.addProperty("Englishname", t.nameEn);
        o.addProperty("mod", t.namespace());
        o.addProperty("registerName", t.id.toString());
        o.addProperty("color", t.fluidColor);
        o.addProperty("bucket", t.bucket.isEmpty() ? "" : itemName(t.bucket));
        o.addProperty("stillTexture", t.stillTexture == null ? "" : t.stillTexture.toString());
        o.addProperty("flowingTexture", t.flowingTexture == null ? "" : t.flowingTexture.toString());
        o.addProperty("Icon", fluidIcon(t, 128, includeIcons));
        o.addProperty("IconSmall", fluidIcon(t, 32, includeIcons));
        o.addProperty("iconSource", t.icons.isEmpty() && t.animatedGifs.isEmpty() ? "" : t.fluidIconSource);
        o.addProperty("iconMode", "nearest");
        return o;
    }

    private static String itemName(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return "";
        }
        net.minecraft.util.ResourceLocation id = net.minecraftforge.fml.common.registry.ForgeRegistries.ITEMS
                .getKey(stack.getItem());
        return id == null ? "" : id.toString();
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

    /** 流体主图标：动画流体的动图优先，其余维持 PNG。 */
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
}
