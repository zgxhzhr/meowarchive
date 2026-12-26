package io.github.zgxhzhr.meowarchive.exporter.recipe;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 生成自包含的配方预览页。
 *
 * <p>卡片是"干净背景 + 独立物品图层"：底图里没有物品（重放时抑制过 renderItem），
 * 物品是从资产表里取出来的图标，按槽位坐标绝对定位叠加。这样悬停时可以让物品
 * 自己晃一下，明确表示它是浮在上面的，而不是烤在底图里的。
 */
public final class RecipePreviewWriter {
    private static final Gson PRETTY =
            new GsonBuilder().disableHtmlEscaping().setPrettyPrinting().create();

    private RecipePreviewWriter() {
    }

    public static Path write(Path root, String namespace, List<RecipeRecord> records,
                             AssetTable assets, Layout layout) throws IOException {
        List<RecipeRecord> sorted = new ArrayList<>(records);
        sorted.sort(new Comparator<RecipeRecord>() {
            @Override
            public int compare(RecipeRecord a, RecipeRecord b) {
                return a.recipeId.compareTo(b.recipeId);
            }
        });

        StringBuilder html = new StringBuilder(1 << 17);
        html.append("<!doctype html><html lang=\"zh\"><head><meta charset=\"utf-8\">");
        html.append("<title>配方预览 - ").append(escape(namespace)).append("</title>");
        html.append("<style>");
        html.append("body{background:#1b1f23;color:#d8dee4;font:13px/1.5 system-ui,sans-serif;margin:24px}");
        html.append("h1{font-size:20px;margin:0 0 4px}.meta{color:#8b949e;margin-bottom:20px}");
        html.append(".grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(340px,1fr));gap:16px}");
        html.append(".card{background:#22272e;border:1px solid #30363d;border-radius:8px;padding:10px}");
        html.append(".stage{position:relative;display:block;margin-top:8px}");
        // 底图不接收指针事件，避免整块 stage 被判定为 hover；只有物品图层响应
        html.append(".stage{container-type:inline-size}");
        // 文字按容器宽度等比缩放，与底图一起缩放，避免错位
        html.append(".layer-text{position:absolute;white-space:pre;cursor:help;"
                + "color:#fff;font-family:\"Minecraft\",monospace;line-height:1;"
                + "text-shadow:1px 1px 0 rgba(0,0,0,.85)}");
        html.append(".layer-text{pointer-events:auto;transition:transform .12s ease-out;"
                + "transform-origin:50% 50%}");
        html.append(".layer-text:hover{transform:rotate(-1.5deg) scale(1.02);"
                + "filter:drop-shadow(0 0 6px #f0b429)}");
        html.append(".stage img{image-rendering:pixelated;pointer-events:none;display:block;"
                + "width:100%;height:auto}");
        html.append(".layer-item{position:absolute;cursor:help;pointer-events:auto;"
                + "transition:transform .12s ease-out;transform-origin:50% 50%}");
        html.append(".layer-item:hover{transform:rotate(-8deg) scale(1.25);z-index:2;"
                + "filter:drop-shadow(0 0 6px #f0b429) brightness(1.15)}");
        html.append(".layer-item img{width:100%;height:100%;display:block;pointer-events:none}");
        // 数量数字原本由 renderItemDecorations 画在底图上，抑制后要在这里补回来
        html.append(".count{position:absolute;right:1px;bottom:-1px;"
                + "font:bold 13px/1 ui-monospace,monospace;"
                + "color:#fff;text-shadow:1px 1px 0 #000,-1px -1px 0 #000,1px -1px 0 #000,"
                + "-1px 1px 0 #000}");
        html.append(".name{font-weight:600}.reg{color:#8b949e;"
                + "font-family:ui-monospace,Consolas,monospace;font-size:12px}");
        html.append("ul{margin:4px 0 0 18px;padding:0}li{margin:1px 0}");
        html.append("pre{white-space:pre-wrap;word-break:break-all;font-size:11px;color:#9fb0c0;"
                + "background:#1b1f23;border-radius:6px;padding:8px;max-height:320px;overflow:auto}");
        html.append("</style></head><body>");
        html.append("<h1>配方预览 · ").append(escape(namespace)).append("</h1>");
        html.append("<div class=\"meta\">").append(sorted.size())
                .append(" 条配方。底图已去掉物品，物品是独立图层；"
                        + "把鼠标移到物品上会晃动并显示注册名。</div>");
        html.append("<input id=\"q\" placeholder=\"搜索产物名称 / 注册名 / 配方 id…\" ")
                .append("style=\"width:100%;max-width:420px;margin:8px 0;padding:6px 8px;")
                .append("border-radius:6px;border:1px solid #30363d;background:#1b1f23;")
                .append("color:#c9d1d9\">");
        html.append("<div class=\"grid\">");

        for (RecipeRecord record : sorted) {
            // data-search 里放产物名称、注册名与配方 id，供顶部搜索框筛选
            StringBuilder haystack = new StringBuilder();
            haystack.append(outputTitle(record)).append(' ').append(record.recipeId);
            for (RecipeOutput output : record.outputs) {
                haystack.append(' ').append(output.name).append(' ').append(output.registerName);
            }
            html.append("<div class=\"card\" data-search=\"")
                    .append(escape(haystack.toString().toLowerCase(java.util.Locale.ROOT)))
                    .append("\">");
            html.append("<div class=\"name\">").append(escape(outputTitle(record))).append("</div>");
            String machineName = record.machine == null ? "未知" : record.machine.name;
            html.append("<div class=\"reg\">").append(escape(machineName)).append(" · ")
                    .append(escape(record.recipeId)).append("</div>");

            // 优先用"抑制物品后抓到的干净底板"，物品以独立图层叠上（可交互）；
            // 没有底板时才退回完整图（那图里已经有物品，不能再叠层）。
            RecipeAsset background = record.background == null ? null
                    : assets.get(record.background);
            boolean overlay = background != null;
            if (background == null && record.preview != null) {
                background = assets.get(record.preview);
            }
            if (background != null) {
                html.append("<div class=\"stage\" style=\"width:").append(background.width())
                        .append("px;max-width:100%;height:auto\">");
                // 有动图就用动图：预览页因此会真正动起来
                RecipeAsset animAsset = record.backgroundAnim == null ? null
                        : assets.get(record.backgroundAnim);
                RecipeAsset stageAsset = animAsset != null ? animAsset : background;
                String stageMime = animAsset != null ? "image/gif" : "image/png";
                html.append("<img src=\"data:").append(stageMime).append(";base64,")
                        .append(b64(stageAsset))
                        .append("\" style=\"width:100%;height:auto;display:block\" alt=\"\">");
                if (overlay) {
                    // 文字层在下、物品热点在上：否则全尺寸透明文字图会挡住物品悬停
                    appendTextImage(html, record, assets);
                    appendItemLayers(html, record, background, assets);
                }
                html.append("</div>");
            } else {
                html.append("<div class=\"reg\">（无画面）</div>");
            }

            html.append("<div><span class=\"reg\">输入</span><ul>");
            for (RecipeInput input : record.inputs) {
                html.append("<li>").append(escape(inputLabel(input))).append("</li>");
            }
            html.append("</ul></div>");

            // 产出：名称 + 注册名 + 数量，和图上的产出格对得上
            if (!record.outputs.isEmpty()) {
                html.append("<div><span class=\"reg\">产出</span><ul>");
                for (RecipeOutput output : record.outputs) {
                    html.append("<li>").append(escape(output.name));
                    if (output.count > 1) {
                        html.append(" ×").append(output.count);
                    }
                    html.append(" <span class=\"reg\">").append(escape(output.registerName))
                            .append("</span></li>");
                }
                html.append("</ul></div>");
            }

            if (!record.texts.isEmpty()) {
                html.append("<div><span class=\"reg\">界面文字</span><ul>");
                for (RecipeText text : record.texts) {
                    html.append("<li>").append(escape(text.text())).append("</li>");
                }
                html.append("</ul></div>");
            }

            html.append("<details style=\"margin-top:6px\">"
                    + "<summary class=\"reg\">原始背景图（1:1，已去掉物品）</summary>");
            if (background != null) {
                html.append("<div><img src=\"data:image/png;base64,").append(b64(background))
                        .append("\" width=\"").append(background.width()).append("\" height=\"")
                        .append(background.height())
                        .append("\" style=\"image-rendering:pixelated\" alt=\"\"></div>");
            } else {
                html.append("<div class=\"reg\">（未生成）</div>");
            }
            html.append("</details>");
            html.append("<details style=\"margin-top:6px\"><summary class=\"reg\">原始 JSON</summary><pre>")
                    .append(escape(stripBase64(pretty(record, layout, assets))))
                    .append("</pre></details>");
            html.append("</div>");
        }

        // 搜索：按产物名称 / 注册名 / 配方 id 过滤卡片，纯前端，不需要服务器
        html.append("<script>(function(){")
                .append("var q=document.getElementById('q');")
                .append("var cards=[].slice.call(document.querySelectorAll('.card'));")
                .append("q.addEventListener('input',function(){")
                .append("var v=q.value.trim().toLowerCase();")
                .append("cards.forEach(function(c){")
                .append("c.style.display=(!v||(c.getAttribute('data-search')||'').indexOf(v)>=0)?'':'none';")
                .append("});});")
                .append("})();</script>");
        html.append("</div></body></html>");
        Path dir = root.resolve(namespace);
        Files.createDirectories(dir);
        Path file = dir.resolve(namespace + "_recipes_preview.html");
        io.github.zgxhzhr.meowarchive.exporter.core.ExportFiles.writeBytes(file, html.toString().getBytes(StandardCharsets.UTF_8));
        return file;
    }

    /**
     * 物品图层：每个有注册名的槽位贴一张独立图标，悬停时晃动。
     * 图标来自资产表（内容哈希键），没有对应资产时退化成只带 tooltip 的热区。
     */
    private static void appendItemLayers(StringBuilder html, RecipeRecord record,
                                         RecipeAsset background, AssetTable assets) {
        Map<Integer, String> names = new HashMap<>();
        Map<Integer, String> icons = new HashMap<>();
        Map<Integer, Integer> counts = new HashMap<>();
        for (RecipeInput input : record.inputs) {
            if (input.slot >= 0) {
                names.put(input.slot, inputLabel(input));
                icons.put(input.slot, input.icon32);
                counts.put(input.slot, input.count);
            }
        }
        // 产出名：registerName → name → fluid 依次回退（流体产出没有 registerName）
        String firstOutputName = null;
        if (!record.outputs.isEmpty()) {
            RecipeOutput first = record.outputs.get(0);
            firstOutputName = first.registerName;
            if (blank(firstOutputName)) {
                firstOutputName = first.name;
            }
            if (blank(firstOutputName)) {
                firstOutputName = first.fluid;
            }
        }
        String firstOutputIcon = record.outputs.isEmpty() ? null : record.outputs.get(0).icon32;
        for (RecipeSlot slot : record.slots) {
            // 槽位是独立单元：名称优先用槽位自带，图标取自 inputs/outputs 的 icon32
            String name = !blank(slot.name()) ? slot.name() : names.get(slot.index());
            // 产出槽可能没有名字：先退回首个产出的名字，否则会整格跳过
            if (blank(name) && RecipeSlot.ROLE_OUTPUT.equals(slot.role())
                    && firstOutputName != null) {
                name = firstOutputName;
            }
            if (blank(name) || slot.x() < 0 || slot.y() < 0
                    || slot.x() >= background.width() || slot.y() >= background.height()) {
                continue;
            }
            String iconKey = icons.get(slot.index());
            Integer mapped = counts.get(slot.index());
            int count = slot.count() > 1 ? slot.count() : (mapped == null ? 1 : mapped.intValue());
            String countHtml = count > 1 ? "<span class=\"count\">" + count + "</span>" : "";
            RecipeAsset icon = assets.get(iconKey);
            // 产出槽没有 slot->icon 映射，回退到首个产出的 icon32
            if (icon == null && RecipeSlot.ROLE_OUTPUT.equals(slot.role())
                    && firstOutputIcon != null) {
                icon = assets.get(firstOutputIcon);
            }
            int bgW = Math.max(1, background.width());
            int bgH = Math.max(1, background.height());
            // 图标与槽位同尺寸 1:1 贴合，不做居中假设
            double lx = (double) slot.x() / bgW * 100.0;
            double ly = (double) slot.y() / bgH * 100.0;
            double iw = (double) slot.width() / bgW * 100.0;
            String pos = String.format(java.util.Locale.ROOT,
                    "left:%.3f%%;top:%.3f%%;width:%.3f%%;aspect-ratio:1/1", lx, ly, iw);
            if (icon == null) {
                html.append("<div class=\"layer-item\" title=\"").append(escape(name))
                        .append("\" style=\"").append(pos).append("\">")
                        .append(countHtml).append("</div>");
                continue;
            }
            html.append("<div class=\"layer-item\" title=\"").append(escape(name))
                    .append("\" style=\"").append(pos).append("\"><img src=\"data:image/png;base64,")
                    .append(b64(icon)).append("\" alt=\"\">").append(countHtml).append("</div>");
        }
    }

    /** 文字层的 title：把所有文字拼起来，悬停时能看到内容。 */
    private static String textTitle(RecipeRecord record) {
        StringBuilder sb = new StringBuilder();
        for (RecipeText t : record.texts) {
            if (sb.length() > 0) {
                sb.append("  ");
            }
            sb.append(t.text());
        }
        return sb.toString();
    }

    private static String pretty(RecipeRecord record, Layout layout, AssetTable assets) {
        JsonObject json = RecipeJson.recipe(record, layout, assets);
        return PRETTY.toJson(json);
    }

    private static String outputTitle(RecipeRecord record) {
        if (record.outputs.isEmpty()) {
            return record.recipeId;
        }
        RecipeOutput output = record.outputs.get(0);
        String name = blank(output.name) ? output.registerName : output.name;
        return output.count > 1 ? name + " ×" + output.count : name;
    }

    private static String inputLabel(RecipeInput input) {
        String kind = input.kind == null ? RecipeInput.KIND_ITEM : input.kind;
        if (RecipeInput.KIND_TAG.equals(kind)) {
            return input.tag + "（" + input.candidates.size() + " 种）";
        }
        if (RecipeInput.KIND_ANY.equals(kind)) {
            return String.join(" / ", input.candidates);
        }
        if (RecipeInput.KIND_FLUID.equals(kind)) {
            return input.fluid + " ×" + input.amount;
        }
        if (RecipeInput.KIND_ENERGY.equals(kind)) {
            return input.amount + (input.unit == null ? "" : input.unit);
        }
        String name = blank(input.name) ? input.registerName : input.name;
        return input.count > 1 ? name + " ×" + input.count : name;
    }

    /** 原始 JSON 里的 base64 太长，展示时替换成占位符。 */
    private static String stripBase64(String json) {
        // 只替换 base64 值，保留键名与冒号——否则内嵌 JSON 会变成非法 JSON
        return json.replaceAll("(\"[A-Za-z0-9_]+\"\\s*:\\s*)\"[A-Za-z0-9+/=]{40,}\"",
                "$1\"<base64 omitted>\"");
    }

    private static String escape(String value) {
        if (value == null) {
            return "";
        }
        return value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    /** 文字层：直接用导出时渲染的文字图叠加，保证与游戏内字体/颜色一致。 */
    private static void appendTextImage(StringBuilder html, RecipeRecord record,
                                       AssetTable assets) {
        if (blank(record.textsLayer)) {
            return;
        }
        RecipeAsset layer = assets.get(record.textsLayer);
        if (layer == null) {
            return;
        }
        html.append("<img class=\"layer-text\" style=\"position:absolute;left:0;top:0;")
                .append("width:100%;height:100%;image-rendering:pixelated\" title=\"")
                .append(escape(textTitle(record))).append("\" src=\"")
                .append("data:image/png;base64,").append(b64(layer)).append("\" alt=\"\">");
    }

    /** 资产转 base64：落盘资产需要从文件读，内存资产直接用。 */
    private static String b64(RecipeAsset asset) {
        byte[] bytes = RecipeArchiveWriter.bytesOf(asset);
        return bytes == null ? "" : java.util.Base64.getEncoder().encodeToString(bytes);
    }

    private static boolean blank(String value) {
        return value == null || value.trim().isEmpty();
    }
}
