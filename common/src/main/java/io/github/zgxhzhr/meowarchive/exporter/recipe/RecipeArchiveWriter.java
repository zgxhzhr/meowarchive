package io.github.zgxhzhr.meowarchive.exporter.recipe;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 写 {@code <ns>/<ns>_recipes.json}（以及可选的资产侧车文件）。
 *
 * <p>三条确定性规则，见 docs/recipe-export.md §4.7：
 * <ol>
 *   <li>同一 {@code recipeId} 只出一行；</li>
 *   <li>被多个类别收录时，主类别取 {@code categoryId} 字典序最小者，其余进
 *       {@code alsoDisplayedBy}——不能取"先遍历到的那个"；</li>
 *   <li>输出按 {@code recipeId} 字典序排列，资产行按 key 字典序排列。</li>
 * </ol>
 *
 * <p>本类刻意不依赖任何 Minecraft 类型，便于纯 JVM 单测。
 */
public final class RecipeArchiveWriter {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private RecipeArchiveWriter() {
    }

    public record Result(
            Path recipesFile,
            Path assetsFile,
            int recipeCount,
            int assetCount,
            int mergedDuplicates,
            long recipeBytes,
            long assetBytes,
            List<String> errors,
            List<String> warnings,
            /** 归一化后的记录（已合并重复、已给冲突 id 加后缀），预览页必须用它。 */
            List<RecipeRecord> records) {

        public boolean ok() {
            return errors.isEmpty();
        }

        public long totalBytes() {
            return recipeBytes + assetBytes;
        }
    }

    public static Result write(Path root, String namespace, List<RecipeRecord> records,
                               AssetTable assets, Layout layout) throws IOException {
        if (root == null) {
            throw new IllegalArgumentException("root must not be null");
        }
        if (namespace == null || namespace.isBlank()) {
            throw new IllegalArgumentException("namespace must not be blank");
        }
        if (assets == null) {
            throw new IllegalArgumentException("assets must not be null");
        }

        List<String> errors = new ArrayList<>();
        List<String> warnings = new ArrayList<>(assets.warnings());

        Normalized prepared = normalize(records, errors, warnings);
        List<RecipeRecord> normalized = prepared.records();
        errors.addAll(danglingRefs(normalized, assets));

        boolean wantGuis = io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi
                .exportGuis();
        boolean guisOnly = io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi
                .guisOnly();
        List<String> recipeLines = new ArrayList<>(normalized.size());
        if (!guisOnly) {
            for (RecipeRecord record : normalized) {
                recipeLines.add(RecipeJson.line(RecipeJson.recipe(record, layout, assets)));
            }
        }

        int animCount = 0;
        for (RecipeRecord r : normalized) {
            if (r.backgroundAnim != null && !r.backgroundAnim.isBlank()) {
                animCount++;
            }
        }
        io.github.zgxhzhr.meowarchive.exporter.ExporterLog.LOG.info(
                "写入前：{} 条记录，其中 {} 条带动图", normalized.size(), animCount);

        // GUI 导出：同一条底图按 id 去重，单独落成 <ns>_guis.json
        java.util.List<String> guiLines = new ArrayList<>();        java.util.Set<String> seenGuis = new java.util.LinkedHashSet<>();
        for (RecipeRecord record : normalized) {
            if (!wantGuis) {
                break;
            }
            if (record.background == null || record.background.isBlank()
                    || !seenGuis.add(record.background)) {
                continue;
            }
            RecipeAsset asset = assets.get(record.background);
            if (asset == null) {
                continue;
            }
            com.google.gson.JsonObject gui = new com.google.gson.JsonObject();
            gui.addProperty("kind", "gui");
            gui.addProperty("id", record.background);
            gui.addProperty("type", record.type == null || record.type.isBlank() ? "" : record.type);
            gui.addProperty("width", asset.width());
            gui.addProperty("height", asset.height());
            // 出图：每张底图写成独立 PNG，JSON 只留相对路径
            try {
                java.nio.file.Path guiDir = root.resolve(namespace).resolve("guis");
                java.nio.file.Files.createDirectories(guiDir);
                String fileName = record.background.replaceAll("[^A-Za-z0-9_-]", "_") + ".png";
                if (asset.base64() != null && !asset.base64().isBlank()) {
                    java.nio.file.Files.write(guiDir.resolve(fileName),
                            java.util.Base64.getDecoder().decode(asset.base64()));
                    gui.addProperty("file", "guis/" + fileName);
                    // 同时内嵌 base64：既能当文件用，也能像图标一样单独取用
                    gui.addProperty("data", asset.base64());
                }
            } catch (Throwable ignored) {
                // 写文件失败时退回内嵌 base64，保证数据不丢
                gui.addProperty("data", asset.base64() == null ? "" : asset.base64());
            }
            // 动图：类别有动画时另存 GIF，并标注帧数
            if (record.backgroundAnim != null && !record.backgroundAnim.isBlank()) {
                io.github.zgxhzhr.meowarchive.exporter.ExporterLog.LOG.info(
                        "动图检查: key={} 资产={}", record.backgroundAnim,
                        assets.get(record.backgroundAnim) == null ? "null" : "ok");
                RecipeAsset anim = assets.get(record.backgroundAnim);
                if (anim != null && anim.base64() != null && !anim.base64().isBlank()) {
                    try {
                        java.nio.file.Path guiDir = root.resolve(namespace).resolve("guis");
                        java.nio.file.Files.createDirectories(guiDir);
                        String gifName = record.background.replaceAll("[^A-Za-z0-9_-]", "_") + ".gif";
                        java.nio.file.Files.write(guiDir.resolve(gifName),
                                java.util.Base64.getDecoder().decode(anim.base64()));
                        gui.addProperty("anim", "guis/" + gifName);
                        gui.addProperty("frames", record.backgroundFrames);
                    } catch (Throwable ignored) {
                        gui.addProperty("animData", anim.base64());
                        gui.addProperty("frames", record.backgroundFrames);
                    }
                }
            }
            guiLines.add(gui.toString());
        }

        List<JsonObject> assetObjects = new ArrayList<>();
        if (layout != Layout.INLINE) {
            for (RecipeAsset asset : assets.sorted()) {
                assetObjects.add(asset.toJson());
            }
        }

        Path dir = root.resolve(namespace);
        Files.createDirectories(dir);
        Path recipesFile = dir.resolve(namespace + "_recipes.json");
        Path guisFile = dir.resolve(namespace + "_guis.json");
        Path assetsFile = null;

        long recipeBytes;
        long assetBytes = 0;
        switch (layout) {
            case DUAL -> {
                List<String> all = new ArrayList<>(recipeLines.size() + assetObjects.size());
                for (JsonObject o : assetObjects) {
                    all.add(GSON.toJson(o));
                }
                all.addAll(recipeLines);
                recipeBytes = writeAtomic(recipesFile, all);
            }
            case SIDECAR -> {
                assetsFile = dir.resolve(namespace + "_recipe_assets.json");
                List<String> assetLines = new ArrayList<>(assetObjects.size());
                for (JsonObject o : assetObjects) {
                    assetLines.add(GSON.toJson(o));
                }
                assetBytes = writeAtomic(assetsFile, assetLines);
                recipeBytes = writeAtomic(recipesFile, recipeLines);
            }
            default -> recipeBytes = writeAtomic(recipesFile, recipeLines);
        }

        if (!guiLines.isEmpty()) {
            writeAtomic(guisFile, guiLines);
        }

        return new Result(recipesFile, assetsFile, normalized.size(),
                layout == Layout.INLINE ? 0 : assetObjects.size(),
                prepared.merged(), recipeBytes, assetBytes, errors, warnings, prepared.records());
    }

    // ---------------------------------------------------------------- 归并

    private record Normalized(List<RecipeRecord> records, int merged) {
    }

    private static Normalized normalize(List<RecipeRecord> records,
                                        List<String> errors,
                                        List<String> warnings) {
        List<RecipeRecord> incoming = records == null ? List.of() : records;
        List<RecipeRecord> sorted = new ArrayList<>(incoming);
        sorted.sort(Comparator.comparing(r -> r.recipeId == null ? "" : r.recipeId));

        int merged = 0;
        Map<String, RecipeRecord> byId = new LinkedHashMap<>();
        for (RecipeRecord record : sorted) {
            if (record.recipeId == null || record.recipeId.isBlank()) {
                errors.add("recipe-blank-id");
                continue;
            }
            RecipeRecord existing = byId.get(record.recipeId);
            if (existing == null) {
                byId.put(record.recipeId, record);
                continue;
            }
            // 同 id 不代表同一条配方：JEI 自造类别的 id 信息量有限，会碰撞。
            // 只有内容签名一致才合并，否则加后缀另立一条，绝不静默丢数据。
            if (RecipeSignature.of(existing).equals(RecipeSignature.of(record))) {
                byId.put(record.recipeId, merge(existing, record));
                merged++;
            } else {
                String collided = record.recipeId + "#" + RecipeSignature.shortHash(RecipeSignature.of(record));
                warnings.add("recipe-id-collision:" + record.recipeId + "->" + collided);
                record.recipeId = collided;
                byId.put(collided, record);
            }
        }

        List<RecipeRecord> result = new ArrayList<>(byId.size());
        for (RecipeRecord record : byId.values()) {
            normalizeOne(record, errors, warnings);
            result.add(record);
        }
        result.sort(Comparator.comparing(r -> r.recipeId));
        return new Normalized(result, merged);
    }

    /** 同一配方被多个类别收录：留主类别那份内容，其余类别记进 alsoDisplayedBy。 */
    private static RecipeRecord merge(RecipeRecord a, RecipeRecord b) {
        RecipeRecord primary = pickPrimary(a, b);
        RecipeRecord other = primary == a ? b : a;

        Set<String> also = new TreeSet<>();
        also.addAll(primary.alsoDisplayedBy);
        also.addAll(other.alsoDisplayedBy);
        if (other.machine != null) {
            also.add(other.machine.categoryId);
        }
        if (primary.machine != null) {
            also.remove(primary.machine.categoryId);
        }
        primary.alsoDisplayedBy.clear();
        primary.alsoDisplayedBy.addAll(also);
        return primary;
    }

    /**
     * 主类别选的必须是 {@code categoryId} 字典序最小的那个，否则遍历顺序一变，
     * 两次导出结果就不同，diff 与验收全部失效。
     */
    private static RecipeRecord pickPrimary(RecipeRecord a, RecipeRecord b) {
        boolean aHas = a.machine != null;
        boolean bHas = b.machine != null;
        if (aHas && !bHas) {
            return a;
        }
        if (bHas && !aHas) {
            return b;
        }
        if (!aHas) {
            return a;
        }
        String aId = a.machine.categoryId == null ? "" : a.machine.categoryId;
        String bId = b.machine.categoryId == null ? "" : b.machine.categoryId;
        return aId.compareTo(bId) <= 0 ? a : b;
    }

    private static void normalizeOne(RecipeRecord record, List<String> errors, List<String> warnings) {
        if (record.targets.isEmpty()) {
            errors.add("recipe-no-target:" + record.recipeId);
        }
        if (record.outputs.isEmpty()) {
            errors.add("recipe-no-output:" + record.recipeId);
        }
        if (record.displayedBy == null || record.displayedBy.isBlank()) {
            record.displayedBy = "none";
        }
        if (record.machine == null && !"none".equals(record.displayedBy)) {
            // 没有类别却声称有画面，是上游填错了；不静默改，留痕。
            warnings.add("displayed-without-machine:" + record.recipeId);
        }

        Set<Integer> slotIndexes = new LinkedHashSet<>();
        for (RecipeSlot slot : record.slots) {
            if (!slotIndexes.add(slot.index())) {
                errors.add("slot-duplicate-index:" + record.recipeId + "#" + slot.index());
            }
        }
        for (RecipeInput input : record.inputs) {
            if (input.slot >= 0 && !slotIndexes.contains(input.slot)) {
                errors.add("slot-unresolved:" + record.recipeId + "#" + input.slot);
            }
        }
    }

    // ---------------------------------------------------------------- 校验

    /**
     * 悬空引用检查：任何被引用的资产/槽位都必须在表里存在，否则下游读不出来。
     * 单独公开，便于在不写盘的情况下先做一轮体检。
     */
    public static List<String> danglingRefs(List<RecipeRecord> records, AssetTable assets) {
        List<String> problems = new ArrayList<>();
        for (RecipeRecord record : records == null ? List.<RecipeRecord>of() : records) {
            if (record.machine != null && !blank(record.machine.icon) && !assets.contains(record.machine.icon)) {
                problems.add("machine.icon:" + record.machine.icon + "@" + record.recipeId);
            }
            if (!blank(record.background) && !assets.contains(record.background)) {
                problems.add("background:" + record.background + "@" + record.recipeId);
            }
            for (RecipeInput input : record.inputs) {
                if (!blank(input.icon32) && !assets.contains(input.icon32)) {
                    problems.add("input.icon32:" + input.icon32 + "@" + record.recipeId);
                }
            }
            for (RecipeOutput output : record.outputs) {
                if (!blank(output.icon32) && !assets.contains(output.icon32)) {
                    problems.add("output.icon32:" + output.icon32 + "@" + record.recipeId);
                }
            }
        }
        return problems;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    // ---------------------------------------------------------------- 落盘

    private static long writeAtomic(Path file, List<String> lines) throws IOException {
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        long bytes = 0;
        try (BufferedWriter writer = Files.newBufferedWriter(tmp, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING)) {
            for (String line : lines) {
                bytes += line.getBytes(StandardCharsets.UTF_8).length + 1;
                writer.write(line);
                writer.write('\n');
            }
            writer.flush();
        }
        try {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
        return bytes;
    }
}

