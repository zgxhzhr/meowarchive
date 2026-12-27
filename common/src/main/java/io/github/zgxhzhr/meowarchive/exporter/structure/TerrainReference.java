package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BushBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.configurations.SimpleBlockConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;
import net.minecraft.world.level.levelgen.surfacebuilders.SurfaceBuilderConfiguration;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Supplier;

/**
 * 最后一级参考图。仅从定义选材，不执行模组的放置回调。
 *
 * <p>1.17.1 没有 1.18 的 {@code SurfaceRules}，表层方块取自群系自带的
 * {@link SurfaceBuilderConfiguration#getTopMaterial()}，缺省时按生物群系类别兜底。
 */
final class TerrainReference {
    private TerrainReference() {
    }

    static StructureData build(ResourceLocation id, NoiseGeneratorSettings settings, Biome biome, long seed) {
        BlockState base = settings.getDefaultBlock();
        if (base.isAir()) {
            return null;
        }
        BlockState surface = surface(settings, biome);
        StructureData data = new StructureData(id, 32, 24, 32);
        Random random = new Random(seed ^ id.hashCode());
        boolean water = biome != null && (biome.getBiomeCategory() == Biome.BiomeCategory.OCEAN
                || biome.getBiomeCategory() == Biome.BiomeCategory.RIVER);
        int[][] heights = new int[32][32];
        double phase = random.nextDouble() * Math.PI * 2;
        for (int x = 0; x < 32; x++) {
            for (int z = 0; z < 32; z++) {
                int h = 9 + (int) Math.round(2 * Math.sin(phase + x * 0.2) + Math.cos(z * 0.3));
                heights[x][z] = h;
                for (int y = 0; y <= h; y++) {
                    put(data, x, y, z, y == h ? surface : base);
                }
                if (water) {
                    for (int y = h + 1; y <= 14; y++) {
                        put(data, x, y, z, settings.getDefaultFluid());
                    }
                }
            }
        }
        if (biome != null && !water) {
            vegetation(data, biome, random, heights);
        }
        return StructureVolume.compact(data);
    }

    private static BlockState surface(NoiseGeneratorSettings settings, Biome biome) {
        BlockState base = settings.getDefaultBlock();
        if (biome == null) {
            return base;
        }
        try {
            SurfaceBuilderConfiguration config = biome.getGenerationSettings().getSurfaceBuilderConfig();
            if (config != null) {
                BlockState top = config.getTopMaterial();
                if (top != null && !top.isAir() && !top.is(Blocks.BEDROCK) && top.getFluidState().isEmpty()) {
                    return top;
                }
            }
        } catch (RuntimeException ignored) {
            // 个别模组群系没有地表配置，走类别兜底
        }
        if (!base.is(Blocks.STONE)) {
            return base;
        }
        return switch (biome.getBiomeCategory()) {
            case MESA -> Blocks.TERRACOTTA.defaultBlockState();
            case BEACH, OCEAN, RIVER -> Blocks.SAND.defaultBlockState();
            case ICY -> Blocks.SNOW_BLOCK.defaultBlockState();
            case NETHER -> base;
            default -> biome.getBaseTemperature() > 1.5f ? Blocks.SAND.defaultBlockState()
                    : biome.getBaseTemperature() < 0.15f ? Blocks.SNOW_BLOCK.defaultBlockState()
                    : Blocks.GRASS_BLOCK.defaultBlockState();
        };
    }

    private static void vegetation(StructureData data, Biome biome, Random random, int[][] heights) {
        List<List<Supplier<ConfiguredFeature<?, ?>>>> steps = biome.getGenerationSettings().features();
        int index = GenerationStep.Decoration.VEGETAL_DECORATION.ordinal();
        if (steps.size() <= index) {
            return;
        }
        List<SimpleBlockConfiguration> plants = new ArrayList<>();
        List<TreeConfiguration> trees = new ArrayList<>();
        for (Supplier<ConfiguredFeature<?, ?>> supplier : steps.get(index)) {
            try {
                ConfiguredFeature<?, ?> configured = supplier.get();
                if (configured == null) {
                    continue;
                }
                configured.getFeatures().limit(32).forEach(feature -> {
                    if (feature.config() instanceof SimpleBlockConfiguration plant) {
                        plants.add(plant);
                    }
                    if (feature.config() instanceof TreeConfiguration tree) {
                        trees.add(tree);
                    }
                });
            } catch (RuntimeException ignored) {
                // 个别模组地物无法解析时跳过
            }
        }
        for (int i = 0; i < 64 && !plants.isEmpty(); i++) {
            int x = random.nextInt(32);
            int z = random.nextInt(32);
            int y = heights[x][z] + 1;
            BlockState state = plants.get(random.nextInt(plants.size())).toPlace.getState(random, new BlockPos(x, y, z));
            if (state.getBlock() instanceof BushBlock && !(state.getBlock() instanceof DoublePlantBlock)) {
                put(data, x, y, z, state);
            }
        }
        for (int i = 0; i < 3 && !trees.isEmpty(); i++) {
            int x = 5 + i * 10;
            int z = 4 + random.nextInt(24);
            int y = heights[x][z] + 1;
            TreeConfiguration tree = trees.get(random.nextInt(trees.size()));
            BlockPos pos = new BlockPos(x, y, z);
            for (int j = 0; j < 5; j++) {
                put(data, x, y + j, z, tree.trunkProvider.getState(random, pos.above(j)));
            }
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    for (int dy = 3; dy <= 5; dy++) {
                        if ((dx == 0 && dz == 0 && dy < 5) || dx * dx + dz * dz > (dy == 5 ? 2 : 5)) {
                            continue;
                        }
                        put(data, x + dx, y + dy, z + dz,
                                tree.foliageProvider.getState(random, pos.offset(dx, dy, dz)));
                    }
                }
            }
        }
    }

    private static void put(StructureData data, int x, int y, int z, BlockState state) {
        if (state.isAir()) {
            return;
        }
        int entry = data.states.indexOf(state);
        if (entry < 0) {
            entry = data.states.size();
            data.states.add(state);
        }
        int cell = data.index(x, y, z);
        if (data.cells[cell] == -1) {
            data.nonAirCount++;
        }
        data.cells[cell] = entry;
    }
}
