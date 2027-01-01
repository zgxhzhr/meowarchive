package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.dimension.Dimension;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.phys.Vec3;

/**
 * 从来源维度、代表群系与昼夜时相采样天空、雾、天光与繁星。
 *
 * <p>1.14/1.15 没有环境属性时间轴，这里使用本版 {@link Dimension} 的昼夜进度与雾色、
 * 群系天空色以及原版天空/雾公式推算；不修改存档时间，也不加载额外区块。
 */
final class DimensionSky {
    private DimensionSky() {}

    private static final int DAY_TICKS = 24000;

    /** 结构生成记录携带来源维度时按该维度采样；空来源保持旧预设。 */
    static void attach(MinecraftServer server, StructureData data, JsonObject source, Biome biome) {
        if (source == null || !source.has("dimension")) return;
        try {
            ResourceLocation id = new ResourceLocation(source.get("dimension").getAsString());
            if (id.getNamespace().equals("meowarchive")) return;
            DimensionType type = Registry.DIMENSION_TYPE.get(id);
            if (type == null) return;
            Dimension dimension = dimensionOf(server, type);
            if (dimension != null) attach(data, id, type, dimension, biome);
        } catch (RuntimeException | LinkageError e) {
            ExporterLog.LOG.debug("无法解析预览维度 {}", data.id, e);
        }
    }

    /** 群系导出没有记录来源维度时按主世界采样。 */
    static void attachOverworld(MinecraftServer server, StructureData data, Biome biome) {
        try {
            DimensionType type = DimensionType.OVERWORLD;
            ResourceLocation id = DimensionType.getName(type);
            Dimension dimension = dimensionOf(server, type);
            if (dimension != null) attach(data, id, type, dimension, biome);
        } catch (RuntimeException | LinkageError e) {
            ExporterLog.LOG.debug("无法采样主世界天空", e);
        }
    }

    /** 手动选区与真实世界切片：取维度与选区中心群系。 */
    static void attach(StructureData data, ServerLevel level, Biome biome) {
        try {
            Dimension dimension = level.getDimension();
            DimensionType type = dimension.getType();
            attach(data, DimensionType.getName(type), type, dimension, biome);
        } catch (RuntimeException | LinkageError e) {
            ExporterLog.LOG.debug("维度 {} 天空采样失败，保留默认预览", data.id, e);
        }
    }

    private static Dimension dimensionOf(MinecraftServer server, DimensionType type) {
        ServerLevel level = server.getLevel(type);
        if (level != null) return level.getDimension();
        ServerLevel overworld = server.getLevel(DimensionType.OVERWORLD);
        return overworld == null ? null : type.create(overworld);
    }

    static void attach(StructureData data, ResourceLocation id, DimensionType type, Dimension dimension, Biome biome) {
        try {
            if (biome == null && data.tintBiomes != null) {
                BlockPos pos = data.tintOrigin.offset(data.sizeX / 2, data.sizeY / 2, data.sizeZ / 2);
                biome = data.tintBiomes.getNoiseBiome(pos.getX() >> 2, 64 >> 2, pos.getZ() >> 2);
            }
            data.skyProfile = sample(id, type, dimension, biome, biomeId(biome));
        } catch (RuntimeException | LinkageError e) {
            ExporterLog.LOG.debug("维度 {} 天空采样失败，保留默认预览", id, e);
        }
    }

    private static String biomeId(Biome biome) {
        if (biome == null) return null;
        try {
            ResourceLocation key = Registry.BIOME.getKey(biome);
            return key == null ? null : key.toString();
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }

    static JsonObject sample(ResourceLocation id, DimensionType type, Dimension dimension, Biome biome, String biomeId) {
        JsonObject result = new JsonObject();
        String skybox = skybox(type, dimension);
        boolean fixed = !"overworld".equals(skybox);
        boolean skylight = dimension.isHasSkyLight();
        result.addProperty("dimension", id.toString());
        if (biomeId != null) result.addProperty("biome", biomeId);
        result.addProperty("skybox", skybox);
        result.addProperty("skylight", skylight);
        result.addProperty("ceiling", dimension.isHasCeiling());
        result.addProperty("fastLava", dimension.isUltraWarm());
        result.addProperty("periodTicks", fixed ? 0 : DAY_TICKS);
        int baseSky = biome == null ? defaultSky(skybox) : biome.getSkyColor();
        JsonArray frames = new JsonArray();
        int count = fixed ? 1 : 48;
        for (int i = 0; i < count; i++) {
            long dayTime = fixed ? 0L : (long) DAY_TICKS * i / count;
            float tod = "end".equals(skybox) ? 0.5f : dimension.getTimeOfDay(dayTime, 0.0f);
            float wave = (float) Math.cos(tod * Math.PI * 2.0);
            float skyFactor = clamp(wave * 2.0f + 0.5f, 0.0f, 1.0f);
            float sun = wrapDegrees(tod * 360.0f);
            float moon = sun + 180.0f;
            int sky = "none".equals(skybox) ? 0 : scale(baseSky, skyFactor);
            int fog = vecColor(dimension.getFogColor(tod, 0.0f));
            float factor;
            int light;
            if ("overworld".equals(skybox)) {
                factor = daylightCurve(dayTime);
                light = lerpRgb(0x7a7aff, 0xffffff, clamp((factor - 0.24f) / 0.76f, 0.0f, 1.0f));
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

    private static String skybox(DimensionType type, Dimension dimension) {
        if (type == DimensionType.THE_END) return "end";
        if (!dimension.isHasSkyLight()) return "none";
        return "overworld";
    }

    private static int defaultSky(String skybox) {
        return "overworld".equals(skybox) ? 0x78a7ff : 0;
    }

    private static int vecColor(Vec3 color) {
        if (color == null) return 0;
        return rgb(channel01(color.x), channel01(color.y), channel01(color.z));
    }

    private static int channel01(double value) {
        int c = (int) Math.round(value * 255.0);
        return c < 0 ? 0 : (c > 255 ? 255 : c);
    }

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
