package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.serialization.JsonOps;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import com.mojang.serialization.DynamicOps;
import net.minecraft.resources.RegistryWriteOps;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.world.level.levelgen.feature.structures.StructureTemplatePool;

import java.io.InputStreamReader;
import java.io.Reader;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 找出「被追加进现有模板池的部件」。
 *
 * <p>模组往原版结构里加东西不一定留资源文件：有的直接在 {@code ServerAboutToStartEvent}
 * 里拿到运行中的 {@link StructureTemplatePool}，往它的 {@code templates} / {@code rawTemplates}
 * 里塞元素（例如 irons_spellbooks 往村庄房子池里加神父塔）。磁盘上既没有
 * {@code data/minecraft/worldgen} 覆盖，注册表里也没有新条目，只能靠比对发现。
 *
 * <p>做法：把运行中的池子编码回 JSON，和磁盘上最底层（原版）那份池子文件比，多出来的就是追加件。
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
            Map<String, Integer> reference = readReference(server, poolId);
            if (reference == null) {
                continue;
            }
            Map<String, Integer> live = readLive(entry.getValue(), ops);
            if (live == null) {
                continue;
            }
            if (live == null) {
                continue;
            }
            for (Map.Entry<String, Integer> element : live.entrySet()) {
                int extra = element.getValue() - reference.getOrDefault(element.getKey(), 0);
                if (extra <= 0) {
                    continue;
                }
                ResourceLocation template = ResourceLocation.tryParse(element.getKey());
                if (template == null) {
                    continue;
                }
                if (!poolId.getNamespace().equals(namespace)
                        && !template.getNamespace().equals(namespace)) {
                    continue;
                }
                out.add(new Injection(poolId, template, extra));
            }
        }
        out.sort(Comparator.comparing((Injection i) -> i.pool().toString())
                .thenComparing(i -> i.template().toString()));
        ExporterLog.LOG.info("追加部件扫描：共 {} 个池，命中 {}", pools, out.size());
        return out;
    }

    /** 磁盘上最底层（原版）那份池子文件；读取失败返回 null。 */
    private static Map<String, Integer> readReference(MinecraftServer server, ResourceLocation poolId) {
        ResourceLocation file = new ResourceLocation(poolId.getNamespace(),
                "worldgen/template_pool/" + poolId.getPath() + ".json");
        List<Resource> stack;
        try {
            stack = net.minecraft.client.Minecraft.getInstance().getResourceManager().getResources(file);
        } catch (Exception e) {
            return null;
        }
        if (stack.isEmpty()) {
            return null;
        }
        // 资源栈是按优先级从低到高排列的，第一个才是最底层的原版那份
        Resource base = stack.get(0);
        try (Reader reader = new InputStreamReader(base.getInputStream(), java.nio.charset.StandardCharsets.UTF_8)) {
            return collect(new JsonParser().parse(reader));
        } catch (Exception e) {
            ExporterLog.LOG.debug("模板池原版参照读取失败 {}: {}", poolId, e.toString());
            return null;
        }
    }

    /** 运行中的池子编码回 JSON，形状和磁盘上的池子文件一致。 */
    private static Map<String, Integer> readLive(StructureTemplatePool pool, DynamicOps<JsonElement> ops) {
        JsonElement json;
        try {
            json = StructureTemplatePool.DIRECT_CODEC
                    .encodeStart(ops, pool)
                    .result()
                    .orElse(null);
        } catch (Throwable t) {
            return null;
        }
        return json == null ? null : collect(json);
    }

    /** 把池子 JSON 收敛成「模板 id → 出现次数」，权重展开成次数。 */
    private static Map<String, Integer> collect(JsonElement json) {
        Map<String, Integer> out = new LinkedHashMap<>();
        walk(json, 1, out);
        return out;
    }

    private static void walk(JsonElement element, int weight, Map<String, Integer> out) {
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
            out.merge(location.getAsString(), current, Integer::sum);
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
