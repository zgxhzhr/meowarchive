package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.resources.RegistryWriteOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.world.level.levelgen.feature.structures.StructurePoolElement;
import net.minecraft.world.level.levelgen.feature.structures.StructureTemplatePool;

import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * 找出「被追加进现有模板池的部件」。
 *
 * <p>模组往原版结构里加东西不一定留资源文件：有的直接拿到运行中的
 * {@link StructureTemplatePool}，往它生成时实际使用的列表里塞元素（例如
 * irons_spellbooks 往村庄房子池里加神父塔）。磁盘上既没有 {@code data/minecraft/worldgen}
 * 覆盖，注册表里也没有新条目，只能靠比对发现。
 *
 * <p>用生成时实际抽取的元素与资源栈底层的池定义比较。只从差异项继续查找拼图连接。
 */
public final class InjectedParts {

    /** 一条追加记录：哪个池被加了哪个模板、加了几个。 */
    public static final class Injection {
        private final ResourceLocation pool;
        private final ResourceLocation template;
        private final int count;

        public Injection(ResourceLocation pool, ResourceLocation template, int count) {
            this.pool = pool;
            this.template = template;
            this.count = count;
        }

        public ResourceLocation pool() {
            return pool;
        }

        public ResourceLocation template() {
            return template;
        }

        public int count() {
            return count;
        }

        @Override
        public boolean equals(Object other) {
            if (this == other) {
                return true;
            }
            if (!(other instanceof Injection)) {
                return false;
            }
            Injection injection = (Injection) other;
            return count == injection.count && pool.equals(injection.pool)
                    && template.equals(injection.template);
        }

        @Override
        public int hashCode() {
            int result = pool.hashCode();
            result = 31 * result + template.hashCode();
            result = 31 * result + count;
            return result;
        }

        @Override
        public String toString() {
            return pool + " +" + count + " " + template;
        }
    }

    private InjectedParts() {
    }

    /**
     * 扫描所有模板池，返回与命名空间相关的追加件（池在原命名空间，或模板属于该命名空间）。
     */
    public static List<Injection> scan(MinecraftServer server, String namespace) {
        Registry<StructureTemplatePool> registry =
                server.registryAccess().registryOrThrow(Registry.TEMPLATE_POOL_REGISTRY);
        // 必须带注册表：池子的 fallback 是 Holder，裸 JsonOps 会把被引用的池子整个内联，
        // 两个池互相 fallback 就会无限递归（StackOverflowError）。
        DynamicOps<JsonElement> ops = RegistryWriteOps.create(JsonOps.INSTANCE, server.registryAccess());
        List<Injection> out = new ArrayList<>();
        int pools = 0;
        for (Map.Entry<ResourceKey<StructureTemplatePool>, StructureTemplatePool> entry : registry.entrySet()) {
            pools++;
            ResourceLocation poolId = entry.getKey().location();
            Map<ResourceLocation, Integer> reference = readReference(server, poolId);
            if (reference == null) {
                continue;
            }
            out.addAll(additions(namespace, poolId, reference, readLive(entry.getValue(), ops)));
        }
        out.sort(Comparator.comparing((Injection i) -> i.pool().toString())
                .thenComparing(i -> i.template().toString()));
        ExporterLog.LOG.info("追加部件扫描：共 {} 个池，命中 {}", pools, out.size());
        return out;
    }

    static List<Injection> additions(String namespace, ResourceLocation pool,
                                     Map<ResourceLocation, Integer> reference,
                                     Map<ResourceLocation, Integer> live) {
        List<Injection> out = new ArrayList<>();
        live.forEach((template, count) -> {
            if (!pool.getNamespace().equals(namespace) && !template.getNamespace().equals(namespace)) {
                return;
            }
            int extra = count - reference.getOrDefault(template, 0);
            if (extra > 0) {
                out.add(new Injection(pool, template, extra));
            }
        });
        return out;
    }

    /**
     * 磁盘上最底层（原版）那份池子文件；没有文件或读取失败返回 null。
     *
     * <p>1.16.5 原版模板池是代码注册的 {@code BuiltinRegistries} 条目，资源栈里没有它们的 JSON；
     * 这类池子拿不到独立基准，按「缺失基准不当作空池」跳过，避免把整个池误报为追加件。
     * 带数据包定义（通常是模组自己的池或数据包覆盖）的池才参与差异比较。
     */
    private static Map<ResourceLocation, Integer> readReference(MinecraftServer server, ResourceLocation poolId) {
        ResourceLocation file = new ResourceLocation(poolId.getNamespace(),
                "worldgen/template_pool/" + poolId.getPath() + ".json");
        List<Resource> stack;
        try {
            // 1.16.5 的 MinecraftServer 没有公开的 getResourceManager()，用本版已有的
            // AuxiliaryLevels 反射取出服务端 ServerResources 的资源管理器；它读的是服务端数据包，
            // 包含世界 datapacks 与模组数据包，不是客户端资源管理器。
            // 资源栈按优先级从低到高排列（FallbackResourceManager.getResources 正序遍历），第 0 个最底层。
            net.minecraft.server.packs.resources.ResourceManager resources =
                    AuxiliaryLevels.resourceManager(server);
            if (resources == null) {
                // 取不到服务端数据包时不能把参照当空池，否则整个自定义池都会被误报为追加项。
                return null;
            }
            stack = resources.getResources(file);
        } catch (Exception e) {
            ExporterLog.LOG.debug("模板池原版参照不存在 {}: {}", poolId, e.toString());
            return null;
        }
        if (stack.isEmpty()) {
            return null;
        }
        Resource base = stack.get(0);
        try (Reader reader = new InputStreamReader(base.getInputStream(), StandardCharsets.UTF_8)) {
            return collect(new JsonParser().parse(reader));
        } catch (Exception e) {
            ExporterLog.LOG.debug("模板池原版参照读取失败 {}: {}", poolId, e.toString());
            return null;
        }
    }

    /** DIRECT_CODEC 只读 rawTemplates。有些模组只修改生成时使用的加权列表，逐元素读取还可隔离无法编码的元素。 */
    static Map<ResourceLocation, Integer> readLive(StructureTemplatePool pool, DynamicOps<JsonElement> ops) {
        Map<StructurePoolElement, Integer> weights = new IdentityHashMap<>();
        try {
            // 只读副本：独立固定种子，不消耗世界随机数，也不改注册表。
            for (StructurePoolElement element : pool.getShuffledTemplates(new Random(0L))) {
                weights.merge(element, 1, Integer::sum);
            }
        } catch (RuntimeException | LinkageError failure) {
            ExporterLog.LOG.debug("读取运行时模板池失败", failure);
            return java.util.Collections.emptyMap();
        }
        Map<ResourceLocation, Integer> out = new LinkedHashMap<>();
        weights.forEach((element, weight) -> {
            try {
                StructurePoolElement.CODEC.encodeStart(ops, element).result()
                        .ifPresent(json -> walk(json, weight, out));
            } catch (RuntimeException | LinkageError failure) {
                ExporterLog.LOG.debug("跳过无法编码的模板池元素", failure);
            }
        });
        return out;
    }

    /** 把池子 JSON 收敛成「模板 id → 出现次数」，权重展开成次数。 */
    static Map<ResourceLocation, Integer> collect(JsonElement json) {
        Map<ResourceLocation, Integer> out = new LinkedHashMap<>();
        walk(json, 1, out);
        return out;
    }

    private static void walk(JsonElement element, int weight, Map<ResourceLocation, Integer> out) {
        if (element == null || element.isJsonNull()) {
            return;
        }
        if (element.isJsonArray()) {
            for (JsonElement child : element.getAsJsonArray()) {
                walk(child, weight, out);
            }
            return;
        }
        if (!element.isJsonObject()) {
            return;
        }
        JsonObject object = element.getAsJsonObject();
        int current = weight;
        JsonElement weightElement = object.get("weight");
        if (weightElement != null && weightElement.isJsonPrimitive()) {
            current = weightElement.getAsInt();
        }
        JsonElement location = object.get("location");
        if (location != null && location.isJsonPrimitive()) {
            ResourceLocation id = ResourceLocation.tryParse(location.getAsString());
            if (id != null && !id.getPath().isEmpty()) {
                out.merge(id, current, Integer::sum);
            }
            return;
        }
        if (object.has("elements")) {
            walk(object.get("elements"), current, out);
        }
        if (object.has("element")) {
            walk(object.get("element"), current, out);
        }
    }
}
