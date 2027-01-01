package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.dimension.DimensionType;

/**
 * 从来源维度类型、代表群系与昼夜时相采样天空、雾、天光与繁星。
 *
 * <p>旧版本没有环境属性时间轴，这里用本版维度类型的时间进度、群系颜色与
 * 原版天空/雾的昼夜公式推算；不修改存档时间，也不加载额外区块。
 */
final class DimensionSky {
    private DimensionSky() {}

    private static final int DAY_TICKS = 24000;

    /** 结构生成记录携带来源维度时按该维度采样；空来源保持旧预设。 */
    static void attach(MinecraftServer server, StructureData data, JsonObject source, Biome biome) {
        if (source == null || !source.has("dimension")) return;
        try {
            ResourceLocation id = ResourceLocation.tryParse(source.get("dimension").getAsString());
            if (id == null || id.getNamespace().equals("meowarchive")) return;
            ServerLevel level = server.getLevel(ResourceKey.create(Registry.DIMENSION_REGISTRY, id));
            if (level != null) attachWithKey(data, id, level.dimensionType(), biome, biomeId(server, biome));
        } catch (RuntimeException | LinkageError e) {
            ExporterLog.LOG.debug("无法解析预览维度 {}", data.id, e);
        }
    }

    /** 1.18.2 等早期群系导出没有记录来源维度时按主世界采样。 */
    static void attachOverworld(MinecraftServer server, StructureData data, Biome biome) {
        try {
            ServerLevel level = server.overworld();
            if (level != null) attachWithKey(data, level.dimension().location(), level.dimensionType(), biome, biomeId(server, biome));
        } catch (RuntimeException | LinkageError e) {
            ExporterLog.LOG.debug("无法采样主世界天空", e);
        }
    }

    /** 手动选区与真实世界切片：取维度类型与选区中心群系。 */
    static void attach(StructureData data, ServerLevel level, Biome biome) {
        try {
            attachWithKey(data, level.dimension().location(), level.dimensionType(), biome, biomeId(level.getServer(), biome));
        } catch (RuntimeException | LinkageError e) {
            ExporterLog.LOG.debug("维度 {} 天空采样失败，保留默认预览", data.id, e);
        }
    }

    static void attach(StructureData data, ResourceLocation id, DimensionType type) {
        attachWithKey(data, id, type, null, null);
    }

    private static void attachWithKey(StructureData data, ResourceLocation id, DimensionType type, Biome biome, String biomeId) {
        try {
            if (biome == null && data.tintBiomes != null) {
                BlockPos pos = data.tintOrigin.offset(data.sizeX / 2, data.sizeY / 2, data.sizeZ / 2);
                biome = data.tintBiomes.getBiome(pos);
            }
            data.skyProfile = sample(id, type, biome, biomeId);
        } catch (RuntimeException | LinkageError e) {
            ExporterLog.LOG.debug("维度 {} 天空采样失败，保留默认预览", id, e);
        }
    }

    private static String biomeId(MinecraftServer server, Biome biome) {
        if (biome == null) return null;
        try {
            ResourceLocation key = server.registryAccess().registryOrThrow(Registry.BIOME_REGISTRY).getKey(biome);
            return key == null ? null : key.toString();
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }

    static JsonObject sample(ResourceLocation id, DimensionType type, Biome biome, String biomeId) {
        JsonObject result = new JsonObject();
        String skybox = skybox(type);
        boolean fixed = type.hasFixedTime();
        boolean skylight = type.hasSkyLight();
        result.addProperty("dimension", id.toString());
        if (biomeId != null) result.addProperty("biome", biomeId);
        result.addProperty("skybox", skybox);
        result.addProperty("skylight", skylight);
        result.addProperty("ceiling", type.hasCeiling());
        result.addProperty("fastLava", type.ultraWarm());
        result.addProperty("periodTicks", fixed ? 0 : DAY_TICKS);
        int baseSky = biome == null ? defaultSky(skybox) : biome.getSkyColor();
        int baseFog = biome == null ? defaultFog(skybox) : biome.getFogColor();
        JsonArray frames = new JsonArray();
        int count = fixed ? 1 : 48;
        for (int i = 0; i < count; i++) {
            long dayTime = fixed ? 0L : (long) DAY_TICKS * i / count;
            float tod = type.timeOfDay(dayTime);
            float wave = (float) Math.cos(tod * Math.PI * 2.0);
            float skyFactor = clamp(wave * 2.0f + 0.5f, 0.0f, 1.0f);
            float sun = wrapDegrees(tod * 360.0f);
            float moon = sun + 180.0f;
            int sky = "none".equals(skybox) ? 0 : scale(baseSky, skyFactor);
            int fog = fogColor(baseFog, skybox, skyFactor);
            float factor;
            int light;
            if ("overworld".equals(skybox)) {
                factor = fixed ? clamp(wave * 2.0f + 0.5f, 0.24f, 1.0f) : daylightCurve(dayTime);
                float blend = clamp((factor - 0.24f) / 0.76f, 0.0f, 1.0f);
                light = lerpRgb(0x7a7aff, 0xffffff, blend);
            } else {
                factor = 0.0f;
                light = "end".equals(skybox) ? 0xac60cd : 0x7a7aff;
            }
            float stars = skylight && !fixed ? starBrightness(wave) : 0.0f;
            JsonObject frame = new JsonObject();
            frame.addProperty("sky", sky);
            frame.addProperty("fog", fog);
            frame.addProperty("light", light);
            frame.addProperty("factor", factor);
            frame.addProperty("stars", stars);
            frame.addProperty("sun", sun);
            frame.addProperty("moon", moon);
            frame.addProperty("starAngle", sun);
            frames.add(frame);
        }
        result.add("frames", frames);
        return result;
    }

    private static String skybox(DimensionType type) {
        try {
            ResourceLocation effects = type.effectsLocation();
            if (effects != null) {
                String path = effects.getPath();
                if (path.endsWith("the_end") || path.equals("end")) return "end";
                if (path.endsWith("the_nether") || path.equals("nether")) return "none";
                if (path.endsWith("overworld")) return "overworld";
            }
        } catch (RuntimeException | LinkageError ignored) {
            // 退回按是否有天光推断
        }
        return type.hasSkyLight() ? "overworld" : "none";
    }

    private static int defaultSky(String skybox) {
        return "overworld".equals(skybox) ? 0x78a7ff : 0;
    }

    private static int defaultFog(String skybox) {
        if ("overworld".equals(skybox)) return 0xc0d8ff;
        if ("end".equals(skybox)) return 0x181318;
        return 0;
    }

    private static int fogColor(int base, String skybox, float skyFactor) {
        float r, g, b;
        if ("overworld".equals(skybox)) {
            float rg = skyFactor * 0.94f + 0.06f;
            float bb = skyFactor * 0.91f + 0.09f;
            return rgb(channel((base >> 16) & 255, rg), channel((base >> 8) & 255, rg), channel(base & 255, bb));
        }
        if ("end".equals(skybox)) {
            r = channel((base >> 16) & 255, 0.15f);
            g = channel((base >> 8) & 255, 0.15f);
            b = channel(base & 255, 0.15f);
        } else {
            r = (base >> 16) & 255;
            g = (base >> 8) & 255;
            b = base & 255;
        }
        return rgb((int) r, (int) g, (int) b);
    }

    /** 与 26.3 白天时间轴一致的天光系数曲线：日间 1，夜间 0.24，过渡线性。 */
    private static float daylightCurve(long dayTime) {
        long t = dayTime % DAY_TICKS;
        if (t < 0) t += DAY_TICKS;
        if (t < 730) return 0.24f + 0.76f * (t + DAY_TICKS - 22860) / 1870.0f;
        if (t <= 11270) return 1.0f;
        if (t < 13140) return 1.0f - 0.76f * (t - 11270) / 1870.0f;
        if (t <= 22860) return 0.24f;
        return 0.24f + 0.76f * (t - 22860) / 1140.0f;
    }

    private static float starBrightness(float wave) {
        float s = 1.0f - clamp(wave * 2.0f + 0.25f, 0.0f, 1.0f);
        return s * s * 0.5f;
    }

    private static float wrapDegrees(float value) {
        float v = value % 360.0f;
        return v < 0 ? v + 360.0f : v;
    }

    private static int scale(int color, float factor) {
        return rgb(
                channel((color >> 16) & 255, factor),
                channel((color >> 8) & 255, factor),
                channel(color & 255, factor));
    }

    private static int channel(int value, float factor) {
        int c = Math.round(value * factor);
        return c < 0 ? 0 : (c > 255 ? 255 : c);
    }

    private static int lerpRgb(int from, int to, float t) {
        return rgb(
                Math.round(((from >> 16) & 255) + (((to >> 16) & 255) - ((from >> 16) & 255)) * t),
                Math.round(((from >> 8) & 255) + (((to >> 8) & 255) - ((from >> 8) & 255)) * t),
                Math.round((from & 255) + ((to & 255) - (from & 255)) * t));
    }

    private static int rgb(int r, int g, int b) {
        return (clamp255(r) << 16) | (clamp255(g) << 8) | clamp255(b);
    }

    private static int clamp255(int v) {
        return v < 0 ? 0 : (v > 255 ? 255 : v);
    }

    private static float clamp(float value, float min, float max) {
        return value < min ? min : (value > max ? max : value);
    }
}
