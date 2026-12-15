package io.github.zgxhzhr.meowarchive.exporter.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.render.ImageUtil;
import net.minecraft.item.ItemBlock;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * 为每个命名空间生成单文件预览页 &lt;ns&gt;/preview.html。
 * 图标以 base64 内嵌，每条资料附折叠的原始 JSON（base64 折叠为长度说明），
 * 支持按类型筛选与关键字搜索。
 */
public final class PreviewWriter {
    private static final Gson PRETTY = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static String template;

    private static final String FIELDS =
            "<table><tbody>\n"
                    + "<tr><th>物品/方块</th><td>name、englishName、registerName、metadata、type、maxStacksSize、"
                    + "maxStackSize、maxDurability、CreativeTabName、OredictList、smallIcon、largeIcon、kind</td></tr>\n"
                    + "<tr><th>实体</th><td>name、Englishname、mod、registerName、Icon、IconSmall、iconSource、"
                    + "noVisual、suspect、renderer、kind</td></tr>\n"
                    + "<tr><th>效果</th><td>name、Englishname、mod、registerName、category、effectCategory、color、"
                    + "instant、Icon、IconSmall、iconSource、iconMode、kind</td></tr>\n"
                    + "<tr><th>流体</th><td>name、Englishname、mod、registerName、color、bucket、stillTexture、"
                    + "flowingTexture、Icon、IconSmall、iconSource、iconMode、IconStill、IconStillSmall、"
                    + "stillIconSource、kind</td></tr>\n"
                    + "</tbody></table>";

    private PreviewWriter() {
    }

    public static void write(Path root, List<Target> targets) throws IOException {
        Map<String, List<Target>> byNamespace = new TreeMap<>();
        for (Target target : targets) {
            List<Target> list = byNamespace.get(target.namespace());
            if (list == null) {
                list = new ArrayList<>();
                byNamespace.put(target.namespace(), list);
            }
            list.add(target);
        }
        for (Map.Entry<String, List<Target>> entry : byNamespace.entrySet()) {
            String ns = entry.getKey();
            List<Target> list = new ArrayList<>(entry.getValue());
            Collections.sort(list, new Comparator<Target>() {
                @Override
                public int compare(Target a, Target b) {
                    int kind = a.kind.compareTo(b.kind);
                    if (kind != 0) {
                        return kind;
                    }
                    int id = a.id.toString().compareTo(b.id.toString());
                    if (id != 0) {
                        return id;
                    }
                    int ma = a.stack == null ? 0 : a.stack.getItemDamage();
                    int mb = b.stack == null ? 0 : b.stack.getItemDamage();
                    return Integer.compare(ma, mb);
                }
            });
            Path dir = root.resolve(ns);
            Files.createDirectories(dir);
            Files.write(dir.resolve("preview.html"), html(ns, list).getBytes(StandardCharsets.UTF_8));
        }
    }

    private static String html(String ns, List<Target> targets) {
        int items = 0;
        int blocks = 0;
        int entities = 0;
        int effects = 0;
        int fluids = 0;
        int withIcon = 0;
        int suspects = 0;
        List<String> noVisual = new ArrayList<>();
        StringBuilder cards = new StringBuilder();
        for (Target t : targets) {
            if (t.kind == Target.Kind.ITEM) {
                items++;
                if (t.stack.getItem() instanceof ItemBlock) {
                    blocks++;
                }
            } else if (t.kind == Target.Kind.ENTITY) {
                entities++;
                if (t.noVisual) {
                    noVisual.add(t.registerName());
                }
            } else if (t.kind == Target.Kind.FLUID) {
                fluids++;
                if (t.noVisual) {
                    noVisual.add(t.registerName());
                }
            } else {
                effects++;
            }
            if (t.icons.containsKey(128) || t.icons.containsKey(32)) {
                withIcon++;
            }
            if (t.suspect) {
                suspects++;
            }
            cards.append(card(t));
        }
        StringBuilder noVisualLine = new StringBuilder();
        if (noVisual.isEmpty()) {
            noVisualLine.append("无");
        } else {
            noVisualLine.append(noVisual.size()).append(" 条：");
            for (int i = 0; i < noVisual.size(); i++) {
                if (i > 0) {
                    noVisualLine.append("、");
                }
                noVisualLine.append(noVisual.get(i));
            }
        }
        return template()
                .replace("__NS__", esc(ns))
                .replace("__TOTAL__", String.valueOf(targets.size()))
                .replace("__ITEMS__", String.valueOf(items))
                .replace("__BLOCKS__", String.valueOf(blocks))
                .replace("__ENTITIES__", String.valueOf(entities))
                .replace("__EFFECTS__", String.valueOf(effects))
                .replace("__FLUIDS__", String.valueOf(fluids))
                .replace("__WITHICON__", String.valueOf(withIcon))
                .replace("__SUSPECTS__", String.valueOf(suspects))
                .replace("__NOVISUAL__", esc(noVisualLine.toString()))
                .replace("__FIELDS__", FIELDS)
                .replace("__CARDS__", cards.toString());
    }

    private static String card(Target t) {
        String kind = t.kind.name().toLowerCase(Locale.ROOT);
        Icon img = icon(t);
        StringBuilder badges = new StringBuilder();
        if (t.kind == Target.Kind.ENTITY && t.noVisual) {
            badges.append("<span class=\"badge warn\">无可见模型</span>");
        }
        if (t.suspect) {
            badges.append("<span class=\"badge warn\">可疑</span>");
        }
        Icon small = smallIcon(t);
        String thumb = "<div class=\"thumbs\">"
                + (img == null
                        ? "<div class=\"noicon\">无图标</div>"
                        : "<img src=\"data:image/" + img.mime() + ";base64," + img.base64() + "\" alt=\"\">")
                + (small == null ? "" : "<img class=\"sm\" src=\"data:image/" + small.mime() + ";base64," + small.base64() + "\" alt=\"\">")
                + "</div>";
        String meta = meta(t);
        String regName = t.kind == Target.Kind.ITEM ? giveName(t.stack) : t.registerName();
        String reg = "<div class=\"reg\">注册名：<code>" + esc(regName) + "</code></div>";
        String search = (t.nameZh + " " + t.nameEn + " " + t.registerName()).toLowerCase(Locale.ROOT);
        // 先把整段卡片拼成一个字符串再替换，否则链式 replace 只会作用在最后一个字面量上
        String card = "<article class=\"card\" data-k=\"__KIND__\" data-s=\"__SEARCH__\">\n"
                + "<div class=\"top\">__THUMB__<div>\n"
                + "<div class=\"name\">__NAME__</div>\n"
                + "<div class=\"sub\">__EN__</div>\n"
                + "__BADGES__\n"
                + "<div class=\"meta\">__META__</div>\n"
                + "__REG__\n"
                + "</div></div>\n"
                + "<details><summary>原始 JSON</summary><pre class=\"raw\">__RAW__</pre></details>\n"
                + "</article>";
        return card.replace("__KIND__", kind)
                .replace("__SEARCH__", esc(search))
                .replace("__THUMB__", thumb)
                .replace("__NAME__", esc(displayName(t)))
                .replace("__EN__", esc(t.nameEn))
                .replace("__BADGES__", badges.toString())
                .replace("__META__", esc(meta))
                .replace("__REG__", reg)
                .replace("__RAW__", esc(rawJson(t, kind)));
    }

    private static String meta(Target t) {
        if (t.kind == Target.Kind.ITEM) {
            int metadata = t.stack.getItemDamage();
            return String.format("%s · %s%s · 堆叠 %d · 耐久 %d · 创造栏 %s",
                    t.stack.getItem() instanceof ItemBlock ? "Block" : "Item",
                    t.registerName(), metadata == 0 ? "" : " · 元数据 " + metadata,
                    t.stack.getMaxStackSize(), t.stack.getMaxDamage(),
                    t.creativeTab.isEmpty() ? "未知" : t.creativeTab);
        }
        if (t.kind == Target.Kind.ENTITY) {
            return String.format("Entity · %s%s", t.registerName(),
                    t.renderer.isEmpty() ? "" : " · 渲染器 " + t.renderer);
        }
        if (t.kind == Target.Kind.FLUID) {
            return String.format("Fluid · %s · %s%s", t.registerName(),
                    t.fluidColor < 0 ? "颜色未知"
                            : String.format("颜色 #%06X", t.fluidColor & 0xFFFFFF),
                    t.bucket == null || t.bucket.getItem() == null ? ""
                            : " · 容器 " + bucketId(t));
        }
        return String.format("Effect · %s · %s%s", t.registerName(),
                t.effectCategory, t.instant ? " · 瞬间" : "");
    }

    private static String bucketId(Target t) {
        try {
            net.minecraft.util.ResourceLocation id =
                    net.minecraft.item.Item.itemRegistry.getNameForObject(t.bucket.getItem());
            return id == null ? "" : id.toString();
        } catch (Throwable e) {
            return "";
        }
    }

    /** 与导出文件同构的原始 JSON，图标字段折叠为长度说明。 */
    private static String rawJson(Target t, String kind) {
        JsonObject o = new JsonObject();
        o.addProperty("name", displayName(t));
        if (t.kind == Target.Kind.ITEM) {
            o.addProperty("englishName", t.nameEn);
        } else {
            o.addProperty("Englishname", t.nameEn);
            o.addProperty("mod", t.namespace());
        }
        // 物品的注册名要用 /give 写法（含元数据与 NBT），实体/效果/流体仍用注册表键
        o.addProperty("registerName", t.kind == Target.Kind.ITEM ? giveName(t.stack) : t.registerName());
        if (t.kind == Target.Kind.ITEM) {
            o.addProperty("metadata", t.stack.getItemDamage());
            o.addProperty("type", t.stack.getItem() instanceof ItemBlock ? "Block" : "Item");
            o.addProperty("maxStacksSize", t.stack.getMaxStackSize());
            o.addProperty("maxStackSize", t.stack.getMaxStackSize());
            o.addProperty("maxDurability", t.stack.getMaxDamage());
            o.addProperty("CreativeTabName", t.creativeTab);
            o.addProperty("OredictList", t.tags);
            o.addProperty("smallIcon", foldedItemIcon(t, 32));
            o.addProperty("largeIcon", foldedItemIcon(t, 128));
        } else if (t.kind == Target.Kind.ENTITY) {
            o.addProperty("Icon", folded(t, 128));
            o.addProperty("IconSmall", folded(t, 32));
            o.addProperty("iconSource", t.icons.isEmpty() ? "" : "render");
            o.addProperty("noVisual", t.noVisual);
            o.addProperty("suspect", t.suspect);
            if (!t.renderer.isEmpty()) {
                o.addProperty("renderer", t.renderer);
            }
        } else if (t.kind == Target.Kind.FLUID) {
            o.addProperty("color", t.fluidColor);
            o.addProperty("bucket", t.bucket == null || t.bucket.getItem() == null ? "" : bucketId(t));
            o.addProperty("stillTexture", t.stillTexture == null ? "" : t.stillTexture.toString());
            o.addProperty("flowingTexture", t.flowingTexture == null ? "" : t.flowingTexture.toString());
            o.addProperty("Icon", folded(t, 128));
            o.addProperty("IconSmall", foldedStillIcon(t, 32));
            o.addProperty("iconSource", t.icons.isEmpty() ? "" : t.fluidIconSource);
            o.addProperty("iconMode", "nearest");
            o.addProperty("IconStill", foldedStill(t, 128));
            o.addProperty("IconStillSmall", foldedStillIcon(t, 32));
            o.addProperty("stillIconSource", t.stillIcons.isEmpty() ? "" : t.fluidStillIconSource);
        } else {
            String category;
            if ("BENEFICIAL".equals(t.effectCategory)) {
                category = "BUFF";
            } else if ("HARMFUL".equals(t.effectCategory)) {
                category = "DEBUFF";
            } else {
                category = "BUFF";
            }
            o.addProperty("category", category);
            o.addProperty("effectCategory", t.effectCategory);
            o.addProperty("color", t.color);
            o.addProperty("instant", t.instant);
            o.addProperty("Icon", folded(t, 128));
            o.addProperty("IconSmall", folded(t, 32));
            o.addProperty("iconSource", "sprite");
            o.addProperty("iconMode", "nearest");
        }
        o.addProperty("kind", kind);
        return PRETTY.toJson(o);
    }

    private static String folded(Target t, int size) {
        java.awt.image.BufferedImage image = t.icons.get(size);
        if (image == null) {
            return "";
        }
        return "<base64 " + ImageUtil.base64(image).length() + " chars>";
    }

    /** 物品图标字段：有动图时标注实际格式与长度，否则沿用 PNG 折叠说明。 */
    private static String foldedItemIcon(Target t, int size) {
        byte[] animated = t.animatedGifs.get(size);
        if (animated != null) {
            return "<" + ImageUtil.animatedFormatName(animated)
                    + " " + (4 * ((animated.length + 2) / 3)) + " chars>";
        }
        return folded(t, size);
    }

    private static String foldedStill(Target t, int size) {
        java.awt.image.BufferedImage image = t.stillIcons.get(size);
        if (image == null) {
            return "";
        }
        return "<base64 " + ImageUtil.base64(image).length() + " chars>";
    }

    /** 流体单面静止图标：有动图时标注实际格式与长度，否则沿用 PNG 折叠说明。 */
    private static String foldedStillIcon(Target t, int size) {
        byte[] animated = t.stillAnimatedGifs.get(size);
        if (animated != null) {
            return "<" + ImageUtil.animatedFormatName(animated)
                    + " " + (4 * ((animated.length + 2) / 3)) + " chars>";
        }
        return foldedStill(t, size);
    }

    /** 去掉与默认物品等价的空标记（Damage:0、RepairCost:0），避免 give 里出现多余 NBT。 */
    private static net.minecraft.nbt.NBTTagCompound cleanTag(net.minecraft.nbt.NBTTagCompound tag) {
        if (tag == null) {
            return null;
        }
        net.minecraft.nbt.NBTTagCompound copy = (net.minecraft.nbt.NBTTagCompound) tag.copy();
        if (copy.hasKey("Damage", 3) && copy.getInteger("Damage") == 0) {
            copy.removeTag("Damage");
        }
        if (copy.hasKey("RepairCost", 3) && copy.getInteger("RepairCost") == 0) {
            copy.removeTag("RepairCost");
        }
        return copy.hasNoTags() ? null : copy;
    }

    /** /give 写法：注册名，元数据非 0 与有 NBT 时依次追加，与导出 JSON 的 registerName 一致。 */
    public static String giveName(net.minecraft.item.ItemStack stack) {
        if (stack == null || stack.getItem() == null) {
            return "";
        }
        net.minecraft.util.ResourceLocation id =
                net.minecraft.item.Item.itemRegistry.getNameForObject(stack.getItem());
        StringBuilder sb = new StringBuilder(id == null ? "" : id.toString());
        // 1.12.2 及更早的 /give 是 <玩家> <物品> [数量] [损伤值] [NBT]，数量和损伤值不能跳过
        sb.append(" 1");
        int damage = stack.getItemDamage();
        net.minecraft.nbt.NBTTagCompound tag = cleanTag(stack.getTagCompound());
        if (damage != 0 || tag != null) {
            sb.append(' ').append(damage);
        }
        if (tag != null) {
            sb.append(' ').append(tag.toString());
        }
        return sb.toString();
    }

    private static String displayName(Target t) {
        if (!t.nameZh.isEmpty()) {
            return t.nameZh;
        }
        return t.nameEn.isEmpty() ? t.registerName() : t.nameEn;
    }

    /** 图标：动图优先（128 → 32），否则回退 PNG。 */
    private static Icon icon(Target t) {
        byte[] animated = t.animatedGifs.get(128);
        if (animated == null) {
            animated = t.animatedGifs.get(32);
        }
        if (animated != null) {
            return new Icon(ImageUtil.animatedFormatName(animated), ImageUtil.base64Animated(animated));
        }
        java.awt.image.BufferedImage image = t.icons.get(128);
        if (image == null) {
            image = t.icons.get(32);
        }
        return image == null ? null : new Icon("png", ImageUtil.base64(image));
    }

    /** 动图 / PNG 内嵌信息（Java 8 无 record，用普通静态类）。 */
    /** 小图标：流体用单面静止动图（退回平面 PNG / 主图标），其余用 32px 主图标。 */
    private static Icon smallIcon(Target t) {
        if (t.kind == Target.Kind.FLUID) {
            byte[] animated = t.stillAnimatedGifs.get(32);
            if (animated != null) {
                return new Icon(ImageUtil.animatedFormatName(animated), ImageUtil.base64Animated(animated));
            }
            java.awt.image.BufferedImage image = t.stillIcons.get(32);
            if (image != null) {
                return new Icon("png", ImageUtil.base64(image));
            }
        }
        byte[] animated = t.animatedGifs.get(32);
        if (animated != null) {
            return new Icon(ImageUtil.animatedFormatName(animated), ImageUtil.base64Animated(animated));
        }
        java.awt.image.BufferedImage image = t.icons.get(32);
        return image == null ? null : new Icon("png", ImageUtil.base64(image));
    }
    private static final class Icon {
        private final String mime;
        private final String base64;

        Icon(String mime, String base64) {
            this.mime = mime;
            this.base64 = base64;
        }

        String mime() {
            return mime;
        }

        String base64() {
            return base64;
        }
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    private static String template() {
        if (template != null) {
            return template;
        }
        InputStream in = PreviewWriter.class.getResourceAsStream("/assets/meowarchive/preview-template.html");
        if (in == null) {
            ExporterLog.LOG.warn("缺少预览模板资源，使用空页面");
            template = "<!doctype html><html><body>__NS__ __CARDS__</body></html>";
            return template;
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            template = new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            ExporterLog.LOG.warn("读取预览模板失败: {}", e.toString());
            template = "<!doctype html><html><body>__NS__ __CARDS__</body></html>";
        } finally {
            try {
                in.close();
            } catch (IOException ignored) {
            }
        }
        return template;
    }
}
