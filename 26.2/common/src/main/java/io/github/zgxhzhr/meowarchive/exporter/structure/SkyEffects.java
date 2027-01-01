package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.platform.Services;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceProvider;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;

/** 只消费资源声明和配置，不执行模组着色器。资源重载后重新发现规则。 */
final class SkyEffects {
    private record Rules(Set<String> biomes, Set<String> providers) {}
    private static final java.util.Map<ResourceManager, Rules> CACHE = new java.util.WeakHashMap<>();

    static JsonObject resolve(JsonObject profile, ResourceProvider resources) {
        if (!profile.has("biome") || !(resources instanceof ResourceManager manager)) return profile;
        try {
            String biome = profile.get("biome").getAsString();
            Rules rules;
            synchronized (CACHE) {
                rules = CACHE.computeIfAbsent(manager, SkyEffects::discover);
            }
            if (rules.biomes.contains(biome) || rules.providers.stream()
                    .anyMatch(ns -> Services.PLATFORM.auroraEnabled(ns, biome))) {
                var copy = profile.deepCopy();
                copy.addProperty("aurora", true);
                return copy;
            }
        } catch (RuntimeException | LinkageError e) {
            ExporterLog.LOG.debug("无法解析天空效果", e);
        }
        return profile;
    }

    private static Rules discover(ResourceManager manager) {
        var rules = new Rules(new HashSet<>(), new HashSet<>());
        manager.listResources("shaders", id -> id.getPath().endsWith("/aurora.fsh"))
                .keySet().forEach(id -> rules.providers.add(id.getNamespace()));
        manager.listResources("meowarchive/sky_effects", id -> id.getPath().endsWith("/aurora.json"))
                .forEach((id, resource) -> {
                    try (var reader = resource.openAsReader()) {
                        var json = JsonParser.parseReader(reader).getAsJsonObject();
                        for (var entry : json.getAsJsonArray("biomes")) {
                            if (entry.isJsonPrimitive() && entry.getAsJsonPrimitive().isString())
                                rules.biomes.add(entry.getAsString());
                        }
                    } catch (IOException | RuntimeException e) {
                        ExporterLog.LOG.debug("忽略无效天空效果 {}", id, e);
                    }
                });
        return rules;
    }
}
