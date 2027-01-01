package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.biome.Biome;
import net.minecraft.world.dimension.Dimension;
import net.minecraft.world.dimension.DimensionType;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.World;

/**
 * 旧版天空采样：没有环境属性时间轴与数据驱动维度类型，按当前世界/维度提供器的昼夜进度、
 * 雾色与群系天空色计算预览 profile。只读取，不修改世界时间或区块。
 */
final class DimensionSky {
    private DimensionSky() {}

    private static final int DAY_TICKS = 24000;

    /** 手动选区/真实世界切片：按传入世界与中心群系采样。 */
    static void attachRegion(StructureData data, World world, ResourceLocation id, int cx, int cy, int cz) {
        try {
            Dimension dimension = world.getDimension();
            DimensionType type = dimension.getType();
            String skybox = type == DimensionType.THE_END ? "end" : (type == DimensionType.NETHER || !dimension.hasSkyLight() ? "none" : "overworld");
            int baseSky = 0x78a7ff;
            String biomeId = null;
            Biome biome = null;
            try {
                biome = world.getBiome(new BlockPos(cx, 0, cz));
                if (biome != null) {
                    baseSky = biome.getSkyColorByTemp(biome.getTemperature(new BlockPos(0, 64, 0)));
                    biomeId = biomeId(biome);
                }
            } catch (RuntimeException ignored) {
                // 群系取不到时沿用维度默认天空色
            }
            data.skyProfile = sample(id.toString(), skybox, biomeId, baseSky, new ProviderClock(world, skybox));
        } catch (RuntimeException | LinkageError e) {
            ExporterLog.LOG.debug("维度 {} 天空采样失败，保留默认预览", id, e);
        }
    }

    /** 群系导出没有可信维度来源时按主世界晴天采样。 */
    static void attachBiome(StructureData data, ResourceLocation id, Biome biome) {
        try {
            int baseSky = biome == null ? 0x78a7ff : biome.getSkyColorByTemp(biome.getTemperature(new BlockPos(0, 64, 0)));
            data.skyProfile = sample(id.toString(), "overworld", biomeId(biome), baseSky, new SyntheticClock("overworld"));
        } catch (RuntimeException | LinkageError e) {
            ExporterLog.LOG.debug("群系 {} 天空采样失败", id, e);
        }
    }

    /** 维度导出：仅内置三个维度有稳定特征，其余保持旧预设。 */
    static void attachDimension(StructureData data, ResourceLocation id) {
        if (id == null) return;
        String path = id.getPath();
        String skybox;
        if ("the_nether".equals(path) || "nether".equals(path)) skybox = "none";
        else if ("the_end".equals(path) || "end".equals(path)) skybox = "end";
        else if ("overworld".equals(path)) skybox = "overworld";
        else return;
        try {
            data.skyProfile = sample(id.toString(), skybox, null, "overworld".equals(skybox) ? 0x78a7ff : 0,
                    new SyntheticClock(skybox));
        } catch (RuntimeException | LinkageError e) {
            ExporterLog.LOG.debug("维度 {} 天空采样失败", id, e);
        }
    }

    private static String biomeId(Biome biome) {
        if (biome == null) return null;
        try {
            ResourceLocation key = ForgeRegistries.BIOMES.getKey(biome); return key == null ? null : key.toString();
        } catch (RuntimeException | LinkageError e) {
            return null;
        }
    }

    private static final class ProviderClock implements Clock {
        private final World world;
        private final String skybox;
        ProviderClock(World world, String skybox) { this.world = world; this.skybox = skybox; }
        public float timeOfDay(long dayTime) { return world.getDimension().calculateCelestialAngle(dayTime, 0.0f); }
        public int fog(long dayTime, float tod) { return vecColor(world.getDimension().getFogColor(tod, 0.0f)); }
        public boolean naiveFog() { return false; }
    }

    private static final class SyntheticClock implements Clock {
        private final String skybox;
        SyntheticClock(String skybox) { this.skybox = skybox; }
        public float timeOfDay(long dayTime) {
            if (!"overworld".equals(skybox)) return 0.5f;
            double d0 = frac(dayTime / (double) DAY_TICKS - 0.25);
            double d1 = 0.5 - Math.cos(d0 * Math.PI) / 2.0;
            return (float) ((d0 * 2.0 + d1) / 3.0);
        }
        public int fog(long dayTime, float tod) { return -1; }
        public boolean naiveFog() { return true; }
    }

    private interface Clock {
        float timeOfDay(long dayTime);
        int fog(long dayTime, float tod);
        boolean naiveFog();
    }

    private static double frac(double v) {
        return v - Math.floor(v);
    }

    private static com.google.gson.JsonObject sample(String id, String skybox, String biomeId, int baseSky, Clock clock) {
        JsonObject result = new JsonObject();
        boolean fixed = !"overworld".equals(skybox);
        boolean skylight = !"none".equals(skybox);
        result.addProperty("dimension", id);
        if (biomeId != null) result.addProperty("biome", biomeId);
        result.addProperty("skybox", skybox);
        result.addProperty("skylight", skylight);
        result.addProperty("ceiling", "none".equals(skybox));
        result.addProperty("fastLava", "none".equals(skybox));
        result.addProperty("periodTicks", fixed ? 0 : DAY_TICKS);
        int defaultFog = "overworld".equals(skybox) ? 0xc0d8ff : ("end".equals(skybox) ? 0x181318 : 0x330808);
        JsonArray frames = new JsonArray();
        int count = fixed ? 1 : 48;
        for (int i = 0; i < count; i++) {
            long dayTime = fixed ? 0L : (long) DAY_TICKS * i / count;
            float tod = clock.timeOfDay(dayTime);
            float wave = (float) Math.cos(tod * Math.PI * 2.0);
            float skyFactor = clamp(wave * 2.0f + 0.5f, 0.0f, 1.0f);
            float sun = wrapDegrees(tod * 360.0f);
            float moon = sun + 180.0f;
            int sky = "none".equals(skybox) ? 0 : scale(baseSky, skyFactor);
            int fog = clock.fog(dayTime, tod);
            if (fog < 0) fog = syntheticFog(defaultFog, skybox, skyFactor);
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

    private static int syntheticFog(int base, String skybox, float skyFactor) {
        if ("overworld".equals(skybox)) {
            float rg = skyFactor * 0.94f + 0.06f;
            float bb = skyFactor * 0.91f + 0.09f;
            return rgb(channel((base >> 16) & 255, rg), channel((base >> 8) & 255, rg), channel(base & 255, bb));
        }
        if ("end".equals(skybox)) return base;
        return base;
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
        return rgb(channel((color >> 16) & 255, factor), channel((color >> 8) & 255, factor), channel(color & 255, factor));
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

    private static int vecColor(net.minecraft.util.math.Vec3d color) {
        if (color == null) return 0;
        return rgb(channel01(color.x), channel01(color.y), channel01(color.z));
    }

    private static int channel01(double value) {
        int c = (int) Math.round(value * 255.0);
        return c < 0 ? 0 : (c > 255 ? 255 : c);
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
