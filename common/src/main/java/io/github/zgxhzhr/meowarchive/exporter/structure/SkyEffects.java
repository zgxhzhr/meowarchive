package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.platform.Services;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.ResourceProvider;
import java.io.IOException;
import java.io.Reader;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;

/** 只消费资源声明和配置，不执行模组着色器。资源重载后重新发现规则。 */
final class SkyEffects {
    private static final class Rules {
        final Set<String> biomes = new HashSet<String>();
        final Set<String> providers = new HashSet<String>();
    }

    private static final Map<ResourceManager, Rules> CACHE = new WeakHashMap<ResourceManager, Rules>();

    static JsonObject resolve(JsonObject profile, ResourceProvider resources) {
        if (profile == null || !profile.has("biome") || !(resources instanceof ResourceManager)) return profile;
        ResourceManager manager = (ResourceManager) resources;
        try {
            String biome = profile.get("biome").getAsString();
            Rules rules;
            synchronized (CACHE) {
                rules = CACHE.get(manager);
                if (rules == null) {
                    rules = discover(manager);
                    CACHE.put(manager, rules);
                }
            }
            boolean match = rules.biomes.contains(biome);
            if (!match) {
                for (String namespace : rules.providers) {
                    if (Services.PLATFORM.auroraEnabled(namespace, biome)) {
                        match = true;
                        break;
                    }
                }
            }
            if (match) {
                JsonObject copy = new JsonObject();
                for (Map.Entry<String, JsonElement> entry : profile.entrySet()) {
                    copy.add(entry.getKey(), entry.getValue());
                }
                copy.addProperty("aurora", true);
                return copy;
            }
        } catch (RuntimeException e) {
            ExporterLog.LOG.debug("无法解析天空效果", e);
        } catch (LinkageError e) {
            ExporterLog.LOG.debug("无法解析天空效果", e);
        }
        return profile;
    }

    private static Rules discover(ResourceManager manager) {
        Rules rules = new Rules();
        try {
            for (ResourceLocation id : manager.listResources("shaders", path -> path.endsWith("/aurora.fsh"))) {
                if (id != null) rules.providers.add(id.getNamespace());
            }
        } catch (RuntimeException e) {
            ExporterLog.LOG.debug("无法枚举极光着色器", e);
        }
        try {
            for (ResourceLocation id : manager.listResources("meowarchive/sky_effects", path -> path.endsWith("/aurora.json"))) {
                if (id == null) continue;
                try {
                    for (Resource resource : manager.getResources(id)) {
                        try (Reader reader = new java.io.InputStreamReader(resource.getInputStream(), java.nio.charset.StandardCharsets.UTF_8)) {
                            readRule(id, reader, rules);
                        } catch (IOException | RuntimeException e) {
                            ExporterLog.LOG.debug("忽略无效天空效果 {}", id, e);
                        }
                    }
                } catch (IOException | RuntimeException e) {
                    ExporterLog.LOG.debug("忽略无效天空效果 {}", id, e);
                }
            }
        } catch (RuntimeException e) {
            ExporterLog.LOG.debug("无法枚举天空效果声明", e);
        }
        return rules;
    }

    private static void readRule(ResourceLocation id, Reader reader, Rules rules) {
        JsonElement parsed = new JsonParser().parse(reader);
        if (parsed == null || !parsed.isJsonObject()) return;
        JsonObject json = parsed.getAsJsonObject();
        JsonElement biomes = json.get("biomes");
        if (biomes == null || !biomes.isJsonArray()) return;
        for (JsonElement entry : biomes.getAsJsonArray()) {
            if (entry != null && entry.isJsonPrimitive() && entry.getAsJsonPrimitive().isString()) {
                rules.biomes.add(entry.getAsString());
            }
        }
    }
}
