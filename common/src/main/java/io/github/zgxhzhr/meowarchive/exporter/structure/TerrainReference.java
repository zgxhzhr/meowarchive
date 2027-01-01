package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonElement;
import com.mojang.serialization.JsonOps;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.BiomeTags;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BushBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.SurfaceRules;
import net.minecraft.world.level.levelgen.feature.configurations.SimpleBlockConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
import net.minecraft.world.level.levelgen.feature.stateproviders.BlockStateProvider;

import java.util.ArrayList;
import java.util.List;

/** 最后一级参考图。仅从定义选材，不执行模组的放置回调。 */
final class TerrainReference {
    private TerrainReference() {}

    static StructureData build(Identifier id, NoiseGeneratorSettings settings, Holder<Biome> biome, long seed) {
        var base = settings.defaultBlock();
        if (base.isAir()) return null;
        BlockState surface = base;
        if (biome != null) {
            var rule = SurfaceRules.RuleSource.CODEC.encodeStart(JsonOps.INSTANCE, settings.surfaceRule()).result();
            BlockState matched = rule.map(json -> surfaceBlock(json, biome, false)).orElse(null);
            if (matched != null) surface = matched;
            else if (base.is(Blocks.STONE)) {
                if (biome.is(BiomeTags.IS_BADLANDS)) surface = Blocks.TERRACOTTA.defaultBlockState();
                else if (biome.is(BiomeTags.IS_BEACH) || biome.is(BiomeTags.IS_OCEAN)
                        || biome.value().getBaseTemperature() > 1.5f) surface = Blocks.SAND.defaultBlockState();
                else if (biome.value().getBaseTemperature() < 0.15f) surface = Blocks.SNOW_BLOCK.defaultBlockState();
                else surface = Blocks.GRASS_BLOCK.defaultBlockState();
            }
        }
        var data = new StructureData(id, 32, 24, 32);
        var random = RandomSource.create(seed ^ id.hashCode());
        boolean water = biome != null && (biome.is(BiomeTags.IS_OCEAN) || biome.is(BiomeTags.IS_RIVER));
        int[][] heights = new int[32][32];
        double phase = random.nextDouble() * Math.PI * 2;
        for (int x = 0; x < 32; x++) for (int z = 0; z < 32; z++) {
            int h = 9 + (int) Math.round(2 * Math.sin(phase + x * 0.2) + Math.cos(z * 0.3));
            heights[x][z] = h;
            for (int y = 0; y <= h; y++) put(data, x, y, z, y == h ? surface : base);
            if (water) for (int y = h + 1; y <= 14; y++) put(data, x, y, z, settings.defaultFluid());
        }
        if (biome != null && !water) vegetation(data, biome.value(), random, heights);
        return StructureCapture.compact(data);
    }

    // 只采用明确指向目标群系的分支，跳过基岩、空气及流体。
    private static BlockState surfaceBlock(JsonElement node, Holder<Biome> biome, boolean matched) {
        if (node == null || !node.isJsonObject()) return null;
        var rule = node.getAsJsonObject();
        if (rule.has("if_true")) {
            var test = rule.getAsJsonObject("if_true");
            if (test.has("surface_type") && "ceiling".equals(test.get("surface_type").getAsString())) return null;
            if (test.has("biome_is")) {
                boolean applies = false;
                for (var key : test.getAsJsonArray("biome_is")) {
                    if (biome.unwrapKey().map(k -> k.identifier().toString().equals(key.getAsString())).orElse(false)) {
                        applies = true;
                    }
                }
                if (!applies) return null;
                matched = true;
            }
            return surfaceBlock(rule.get("then_run"), biome, matched);
        }
        if (rule.has("sequence")) {
            for (var child : rule.getAsJsonArray("sequence")) {
                var state = surfaceBlock(child, biome, matched);
                if (state != null) return state;
            }
        }
        if (matched && rule.has("result_state")) {
            return BlockState.CODEC.parse(JsonOps.INSTANCE, rule.get("result_state")).result()
                    .filter(s -> !s.isAir() && !s.is(Blocks.BEDROCK) && s.getFluidState().isEmpty()).orElse(null);
        }
        return null;
    }

    private static void vegetation(StructureData data, Biome biome, RandomSource random, int[][] heights) {
        var steps = biome.getGenerationSettings().features();
        int index = GenerationStep.Decoration.VEGETAL_DECORATION.ordinal();
        if (steps.size() <= index) return;
        List<SimpleBlockConfiguration> plants = new ArrayList<>();
        List<TreeConfiguration> trees = new ArrayList<>();
        for (var placed : steps.get(index)) {
            placed.value().getFeatures().limit(32).forEach(feature -> {
                if (feature.value().config() instanceof SimpleBlockConfiguration plant) plants.add(plant);
                if (feature.value().config() instanceof TreeConfiguration tree) trees.add(tree);
            });
        }
        for (int i = 0; i < 64 && !plants.isEmpty(); i++) {
            int x = random.nextInt(32), z = random.nextInt(32), y = heights[x][z] + 1;
            var state = stateOf(plants.get(random.nextInt(plants.size())).toPlace(), random, new BlockPos(x, y, z));
            if (state != null && state.getBlock() instanceof BushBlock && !(state.getBlock() instanceof DoublePlantBlock)) {
                put(data, x, y, z, state);
            }
        }
        for (int i = 0; i < 3 && !trees.isEmpty(); i++) {
            int x = 5 + i * 10, z = 4 + random.nextInt(24), y = heights[x][z] + 1;
            var tree = trees.get(random.nextInt(trees.size()));
            var pos = new BlockPos(x, y, z);
            for (int j = 0; j < 5; j++) {
                var state = stateOf(tree.trunkProvider, random, pos.above(j));
                if (state != null) put(data, x, y + j, z, state);
            }
            for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) for (int dy = 3; dy <= 5; dy++) {
                if ((dx == 0 && dz == 0 && dy < 5) || dx * dx + dz * dz > (dy == 5 ? 2 : 5)) continue;
                var state = stateOf(tree.foliageProvider, random, pos.offset(dx, dy, dz));
                if (state != null) put(data, x + dx, y + dy, z + dz, state);
            }
        }
    }

    private static BlockState stateOf(BlockStateProvider provider, RandomSource random, BlockPos pos) {
        try {
            return provider.getOptionalState(null, random, pos);
        } catch (RuntimeException failure) {
            return null;
        }
    }

    private static void put(StructureData data, int x, int y, int z, BlockState state) {
        if (state.isAir()) return;
        int entry = data.states.indexOf(state);
        if (entry < 0) {
            entry = data.states.size();
            data.states.add(state);
        }
        int cell = data.index(x, y, z);
        if (data.cell(cell) == -1) data.nonAirCount++;
        data.setCell(cell, entry);
    }
}
