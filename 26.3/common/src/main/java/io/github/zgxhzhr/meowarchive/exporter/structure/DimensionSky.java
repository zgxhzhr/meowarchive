package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.attribute.EnvironmentAttributeSystem;
import net.minecraft.world.clock.ClockInstance;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3fc;

import static net.minecraft.world.attribute.EnvironmentAttributes.*;

/** 在独立时钟上重放维度和群系的晴天属性，不修改存档时间或加载区块。 */
final class DimensionSky {
    private DimensionSky() {}

    static void attach(MinecraftServer server, StructureData data, JsonObject source, Holder<Biome> biome) {
        if (source == null || !source.has("dimension")) return;
        try {
            var id = Identifier.parse(source.get("dimension").getAsString());
            if (id.getNamespace().equals("meowarchive")) return;
            var level = server.getLevel(ResourceKey.create(Registries.DIMENSION, id));
            if (level != null) attach(data, id, level.dimensionType(), biome);
        } catch (RuntimeException | LinkageError e) {
            ExporterLog.LOG.debug("无法解析预览维度 {}", data.id, e);
        }
    }

    static void attach(StructureData data, Identifier id, DimensionType type, Holder<Biome> biome) {
        try {
            if (biome == null && data.tintBiomes != null) {
                var pos = data.tintOrigin.offset(data.sizeX / 2, data.sizeY / 2, data.sizeZ / 2);
                biome = data.tintBiomes.getBiome(pos.getX(), pos.getY(), pos.getZ());
            }
            data.skyProfile = sample(id, type, biome == null ? null : biome.value());
            if (biome != null) biome.unwrapKey().ifPresent(key ->
                    data.skyProfile.addProperty("biome", key.identifier().toString()));
        } catch (RuntimeException | LinkageError e) {
            ExporterLog.LOG.debug("维度 {} 天空采样失败，保留默认预览", id, e);
        }
    }

    private static final class Clock implements ClockInstance {
        long tick;
        public long totalTicks() { return tick; }
        public float partialTick() { return 0; }
        public float rate() { return 1; }
        public boolean isPaused() { return false; }
    }

    static JsonObject sample(Identifier id, DimensionType type, Biome biome) {
        var clock = new Clock();
        var builder = EnvironmentAttributeSystem.builder().addConstantLayer(type.attributes());
        if (biome != null) builder.addConstantLayer(biome.getAttributes());
        int period = 0;
        for (var holder : type.timelines()) {
            var timeline = holder.value();
            builder.addTimelineLayer(holder, ignored -> clock);
            var attrs = timeline.attributes();
            if (attrs.contains(SUN_ANGLE) || (period == 0 && (attrs.contains(SKY_LIGHT_FACTOR)
                    || attrs.contains(SKY_COLOR) || attrs.contains(STAR_ANGLE) || attrs.contains(STAR_BRIGHTNESS) || attrs.contains(MOON_ANGLE)))) {
                period = timeline.periodTicks().orElse(period);
            }
        }
        var env = builder.build();
        var result = new JsonObject();
        boolean fixed = type.hasFixedTime() || period <= 0;
        result.addProperty("dimension", id.toString());
        result.addProperty("skybox", type.skybox().getSerializedName());
        result.addProperty("skylight", type.hasSkyLight());
        result.addProperty("ceiling", type.hasCeiling());
        result.addProperty("ambient", type.ambientLight());
        result.addProperty("fastLava", env.getDimensionValue(FAST_LAVA));
        result.addProperty("periodTicks", fixed ? 0 : period);
        var frames = new JsonArray();
        int count = fixed ? 1 : 48;
        for (int i = 0; i < count; i++) {
            clock.tick = (long) period * i / count;
            env.invalidateTickCache();
            var frame = new JsonObject();
            frame.addProperty("sky", rgb(env.getValue(SKY_COLOR, Vec3.ZERO, null)));
            frame.addProperty("fog", rgb(env.getValue(FOG_COLOR, Vec3.ZERO, null)));
            frame.addProperty("light", rgb(env.getValue(SKY_LIGHT_COLOR, Vec3.ZERO, null)));
            frame.addProperty("factor", env.getValue(SKY_LIGHT_FACTOR, Vec3.ZERO, null));
            frame.addProperty("stars", env.getValue(STAR_BRIGHTNESS, Vec3.ZERO, null));
            frame.addProperty("starAngle", env.getValue(STAR_ANGLE, Vec3.ZERO, null));
            frame.addProperty("sun", env.getValue(SUN_ANGLE, Vec3.ZERO, null));
            frame.addProperty("moon", env.getValue(MOON_ANGLE, Vec3.ZERO, null));
            frames.add(frame);
        }
        result.add("frames", frames);
        return result;
    }

    private static int rgb(Vector3fc v) {
        return (channel(v.x()) << 16) | (channel(v.y()) << 8) | channel(v.z());
    }

    private static int channel(float value) {
        return Math.clamp(Math.round(value * 255), 0, 255);
    }
}
