package io.github.zgxhzhr.meowarchive.exporter.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.render.ImageUtil;
import net.minecraft.world.item.BlockItem;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Writer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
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

    private PreviewWriter() {
    }

    public static void write(Path root, List<Target> targets) throws IOException {
        Map<String, List<Target>> byNamespace = new TreeMap<>();
        for (Target target : targets) {
            byNamespace.computeIfAbsent(target.namespace(), k -> new ArrayList<>()).add(target);
        }
        for (Map.Entry<String, List<Target>> entry : byNamespace.entrySet()) {
            String ns = entry.getKey();
            List<Target> list = entry.getValue();
            list.sort(Comparator.comparing((Target t) -> t.kind).thenComparing(t -> t.id.toString()));
            Path dir = root.resolve(ns);
            ExportFiles.writeText(dir.resolve("preview.html"), writer -> {
                String page = html(ns, list);
                int split = page.indexOf("__CARDS__");
                if (split < 0) throw new IOException("预览模板缺少 __CARDS__ 占位符");
                writer.write(page, 0, split);
                for (Target target : list) writeCard(writer, target);
                writer.write(page.substring(split + "__CARDS__".length()));
            });
        }
    }

    /** 模板放在资源包里：老版本（Java 8）不支持文本块，也便于统一维护。 */
    private static String template() {
        if (template == null) {
            try (InputStream in = PreviewWriter.class.getResourceAsStream("/assets/meowarchive/preview-template.html")) {
                if (in == null) {
                    throw new IOException("缺少 preview-template.html");
                }
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                }
                template = new String(out.toByteArray(), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
        }
        return template;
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
        for (Target t : targets) {
            switch (t.kind) {
                case ITEM:
                    items++;
                    if (t.stack.getItem() instanceof BlockItem) {
                        blocks++;
                    }
                    break;
                case ENTITY:
                    entities++;
                    if (t.noVisual) {
                        noVisual.add(t.id.toString());
                    }
                    break;
                case FLUID:
                    fluids++;
                    if (t.noVisual) {
                        noVisual.add(t.id.toString());
                    }
                    break;
                default:
                    effects++;
                    break;
            }
            if (t.hasIcon()) {
                withIcon++;
            }
            if (t.suspect) {
                suspects++;
            }
        }
        String fields = "<table><tbody>"
                + "<tr><th>物品/方块</th><td>name、englishName、registerName、type、maxStacksSize、maxDurability、"
                + "CreativeTabName、OredictList、smallIcon、largeIcon、kind</td></tr>"
                + "<tr><th>实体</th><td>name、Englishname、mod、registerName、Icon、IconSmall、iconSource、"
                + "noVisual、suspect、renderer、kind</td></tr>"
                + "<tr><th>效果</th><td>name、Englishname、mod、registerName、category、effectCategory、color、"
                + "instant、Icon、IconSmall、iconSource、iconMode、kind</td></tr>"
                + "<tr><th>流体</th><td>name、Englishname、mod、registerName、color、bucket、stillTexture、"
                + "flowingTexture、Icon、IconSmall、iconSource、iconMode、"
                + "kind</td></tr>"
                + "</tbody></table>";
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
                .replace("__FIELDS__", fields);
    }

    private static void writeCard(Writer writer, Target t) throws IOException {
        String kind = t.kind.name().toLowerCase(Locale.ROOT);
        Icon large = iconAt(t, 128);
        Icon small = smallIcon(t);
        Icon img = large == null ? small : large;
        StringBuilder badges = new StringBuilder();
        if (t.kind == Target.Kind.ENTITY && t.noVisual) {
            badges.append("<span class=\"badge warn\">无可见模型</span>");
        }
        if (t.suspect) {
            badges.append("<span class=\"badge warn\">可疑</span>");
        }
        String meta = meta(t);
        // 物品的注册名写成 /give 写法（含 NBT），可直接粘到 /give @s 后面
        String regName = t.kind == Target.Kind.ITEM && t.stack != null
                ? DatapackItemExport.giveName(t.stack) : t.id.toString();
        String reg = "<div class=\"reg\">注册名：<code>" + esc(regName) + "</code></div>";
        String search = (t.nameZh + " " + t.nameEn + " " + t.id).toLowerCase(Locale.ROOT);
        writer.write("<article class=\"card\" data-k=\"" + kind + "\" data-s=\"" + esc(search)
                + "\">\n<div class=\"top\"><div class=\"thumbs\">");
        if (img == null) writer.write("<div class=\"noicon\">无图标</div>");
        else writeImage(writer, img, false);
        if (small != null) writeImage(writer, small, true);
        writer.write("</div><div>\n"
                + "<div class=\"name\">" + esc(displayName(t)) + "</div>\n"
                + "<div class=\"sub\">" + esc(t.nameEn) + "</div>\n"
                + badges + "\n"
                + "<div class=\"meta\">" + esc(meta) + "</div>\n"
                + reg + "\n"
                + "</div></div>\n"
                + "<details><summary>原始 JSON</summary><pre class=\"raw\">" + esc(rawJson(t, kind))
                + "</pre></details>\n"
                + "</article>");
    }

    private static String meta(Target t) {
        switch (t.kind) {
            case ITEM:
                return String.format("%s · %s · 堆叠 %d · 耐久 %d · 创造栏 %s",
                        t.stack.getItem() instanceof BlockItem ? "Block" : "Item",
                        t.id, t.stack.getMaxStackSize(), t.stack.getMaxDamage(),
                        t.creativeTab.isEmpty() ? "未知" : t.creativeTab);
            case ENTITY:
                return String.format("Entity · %s%s", t.id,
                        t.renderer.isEmpty() ? "" : " · 渲染器 " + t.renderer);
            case FLUID:
                return String.format("Fluid · %s · %s%s", t.id,
                        t.fluidColor < 0 ? "颜色未知" : String.format("颜色 #%06X", t.fluidColor & 0xFFFFFF),
                        t.bucket.isEmpty() ? "" : " · 容器 "
                                + net.minecraft.core.Registry.ITEM.getKey(t.bucket.getItem()));
            default:
                return String.format("MobEffect · %s · %s%s", t.id,
                        t.effectCategory, t.instant ? " · 瞬间" : "");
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
        // 物品的注册名要用 /give 写法（含 NBT），内部 id 只用于文件名
        o.addProperty("registerName", t.kind == Target.Kind.ITEM && t.stack != null
                ? DatapackItemExport.giveName(t.stack) : t.id.toString());
        switch (t.kind) {
            case ITEM:
                o.addProperty("type", t.stack.getItem() instanceof BlockItem ? "Block" : "Item");
                o.addProperty("maxStacksSize", t.stack.getMaxStackSize());
                o.addProperty("maxDurability", t.stack.getMaxDamage());
                o.addProperty("CreativeTabName", t.creativeTab);
                o.addProperty("OredictList", t.tags);
                o.addProperty("smallIcon", folded(iconAt(t, 32)));
                o.addProperty("largeIcon", folded(iconAt(t, 128)));
                break;
            case ENTITY:
                o.addProperty("Icon", folded(iconAt(t, 128)));
                o.addProperty("IconSmall", folded(iconAt(t, 32)));
                o.addProperty("iconSource", !t.hasIcon() ? "" : "render");
                o.addProperty("noVisual", t.noVisual);
                o.addProperty("suspect", t.suspect);
                if (!t.renderer.isEmpty()) {
                    o.addProperty("renderer", t.renderer);
                }
                break;
            case FLUID:
                o.addProperty("color", t.fluidColor);
                o.addProperty("bucket", t.bucket.isEmpty() ? ""
                        : net.minecraft.core.Registry.ITEM.getKey(t.bucket.getItem()).toString());
                o.addProperty("stillTexture", t.stillTexture == null ? "" : t.stillTexture.toString());
                o.addProperty("flowingTexture", t.flowingTexture == null ? "" : t.flowingTexture.toString());
                o.addProperty("Icon", folded(iconAt(t, 128)));
                o.addProperty("IconSmall", folded(iconAt(t, 32)));
                o.addProperty("iconSource", !t.hasIcon() ? "" : t.fluidIconSource);
                o.addProperty("iconMode", "nearest");
                break;
            default:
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
                o.addProperty("Icon", folded(iconAt(t, 128)));
                o.addProperty("IconSmall", folded(iconAt(t, 32)));
                o.addProperty("iconSource", "sprite");
                o.addProperty("iconMode", "nearest");
                break;
        }
        o.addProperty("kind", kind);
        return PRETTY.toJson(o);
    }

    private static String folded(Icon icon) {
        if (icon == null) {
            return "";
        }
        String type = "png".equals(icon.mime()) ? "base64" : icon.mime();
        return "<" + type + " " + (4L * ((icon.bytes().length + 2L) / 3)) + " chars>";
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
        byte[] gif = t.stillAnimatedGifs.get(size);
        if (gif != null) {
            return "<" + ImageUtil.animatedFormatName(gif) + " " + (4 * ((gif.length + 2) / 3)) + " chars>";
        }
        return foldedStill(t, size);
    }

    private static String displayName(Target t) {
        if (!t.nameZh.isEmpty()) {
            return t.nameZh;
        }
        return t.nameEn.isEmpty() ? t.id.toString() : t.nameEn;
    }

    private static Icon iconAt(Target t, int size) {
        byte[] bytes = t.iconBytes(size);
        if (bytes == null) {
            return null;
        }
        String mime = t.hasAnimation(size) ? ImageUtil.animatedFormatName(bytes) : "png";
        return new Icon(mime, bytes);
    }

    /** 小图标：流体用单面静止 GIF（退回平面 PNG / 主图标），其余用 32px 主图标。 */
    private static Icon smallIcon(Target t) {
        if (t.kind == Target.Kind.FLUID) {
            byte[] gif = t.stillAnimatedGifs.get(32);
            if (gif != null) {
                return new Icon(ImageUtil.animatedFormatName(gif), gif);
            }
            java.awt.image.BufferedImage image = t.stillIcons.get(32);
            if (image != null) {
                return new Icon("png", ImageUtil.png(image));
            }
        }
        return iconAt(t, 32);
    }

    private static void writeImage(Writer writer, Icon icon, boolean small) throws IOException {
        writer.write(small ? "<img class=\"sm\" src=\"data:image/" : "<img src=\"data:image/");
        writer.write(icon.mime() + ";base64,");
        byte[] bytes = icon.bytes();
        // 每块按 3 字节对齐，只有最后一块可能带 Base64 填充。
        int chunk = 3 * 8192;
        Base64.Encoder encoder = Base64.getEncoder();
        if (bytes.length <= chunk) {
            writer.write(encoder.encodeToString(bytes));
        } else {
            for (int start = 0; start < bytes.length; ) {
                int end = start + Math.min(chunk, bytes.length - start);
                writer.write(encoder.encodeToString(java.util.Arrays.copyOfRange(bytes, start, end)));
                start = end;
            }
        }
        writer.write("\" alt=\"\">");
    }

    /** Java 8 没有 record，用普通静态类承载 mime 与字节。 */
    private static final class Icon {
        private final String mime;
        private final byte[] bytes;

        Icon(String mime, byte[] bytes) {
            this.mime = mime;
            this.bytes = bytes;
        }

        String mime() {
            return mime;
        }

        byte[] bytes() {
            return bytes;
        }
    }

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }
}
