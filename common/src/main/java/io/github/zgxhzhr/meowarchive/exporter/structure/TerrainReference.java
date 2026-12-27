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
import net.minecraft.world.level.levelgen.surfacebuilders.SurfaceBuilderConfiguration;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.function.Supplier;

/**
 * 最后一级参考图。仅从定义选材，不执行模组的放置回调。
 *
 * <p>1.16.5 没有 1.18 的 {@code SurfaceRules}，表层方块取自群系自带的
 * {@link SurfaceBuilderConfiguration#getTopMaterial()}，缺省时按群系 ID 归类兜底。
 * 植被配置在官方映射与 Forge 的 MCP 类名/字段名上不同（如 {@code toPlace} 与
 * {@code stateProvider}、{@code TreeConfiguration} 与 {@code BaseTreeFeatureConfig}），
 * 因此这里通过类名与反射读取，避免同一份源码在两端编译失败。
 */
final class TerrainReference {
    private TerrainReference() {
    }

    static StructureData build(ResourceLocation id, NoiseGeneratorSettings settings, Biome biome, long seed) {
        BlockState base = settings.getDefaultBlock();
        if (base.isAir()) {
            return null;
        }
        BlockState surface = surface(id, settings, biome);
        StructureData data = new StructureData(id, 32, 24, 32);
        Random random = new Random(seed ^ id.hashCode());
        boolean water = isOceanOrRiver(id);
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

    static boolean isOceanOrRiver(ResourceLocation id) {
        if (id == null) {
            return false;
        }
        String path = id.getPath();
        return path.contains("ocean") || path.contains("river");
    }

    private static BlockState surface(ResourceLocation id, NoiseGeneratorSettings settings, Biome biome) {
        BlockState base = settings.getDefaultBlock();
        if (biome != null) {
            try {
                SurfaceBuilderConfiguration config = biome.getGenerationSettings().getSurfaceBuilderConfig();
                if (config != null) {
                    BlockState top = config.getTopMaterial();
                    if (top != null && !top.isAir() && !top.is(Blocks.BEDROCK) && top.getFluidState().isEmpty()) {
                        return top;
                    }
                }
            } catch (RuntimeException ignored) {
                // 个别模组群系没有地表配置，走 ID 归类兜底
            }
        }
        if (!base.is(Blocks.STONE)) {
            return base;
        }
        String path = id == null ? "" : id.getPath();
        if (path.contains("badlands") || path.contains("mesa")) {
            return Blocks.TERRACOTTA.defaultBlockState();
        }
        if (path.contains("beach") || path.contains("shore") || path.contains("desert")
                || isOceanOrRiver(id)) {
            return Blocks.SAND.defaultBlockState();
        }
        if (path.contains("snow") || path.contains("frozen") || path.contains("ice")
                || path.contains("grove")) {
            return Blocks.SNOW_BLOCK.defaultBlockState();
        }
        return Blocks.GRASS_BLOCK.defaultBlockState();
    }

    private static void vegetation(StructureData data, Biome biome, Random random, int[][] heights) {
        List<List<Supplier<ConfiguredFeature<?, ?>>>> steps = biome.getGenerationSettings().features();
        int index = GenerationStep.Decoration.VEGETAL_DECORATION.ordinal();
        if (steps.size() <= index) {
            return;
        }
        final List<Object> plants = new ArrayList<Object>();
        final List<Object> trees = new ArrayList<Object>();
        for (Supplier<ConfiguredFeature<?, ?>> supplier : steps.get(index)) {
            try {
                final ConfiguredFeature<?, ?> configured = supplier.get();
                if (configured == null) {
                    continue;
                }
                configured.getFeatures().limit(32).forEach(feature -> {
                    Object config = feature.config();
                    if (config == null) {
                        return;
                    }
                    String name = config.getClass().getSimpleName();
                    if (name.contains("TreeConfig")) {
                        trees.add(config);
                    } else if (name.contains("SimpleBlock") || name.contains("BlockStateProviding")
                            || name.contains("BlockStateFeature") || name.contains("BlockStateConfig")) {
                        plants.add(config);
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
            Object plant = plants.get(random.nextInt(plants.size()));
            BlockState state = plantState(plant, random, new BlockPos(x, y, z));
            if (state != null && state.getBlock() instanceof BushBlock
                    && !(state.getBlock() instanceof DoublePlantBlock)) {
                put(data, x, y, z, state);
            }
        }
        for (int i = 0; i < 3 && !trees.isEmpty(); i++) {
            int x = 5 + i * 10;
            int z = 4 + random.nextInt(24);
            int y = heights[x][z] + 1;
            Object tree = trees.get(random.nextInt(trees.size()));
            Object trunk = field(tree, "trunkProvider");
            Object leaves = field(tree, "leavesProvider");
            if (leaves == null) {
                leaves = field(tree, "foliageProvider");
            }
            if (trunk == null || leaves == null) {
                continue;
            }
            for (int j = 0; j < 5; j++) {
                put(data, x, y + j, z, providerState(trunk, random, new BlockPos(x, y + j, z)));
            }
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    for (int dy = 3; dy <= 5; dy++) {
                        if ((dx == 0 && dz == 0 && dy < 5) || dx * dx + dz * dz > (dy == 5 ? 2 : 5)) {
                            continue;
                        }
                        put(data, x + dx, y + dy, z + dz,
                                providerState(leaves, random, new BlockPos(x + dx, y + dy, z + dz)));
                    }
                }
            }
        }
    }

    /** 花草配置里的方块来源：官方映射是 toPlace/state，MCP 是 stateProvider。 */
    private static BlockState plantState(Object config, Random random, BlockPos pos) {
        Object direct = field(config, "toPlace");
        if (direct == null) {
            direct = field(config, "stateProvider");
        }
        if (direct == null) {
            direct = field(config, "state");
        }
        if (direct == null) {
            direct = field(config, "provider");
        }
        if (direct instanceof BlockState) {
            return (BlockState) direct;
        }
        return direct == null ? null : providerState(direct, random, pos);
    }

    private static BlockState providerState(Object provider, Random random, BlockPos pos) {
        try {
            Method method = provider.getClass().getMethod("getState", Random.class, BlockPos.class);
            Object value = method.invoke(provider, random, pos);
            return value instanceof BlockState ? (BlockState) value : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Object field(Object target, String name) {
        if (target == null) {
            return null;
        }
        for (Class<?> type = target.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
            try {
                Field field = type.getDeclaredField(name);
                field.setAccessible(true);
                return field.get(target);
            } catch (Throwable ignored) {
                // 换下一个类或字段名
            }
        }
        return null;
    }

    private static void put(StructureData data, int x, int y, int z, BlockState state) {
        if (state == null || state.isAir()) {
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
