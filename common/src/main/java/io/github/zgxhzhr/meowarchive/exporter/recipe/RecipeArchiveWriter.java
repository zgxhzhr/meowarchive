package io.github.zgxhzhr.meowarchive.exporter.recipe;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 写 {@code <ns>/<ns>_recipes.json}（以及资产侧车与 {@code <ns>_guis.json}）。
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

    /** 写出结果。1.18.2 是 record，这里降级成普通类，访问器名字保持一致。 */
    public static final class Result {
        private final Path recipesFile;
        private final Path assetsFile;
        private final int recipeCount;
        private final int assetCount;
        private final int mergedDuplicates;
        private final long recipeBytes;
        private final long assetBytes;
        private final List<String> errors;
        private final List<String> warnings;
        private final List<RecipeRecord> records;

        Result(Path recipesFile, Path assetsFile, int recipeCount, int assetCount,
               int mergedDuplicates, long recipeBytes, long assetBytes, List<String> errors,
               List<String> warnings, List<RecipeRecord> records) {
            this.recipesFile = recipesFile;
            this.assetsFile = assetsFile;
            this.recipeCount = recipeCount;
            this.assetCount = assetCount;
            this.mergedDuplicates = mergedDuplicates;
            this.recipeBytes = recipeBytes;
            this.assetBytes = assetBytes;
            this.errors = errors;
            this.warnings = warnings;
            this.records = records;
        }

        public Path recipesFile() {
            return recipesFile;
        }

        public Path assetsFile() {
            return assetsFile;
        }

        public int recipeCount() {
            return recipeCount;
        }

        public int assetCount() {
            return assetCount;
        }

        public int mergedDuplicates() {
            return mergedDuplicates;
        }

        public long recipeBytes() {
            return recipeBytes;
        }

        public long assetBytes() {
            return assetBytes;
        }

        public List<String> errors() {
            return errors;
        }

        public List<String> warnings() {
            return warnings;
        }

        /** 归一化后的记录（已合并重复、已给冲突 id 加后缀），预览页必须用它。 */
        public List<RecipeRecord> records() {
            return records;
        }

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
        if (namespace == null || namespace.trim().isEmpty()) {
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

        boolean wantGuis = RecipeExportApi.exportGuis();
        boolean guisOnly = RecipeExportApi.guisOnly();
        // 底图归并：一个「布局」= 一条稳定语义 id；同布局下的不同画面 = 该 id 的变体。
        // 语义 id 不含内容哈希（跨导出稳定）；变体按内容哈希区分（不会张冠李戴）。
        Map<String, String> animByImage = new LinkedHashMap<>();
        Map<String, Integer> framesByImage = new LinkedHashMap<>();
        for (RecipeRecord record : normalized) {
            if (record.background != null && record.backgroundAnim != null
                    && !record.backgroundAnim.trim().isEmpty()) {
                if (!animByImage.containsKey(record.background)) {
                    animByImage.put(record.background, record.backgroundAnim);
                }
                if (!framesByImage.containsKey(record.background)) {
                    framesByImage.put(record.background, record.backgroundFrames);
                }
            }
        }
        Map<String, RecipeRecord> firstOfLayout = new LinkedHashMap<>();
        Map<String, Map<String, RecipeRecord>> variantsOf = new LinkedHashMap<>();
        for (RecipeRecord record : normalized) {
            if (record.background == null || record.background.trim().isEmpty()) {
                continue;
            }
            RecipeAsset asset = assets.get(record.background);
            if (asset == null) {
                continue;
            }
            String layoutSig = record.slots == null || record.slots.isEmpty()
                    ? "noslots"
                    : Integer.toHexString(layoutKeyOf(record, assets).hashCode());
            String semantic = "gui:"
                    + (record.type == null || record.type.trim().isEmpty() ? "unknown" : record.type)
                    + ":" + asset.width() + "x" + asset.height() + ":" + layoutSig;
            if (!firstOfLayout.containsKey(semantic)) {
                firstOfLayout.put(semantic, record);
            }
            Map<String, RecipeRecord> variants = variantsOf.get(semantic);
            if (variants == null) {
                variants = new LinkedHashMap<>();
                variantsOf.put(semantic, variants);
            }
            if (!variants.containsKey(record.background)) {
                variants.put(record.background, record);
            }
            record.gui = semantic;
        }

        List<String> recipeLines = new ArrayList<>(normalized.size());
        if (!guisOnly) {
            for (RecipeRecord record : normalized) {
                recipeLines.add(RecipeJson.line(io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.stamp(RecipeJson.recipe(record, layout, assets))));
            }
        }

        int animCount = 0;
        for (RecipeRecord r : normalized) {
            if (r.backgroundAnim != null && !r.backgroundAnim.trim().isEmpty()) {
                animCount++;
            }
        }
        ExporterLog.LOG.info("写入前：{} 条记录，其中 {} 条带动图", normalized.size(), animCount);

        // GUI 导出：一个布局一条记录，画面差异放进 variants
        List<String> guiLines = new ArrayList<>();
        for (Map.Entry<String, Map<String, RecipeRecord>> entry : variantsOf.entrySet()) {
            if (!wantGuis) {
                break;
            }
            String semantic = entry.getKey();
            RecipeRecord first = firstOfLayout.get(semantic);
            if (first == null) {
                continue;
            }
            JsonObject gui = new JsonObject();
            gui.addProperty("kind", "gui");
            gui.addProperty("id", semantic);
            gui.addProperty("type", first.type == null || first.type.trim().isEmpty()
                    ? "" : first.type);
            RecipeAsset baseAsset = assets.get(first.background);
            if (baseAsset != null) {
                gui.addProperty("width", baseAsset.width());
                gui.addProperty("height", baseAsset.height());
            }
            if (first.slots != null) {
                com.google.gson.JsonArray slotArr = new com.google.gson.JsonArray();
                for (RecipeSlot slot : first.slots) {
                    JsonObject so = new JsonObject();
                    so.addProperty("index", slot.index());
                    so.addProperty("role", slot.role());
                    so.addProperty("x", slot.x());
                    so.addProperty("y", slot.y());
                    so.addProperty("w", slot.width());
                    so.addProperty("h", slot.height());
                    slotArr.add(so);
                }
                gui.add("slots", slotArr);
            }
            if (first.machine != null) {
                if (first.machine.name != null && !first.machine.name.trim().isEmpty()) {
                    gui.addProperty("name", first.machine.name);
                }
                com.google.gson.JsonArray items = new com.google.gson.JsonArray();
                first.machine.catalysts.stream().sorted().forEach(items::add);
                if (items.size() > 0) {
                    gui.add("items", items);
                }
            }
            com.google.gson.JsonArray variants = new com.google.gson.JsonArray();
            Set<String> animAdded = new java.util.HashSet<>();
            try {
                Path guiDir = root.resolve(namespace).resolve("guis");
                Files.createDirectories(guiDir);
                for (Map.Entry<String, RecipeRecord> v : entry.getValue().entrySet()) {
                    String hash = v.getKey();
                    // 每种图案各自可以有自己的动图，按「图案 + 动图」去重
                    String animKeyForHash = animByImage.get(hash);
                    RecipeAsset animAsset = animKeyForHash == null
                            || !animAdded.add(hash + "|" + animKeyForHash)
                            ? null : assets.get(animKeyForHash);
                    RecipeAsset chosen = animAsset != null ? animAsset : assets.get(hash);
                    byte[] payload = bytesOf(chosen);
                    if (chosen == null || payload == null) {
                        continue;
                    }
                    String stem = hash.replaceAll("[^A-Za-z0-9_-]", "_");
                    String fileName = stem + (animAsset != null ? ".gif" : ".png");
                    io.github.zgxhzhr.meowarchive.exporter.core.ExportFiles.writeBytes(guiDir.resolve(fileName), payload);
                    JsonObject vo = new JsonObject();
                    vo.addProperty("hash", hash);
                    vo.addProperty("file", "guis/" + fileName);
                    vo.addProperty("data", java.util.Base64.getEncoder().encodeToString(payload));
                    if (animAsset != null) {
                        vo.addProperty("animated", true);
                        Integer frames = framesByImage.get(hash);
                        vo.addProperty("frames", frames == null ? 0 : frames.intValue());
                    }
                    variants.add(vo);
                }
            } catch (Throwable ignored) {
                // 写文件失败时仍保留 id 与几何
            }
            if (variants.size() > 0) {
                gui.add("variants", variants);
            }
            guiLines.add(io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.stamp(gui).toString());
        }

        // 动图报告：便于人工挑选要强制采集的底图
        List<String> reportLines = new ArrayList<>();
        reportLines.add("# 底图 id\t类别\t帧数\t是否动图");
        reportLines.add("# 把想强制按动图采集的 id 或类别复制到 force-animated.txt");
        for (RecipeRecord record : normalized) {
            if (record.background == null || record.background.trim().isEmpty()) {
                continue;
            }
            boolean animated = record.backgroundAnim != null
                    && !record.backgroundAnim.trim().isEmpty();
            reportLines.add(record.background + "\t"
                    + (record.type == null ? "" : record.type) + "\t"
                    + record.backgroundFrames + "\t"
                    + (animated ? "animated" : "static"));
        }

        List<JsonObject> assetObjects = new ArrayList<>();
        if (layout != Layout.INLINE) {
            for (RecipeAsset asset : assets.sorted()) {
                assetObjects.add(io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.stamp(asset.toJson()));
            }
        }

        Path dir = root.resolve(namespace);
        Files.createDirectories(dir);
        Path recipesFile = dir.resolve(namespace + "_recipes.json");
        Path guisFile = dir.resolve(namespace + "_guis.json");
        Path assetsFile = null;

        long recipeBytes = 0L;
        long assetBytes = 0L;
        switch (layout) {
            case DUAL: {
                List<String> all = new ArrayList<>(recipeLines.size() + assetObjects.size());
                for (JsonObject o : assetObjects) {
                    all.add(GSON.toJson(o));
                }
                all.addAll(recipeLines);
                recipeBytes = writeAtomic(recipesFile, all);
                break;
            }
            case SIDECAR: {
                assetsFile = dir.resolve(namespace + "_recipe_assets.json");
                List<String> assetLines = new ArrayList<>(assetObjects.size());
                for (JsonObject o : assetObjects) {
                    assetLines.add(GSON.toJson(o));
                }
                assetBytes = writeAtomic(assetsFile, assetLines);
                recipeBytes = writeAtomic(recipesFile, recipeLines);
                break;
            }
            default: {
                recipeBytes = writeAtomic(recipesFile, recipeLines);
                break;
            }
        }

        // GUI 导出不产出配方文件：避免留下 0 字节的 recipes.json
        if (guisOnly) {
            try {
                Files.deleteIfExists(recipesFile);
            } catch (Throwable ignored) {
                // 删不掉就算了
            }
        }

        if (!guiLines.isEmpty()) {
            writeAtomic(guisFile, guiLines);
        }
        try {
            writeAtomic(dir.resolve(namespace + "_animated-report.txt"), reportLines);
        } catch (Throwable ignored) {
            // 报告写失败不影响导出
        }

        return new Result(recipesFile, assetsFile, normalized.size(),
                layout == Layout.INLINE ? 0 : assetObjects.size(),
                prepared.merged(), recipeBytes, assetBytes, errors, warnings, prepared.records());
    }

    // ---------------------------------------------------------------- 归并

    private static final class Normalized {
        private final List<RecipeRecord> records;
        private final int merged;

        Normalized(List<RecipeRecord> records, int merged) {
            this.records = records;
            this.merged = merged;
        }

        List<RecipeRecord> records() {
            return records;
        }

        int merged() {
            return merged;
        }
    }

    private static Normalized normalize(List<RecipeRecord> records,
                                        List<String> errors,
                                        List<String> warnings) {
        List<RecipeRecord> incoming = records == null
                ? Collections.<RecipeRecord>emptyList() : records;
        List<RecipeRecord> sorted = new ArrayList<>(incoming);
        sorted.sort(new Comparator<RecipeRecord>() {
            @Override
            public int compare(RecipeRecord a, RecipeRecord b) {
                String left = a.recipeId == null ? "" : a.recipeId;
                String right = b.recipeId == null ? "" : b.recipeId;
                return left.compareTo(right);
            }
        });

        int merged = 0;
        Map<String, RecipeRecord> byId = new LinkedHashMap<>();
        for (RecipeRecord record : sorted) {
            if (record.recipeId == null || record.recipeId.trim().isEmpty()) {
                errors.add("recipe-blank-id");
                continue;
            }
            RecipeRecord existing = byId.get(record.recipeId);
            if (existing == null) {
                byId.put(record.recipeId, record);
                continue;
            }
            // 同 id 不代表同一条配方：自造类别的 id 信息量有限，会碰撞。
            // 只有内容签名一致才合并，否则加后缀另立一条，绝不静默丢数据。
            if (RecipeSignature.of(existing).equals(RecipeSignature.of(record))) {
                byId.put(record.recipeId, merge(existing, record));
                merged++;
            } else {
                String collided = record.recipeId + "#"
                        + RecipeSignature.shortHash(RecipeSignature.of(record));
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
        result.sort(new Comparator<RecipeRecord>() {
            @Override
            public int compare(RecipeRecord a, RecipeRecord b) {
                return a.recipeId.compareTo(b.recipeId);
            }
        });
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

    private static void normalizeOne(RecipeRecord record, List<String> errors,
                                     List<String> warnings) {
        if (record.targets.isEmpty()) {
            errors.add("recipe-no-target:" + record.recipeId);
        }
        if (record.outputs.isEmpty()) {
            errors.add("recipe-no-output:" + record.recipeId);
        }
        if (record.displayedBy == null || record.displayedBy.trim().isEmpty()) {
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
        List<RecipeRecord> list = records == null
                ? Collections.<RecipeRecord>emptyList() : records;
        for (RecipeRecord record : list) {
            if (record.machine != null && !blank(record.machine.icon)
                    && !assets.contains(record.machine.icon)) {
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

    /** 布局键：类别 + 底图尺寸 + 槽位坐标签名。 */
    private static String layoutKeyOf(RecipeRecord record, AssetTable assets) {
        RecipeAsset asset = assets.get(record.background);
        StringBuilder sb = new StringBuilder();
        sb.append(record.type == null ? "" : record.type).append('|')
                .append(asset == null ? "?" : asset.width() + "x" + asset.height()).append('|');
        for (RecipeSlot slot : record.slots) {
            sb.append(slot.x()).append(',').append(slot.y()).append(',')
                    .append(slot.width()).append('x').append(slot.height()).append(';');
        }
        return sb.toString();
    }

    /** 资产字节：内存版取 base64，落盘版读文件。 */
    public static byte[] bytesOf(RecipeAsset asset) {
        if (asset == null) {
            return null;
        }
        try {
            if (asset.file() != null && !asset.file().trim().isEmpty()) {
                Path root = RecipeExportApi.outputRoot();
                if (root != null) {
                    Path path = root.resolve(RecipeExportApi.exportNamespace())
                            .resolve(asset.file());
                    if (Files.exists(path)) {
                        return Files.readAllBytes(path);
                    }
                }
                return null;
            }
            return asset.base64() == null ? null
                    : java.util.Base64.getDecoder().decode(asset.base64());
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean blank(String value) {
        return value == null || value.trim().isEmpty();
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
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
        return bytes;
    }
}
