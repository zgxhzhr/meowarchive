package io.github.zgxhzhr.meowarchive.exporter.structure;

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
import net.minecraft.world.level.levelgen.feature.SimpleBlockFeature;
import net.minecraft.world.level.levelgen.feature.TreeFeature;
import net.minecraft.world.level.levelgen.feature.stateproviders.BlockStateProvider;
import net.minecraft.world.level.levelgen.material.condition.BiomeCondition;
import net.minecraft.world.level.levelgen.material.condition.MaterialCondition;
import net.minecraft.world.level.levelgen.material.condition.NotCondition;
import net.minecraft.world.level.levelgen.material.condition.StoneDepthCondition;
import net.minecraft.world.level.levelgen.material.rule.BlockRule;
import net.minecraft.world.level.levelgen.material.rule.ConditionRule;
import net.minecraft.world.level.levelgen.material.rule.MaterialRule;
import net.minecraft.world.level.levelgen.material.rule.SequenceRule;
import net.minecraft.world.level.levelgen.placement.CaveSurface;

import java.util.ArrayList;
import java.util.List;

/** 最后一级参考图。仅从定义选材，不执行模组的放置回调。 */
final class TerrainReference {
    private TerrainReference() {}

    static StructureData build(Identifier id, NoiseGeneratorSettings settings, Holder<Biome> biome, long seed) {
        // 26.4 的噪声设置不再带 default_block，深层填料改由材质规则的兜底分支给出；
        // 兜底为空气或无兜底（纯虚空维度）时返回 null，由调用方保留仅定义输出。
        var base = fallbackBlock(settings.materialRule().value());
        if (base == null || base.isAir()) return null;
        BlockState surface = base;
        if (biome != null) {
            // 26.3 起用材质规则（MaterialRule）描述表层；这里只沿与目标群系相关的分支取一个表层方块。
            BlockState matched = surfaceBlock(settings.materialRule().value(), biome, false);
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

    // 材质规则序列里最后的兜底方块（主世界石头、下界下界岩、末地末地石），作为深层填料。
    private static BlockState fallbackBlock(MaterialRule rule) {
        if (rule == null) return null;
        if (rule instanceof MaterialRule.HolderHolder holder) {
            return fallbackBlock(holder.holder().value());
        }
        if (rule instanceof SequenceRule sequence) {
            var children = sequence.sequence();
            for (int i = children.size() - 1; i >= 0; i--) {
                var state = fallbackBlock(children.get(i));
                if (state != null) return state;
            }
            return null;
        }
        if (rule instanceof ConditionRule condition) return fallbackBlock(condition.thenRun());
        if (rule instanceof BlockRule block) return block.resultState();
        return null;
    }

    // 只采用明确指向目标群系的分支，跳过基岩、空气及流体；顺序与条件分支均按原版规则展开。
    private static BlockState surfaceBlock(MaterialRule rule, Holder<Biome> biome, boolean matched) {
        if (rule == null) return null;
        if (rule instanceof MaterialRule.HolderHolder holder) {
            return surfaceBlock(holder.holder().value(), biome, matched);
        }
        if (rule instanceof ConditionRule condition) {
            Boolean applies = condition(condition.ifTrue(), biome);
            if (Boolean.FALSE.equals(applies)) return null;
            return surfaceBlock(condition.thenRun(), biome, matched || Boolean.TRUE.equals(applies));
        }
        if (rule instanceof SequenceRule sequence) {
            for (var child : sequence.sequence()) {
                var state = surfaceBlock(child, biome, matched);
                if (state != null) return state;
            }
            return null;
        }
        if (rule instanceof BlockRule block) {
            if (!matched) return null;
            var state = block.resultState();
            return !state.isAir() && !state.is(Blocks.BEDROCK) && state.getFluidState().isEmpty() ? state : null;
        }
        // 恶地条带与矿脉规则不提供固定表层方块，交给下方按群系标签兜底。
        return null;
    }

    // 只对确定的条件返回真假：群系匹配为真、天花板分支为假；其余条件按“不排除”处理。
    private static Boolean condition(MaterialCondition condition, Holder<Biome> biome) {
        if (condition == null) return null;
        if (condition instanceof MaterialCondition.HolderHolder holder) {
            return condition(holder.holder().value(), biome);
        }
        if (condition instanceof BiomeCondition biomes) {
            return biomes.biomes().contains(biome) ? Boolean.TRUE : Boolean.FALSE;
        }
        if (condition instanceof StoneDepthCondition depth) {
            return depth.surfaceType() == CaveSurface.CEILING ? Boolean.FALSE : null;
        }
        if (condition instanceof NotCondition not) {
            Boolean inner = condition(not.target(), biome);
            return inner == null ? null : !inner;
        }
        return null;
    }

    private static void vegetation(StructureData data, Biome biome, RandomSource random, int[][] heights) {
        var steps = biome.getGenerationSettings().features();
        int index = GenerationStep.Decoration.VEGETAL_DECORATION.ordinal();
        if (steps.size() <= index) return;
        List<BlockStateProvider> plants = new ArrayList<>();
        List<TreeFeature> trees = new ArrayList<>();
        for (var placed : steps.get(index)) {
            placed.value().getFeatures().limit(32).forEach(feature -> {
                var value = feature.value();
                if (value instanceof SimpleBlockFeature plant) plants.add(plant.toPlace().value());
                if (value instanceof TreeFeature tree) trees.add(tree);
            });
        }
        for (int i = 0; i < 64 && !plants.isEmpty(); i++) {
            int x = random.nextInt(32), z = random.nextInt(32), y = heights[x][z] + 1;
            var state = stateOf(plants.get(random.nextInt(plants.size())), random, new BlockPos(x, y, z));
            if (state != null && state.getBlock() instanceof BushBlock && !(state.getBlock() instanceof DoublePlantBlock)) {
                put(data, x, y, z, state);
            }
        }
        for (int i = 0; i < 3 && !trees.isEmpty(); i++) {
            int x = 5 + i * 10, z = 4 + random.nextInt(24), y = heights[x][z] + 1;
            var tree = trees.get(random.nextInt(trees.size()));
            var pos = new BlockPos(x, y, z);
            for (int j = 0; j < 5; j++) {
                var state = stateOf(tree.trunkProvider().value(), random, pos.above(j));
                if (state != null) put(data, x, y + j, z, state);
            }
            for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) for (int dy = 3; dy <= 5; dy++) {
                if ((dx == 0 && dz == 0 && dy < 5) || dx * dx + dz * dz > (dy == 5 ? 2 : 5)) continue;
                var state = stateOf(tree.foliageProvider().value(), random, pos.offset(dx, dy, dz));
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
