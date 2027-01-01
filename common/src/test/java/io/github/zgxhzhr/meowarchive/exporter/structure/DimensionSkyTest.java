package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.core.registries.Registries;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.dimension.BuiltinDimensionTypes;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class DimensionSkyTest {
    @Test void skyFollowsDimensionClockAndBiome() {
        var access = TestRegistries.vanilla();
        var types = access.lookupOrThrow(Registries.DIMENSION_TYPE);
        var plains = access.lookupOrThrow(Registries.BIOME).getOrThrow(Biomes.PLAINS).value();
        var surface = DimensionSky.sample(Level.OVERWORLD.identifier(), types.getOrThrow(BuiltinDimensionTypes.OVERWORLD).value(), plains);
        assertEquals(24000, surface.get("periodTicks").getAsInt());
        var frames = surface.getAsJsonArray("frames");
        assertEquals(48, frames.size());
        assertNotEquals(frames.get(12).getAsJsonObject().get("sky"), frames.get(36).getAsJsonObject().get("sky"));
        var nether = DimensionSky.sample(Level.NETHER.identifier(), types.getOrThrow(BuiltinDimensionTypes.NETHER).value(), null);
        assertEquals(0, nether.get("periodTicks").getAsInt());
        assertTrue(nether.get("fastLava").getAsBoolean());
        assertEquals(1, nether.getAsJsonArray("frames").size());
        var end = DimensionSky.sample(Level.END.identifier(), types.getOrThrow(BuiltinDimensionTypes.END).value(), null);
        assertEquals("end", end.get("skybox").getAsString());
    }
}
