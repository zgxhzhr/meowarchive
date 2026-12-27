package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.BushBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.GenerationStep;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.feature.AbstractTreeFeature;
import net.minecraft.world.level.levelgen.feature.configurations.DecoratedFeatureConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.RandomPatchConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.SimpleBlockConfiguration;
import net.minecraft.world.level.levelgen.feature.configurations.TreeConfiguration;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * 最后一级参考图：按群系定义选表层方块，并按群系的植被特征放少量植物与树。
 *
 * <p>1.15.2 没有可单独调用的噪声设置与地表规则对象，因此这里不运行原版生成器，
 * 只从群系类别、温度、深度与 {@code getFeaturesForStep(VEGETAL_DECORATION)} 选材合成
 * 一张 32×24×32 的参考切片；结果只用于预览，不代表游戏内真实地形。
 */
final class TerrainReference {
    private static final int SIZE_XZ = 32;
    private static final int SIZE_Y = 24;
    private static final int SEA_LEVEL = 14;

    private TerrainReference() {
    }

    private static final class Profile {
        final BlockState base;
        final BlockState sub;
        final BlockState surface;
        final BlockState fluid;
        final boolean liquid;
        final boolean vegetation;

        Profile(BlockState base, BlockState sub, BlockState surface, BlockState fluid,
                boolean liquid, boolean vegetation) {
            this.base = base;
            this.sub = sub;
            this.surface = surface;
            this.fluid = fluid;
            this.liquid = liquid;
            this.vegetation = vegetation;
        }
    }

    /**
     * 按群系合成参考地形；虚空群系与空群系返回 null。
     *
     * @param id    群系或维度的注册名，用于固定种子与虚空判断
     * @param biome 目标群系；为 null 时只生成中性岩石地形
     */
    static StructureData build(ResourceLocation id, Biome biome, long seed) {
        if (id == null) {
            return null;
        }
        if (new ResourceLocation("minecraft", "the_void").equals(id)) {
            return null;
        }
        Profile profile = profile(biome);
        if (profile == null) {
            return null;
        }
        StructureData data = new StructureData(id, SIZE_XZ, SIZE_Y, SIZE_XZ);
        Random random = new Random(seed ^ id.hashCode());
        int[][] heights = new int[SIZE_XZ][SIZE_XZ];
        double phase = random.nextDouble() * Math.PI * 2;
        for (int x = 0; x < SIZE_XZ; x++) {
            for (int z = 0; z < SIZE_XZ; z++) {
                int h = 9 + (int) Math.round(2 * Math.sin(phase + x * 0.2) + Math.cos(z * 0.3));
                if (h < 2) {
                    h = 2;
                }
                if (h > SIZE_Y - 8) {
                    h = SIZE_Y - 8;
                }
                heights[x][z] = h;
                for (int y = 0; y <= h; y++) {
                    BlockState state = y == h ? profile.surface
                            : (y >= h - 3 ? profile.sub : profile.base);
                    put(data, x, y, z, state);
                }
                if (profile.liquid) {
                    for (int y = h + 1; y <= SEA_LEVEL; y++) {
                        put(data, x, y, z, profile.fluid);
                    }
                }
            }
        }
        if (profile.vegetation && biome != null) {
            vegetation(data, biome, random, heights);
        }
        return data.nonAirCount == 0 ? null : StructureVolume.compact(data);
    }

    private static Profile profile(Biome biome) {
        if (biome == null) {
            return new Profile(Blocks.STONE.defaultBlockState(), Blocks.DIRT.defaultBlockState(),
                    Blocks.GRASS_BLOCK.defaultBlockState(), Blocks.WATER.defaultBlockState(), false, false);
        }
        Biome.BiomeCategory category = biome.getBiomeCategory();
        if (category == Biome.BiomeCategory.NETHER) {
            return new Profile(Blocks.NETHERRACK.defaultBlockState(), Blocks.NETHERRACK.defaultBlockState(),
                    Blocks.NETHERRACK.defaultBlockState(), Blocks.LAVA.defaultBlockState(), true, false);
        }
        if (category == Biome.BiomeCategory.THEEND) {
            return new Profile(Blocks.END_STONE.defaultBlockState(), Blocks.END_STONE.defaultBlockState(),
                    Blocks.END_STONE.defaultBlockState(), Blocks.AIR.defaultBlockState(), false, false);
        }
        BlockState base = Blocks.STONE.defaultBlockState();
        BlockState sub = Blocks.DIRT.defaultBlockState();
        BlockState surface;
        switch (category) {
            case OCEAN:
            case RIVER:
            case BEACH:
            case DESERT:
                surface = Blocks.SAND.defaultBlockState();
                break;
            case MESA:
                surface = Blocks.TERRACOTTA.defaultBlockState();
                break;
            case ICY:
                surface = Blocks.SNOW_BLOCK.defaultBlockState();
                break;
            case MUSHROOM:
                surface = Blocks.MYCELIUM.defaultBlockState();
                break;
            case EXTREME_HILLS:
                surface = Blocks.GRASS_BLOCK.defaultBlockState();
                break;
            default:
                surface = Blocks.GRASS_BLOCK.defaultBlockState();
                break;
        }
        boolean liquid = category == Biome.BiomeCategory.OCEAN || category == Biome.BiomeCategory.RIVER;
        boolean vegetation = !liquid && category != Biome.BiomeCategory.OCEAN
                && category != Biome.BiomeCategory.RIVER && category != Biome.BiomeCategory.BEACH
                && category != Biome.BiomeCategory.DESERT && category != Biome.BiomeCategory.MESA;
        return new Profile(base, sub, surface, Blocks.WATER.defaultBlockState(), liquid, vegetation);
    }

    /** 从群系装饰特征里取可放的植物与树。只处理简单方块、随机斑块与树，不执行放置回调。 */
    private static void vegetation(StructureData data, Biome biome, Random random, int[][] heights) {
        List<BlockState> plants = new ArrayList<>();
        List<TreeConfiguration> trees = new ArrayList<>();
        List<ConfiguredFeature<?, ?>> features;
        try {
            features = biome.getFeaturesForStep(GenerationStep.Decoration.VEGETAL_DECORATION);
        } catch (RuntimeException failure) {
            return;
        }
        if (features == null) {
            return;
        }
        int scanned = 0;
        for (ConfiguredFeature<?, ?> configured : features) {
            if (scanned++ >= 32 || configured == null) {
                break;
            }
            ConfiguredFeature<?, ?> inner = unwrap(configured);
            if (inner == null || inner.feature == null || inner.config == null) {
                continue;
            }
            Object config = inner.config;
            if (config instanceof RandomPatchConfiguration) {
                BlockState state = ((RandomPatchConfiguration) config).stateProvider
                        .getState(random, new BlockPos(0, 0, 0));
                if (state != null && state.getBlock() instanceof BushBlock) {
                    plants.add(state);
                }
            } else if (config instanceof SimpleBlockConfiguration) {
                BlockState state = ((SimpleBlockConfiguration) config).toPlace;
                if (state != null && state.getBlock() instanceof BushBlock) {
                    plants.add(state);
                }
            } else if (inner.feature instanceof AbstractTreeFeature && config instanceof TreeConfiguration) {
                trees.add((TreeConfiguration) config);
            }
        }
        List<int[]> spots = new ArrayList<>();
        for (int x = 0; x < SIZE_XZ; x++) {
            for (int z = 0; z < SIZE_XZ; z++) {
                int y = heights[x][z] + 1;
                if (y < SIZE_Y && data.cells[data.index(x, y, z)] == -1) {
                    spots.add(new int[]{x, y, z});
                }
            }
        }
        if (!spots.isEmpty()) {
            for (int i = 0; i < 64 && !plants.isEmpty(); i++) {
                int[] spot = spots.get(random.nextInt(spots.size()));
                put(data, spot[0], spot[1], spot[2], plants.get(random.nextInt(plants.size())));
            }
        }
        for (int i = 0; i < 3 && !trees.isEmpty(); i++) {
            int x = 5 + i * 10;
            int z = 4 + random.nextInt(24);
            int y = heights[x][z] + 1;
            if (y + 8 >= SIZE_Y) {
                continue;
            }
            TreeConfiguration tree = trees.get(random.nextInt(trees.size()));
            BlockPos pos = new BlockPos(x, y, z);
            int trunk = 4 + random.nextInt(2);
            for (int j = 0; j < trunk; j++) {
                put(data, x, y + j, z, tree.trunkProvider.getState(random, pos.above(j)));
            }
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    for (int dy = 3; dy <= 5; dy++) {
                        if ((dx == 0 && dz == 0 && dy < 5) || dx * dx + dz * dz > (dy == 5 ? 2 : 5)) {
                            continue;
                        }
                        put(data, x + dx, y + dy, z + dz,
                                tree.leavesProvider.getState(random, pos.offset(dx, dy, dz)));
                    }
                }
            }
        }
    }

    /** 逐层剥掉随机斑块/树外层的装饰包装，拿到真正放置的配置特征。 */
    private static ConfiguredFeature<?, ?> unwrap(ConfiguredFeature<?, ?> configured) {
        ConfiguredFeature<?, ?> current = configured;
        for (int i = 0; i < 4 && current != null; i++) {
            if (current.config instanceof DecoratedFeatureConfiguration) {
                ConfiguredFeature<?, ?> next = ((DecoratedFeatureConfiguration) current.config).feature;
                if (next == null || next == current) {
                    break;
                }
                current = next;
            } else {
                break;
            }
        }
        return current;
    }

    private static void put(StructureData data, int x, int y, int z, BlockState state) {
        if (state == null || state.isAir() || x < 0 || x >= SIZE_XZ || y < 0 || y >= SIZE_Y
                || z < 0 || z >= SIZE_XZ) {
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
