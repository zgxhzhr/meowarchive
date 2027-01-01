package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Blocks;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.DimensionType;
import net.minecraft.world.World;
import net.minecraft.world.biome.Biome;
import net.minecraft.world.WorldProvider;
import net.minecraftforge.fml.common.registry.ForgeRegistries;

import java.awt.Color;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 旧版群系/维度采样。1.12.2 没有数据驱动的群系/维度 JSON 与世界生成结构定义，
 * 这里枚举已注册的群系/维度，并按群系表层方块（或维度特征方块）拼出一块合成地形切片，
 * 同时把定义摘要与色卡塞进 meta/colors，预览页左侧照常展示。
 */
public final class WorldCapture {
    private static final int SLICE_X = 16;
    private static final int SLICE_Z = 16;
    private static final int SLICE_Y = 40;

    private WorldCapture() {
    }

    // ------------------------------------------------------------------ 群系

    public static List<ResourceLocation> listBiomes(String namespace) {
        List<ResourceLocation> result = new ArrayList<>();
        for (ResourceLocation key : ForgeRegistries.BIOMES.getKeys()) {
            if (key == null) {
                continue;
            }
            if (namespace == null || namespace.equals(key.getResourceDomain())) {
                result.add(key);
            }
        }
        Collections.sort(result, new Comparator<ResourceLocation>() {
            @Override
            public int compare(ResourceLocation a, ResourceLocation b) {
                return a.toString().compareTo(b.toString());
            }
        });
        return result;
    }

    public static StructureData captureBiome(ResourceLocation id) {
        Biome biome = ForgeRegistries.BIOMES.getValue(id);
        if (biome == null) {
            return null;
        }
        StructureData data = new StructureData(id, SLICE_X, SLICE_Y, SLICE_Z);
        float baseHeight = biome.getBaseHeight();
        float variation = biome.getHeightVariation();
        IBlockState top = biome.topBlock;
        IBlockState filler = biome.fillerBlock;
        if (top == null || top.getBlock() == Blocks.AIR) {
            top = Blocks.GRASS.getDefaultState();
        }
        if (filler == null || filler.getBlock() == Blocks.AIR) {
            filler = Blocks.DIRT.getDefaultState();
        }
        int seaLevel = 8;
        boolean ocean = baseHeight < -0.1F;
        for (int z = 0; z < SLICE_Z; z++) {
            for (int x = 0; x < SLICE_X; x++) {
                double wave = Math.sin((x + biome.getRegistryName().hashCode() % 7 * 3) * 0.55D)
                        + Math.cos((z - biome.getRegistryName().hashCode() % 5 * 2) * 0.5D);
                int height = (int) Math.round(11.0D + baseHeight * 9.0D + variation * 3.0D * wave);
                if (height < 2) {
                    height = 2;
                }
                if (height > SLICE_Y - 2) {
                    height = SLICE_Y - 2;
                }
                for (int y = 0; y < height; y++) {
                    IBlockState state;
                    if (y == height - 1) {
                        state = ocean ? Blocks.GRAVEL.getDefaultState() : top;
                    } else if (y >= height - 4) {
                        state = ocean ? Blocks.GRAVEL.getDefaultState() : filler;
                    } else {
                        state = Blocks.STONE.getDefaultState();
                    }
                    data.set(x, y, z, state);
                }
                if (ocean) {
                    for (int y = height; y < seaLevel; y++) {
                        data.set(x, y, z, Blocks.WATER.getDefaultState());
                    }
                }
            }
        }
        data.colors = biomeColors(biome);
        data.meta = biomeMeta(biome);
        DimensionSky.attachBiome(data, id, biome);
        return StructureCapture.compact(data);
    }

    private static JsonObject biomeColors(Biome biome) {
        JsonObject colors = new JsonObject();
        int grass = biome.getGrassColorAtPos(new net.minecraft.util.math.BlockPos(0, 64, 0));
        int foliage = biome.getFoliageColorAtPos(new net.minecraft.util.math.BlockPos(0, 64, 0));
        colors.addProperty("草", hex(grass));
        colors.addProperty("树叶", hex(foliage));
        colors.addProperty("水", hex(biome.getWaterColor()));
        colors.addProperty("天空", hex(biome.getSkyColorByTemp(biome.getDefaultTemperature())));
        return colors;
    }

    private static JsonObject biomeMeta(Biome biome) {
        JsonObject definition = new JsonObject();
        definition.addProperty("name", biome.getBiomeName());
        definition.addProperty("temperature", biome.getDefaultTemperature());
        definition.addProperty("rainfall", biome.getRainfall());
        definition.addProperty("baseHeight", biome.getBaseHeight());
        definition.addProperty("heightVariation", biome.getHeightVariation());
        definition.addProperty("topBlock", String.valueOf(biome.topBlock));
        definition.addProperty("fillerBlock", String.valueOf(biome.fillerBlock));
        JsonObject meta = new JsonObject();
        meta.add("definition", definition);
        meta.addProperty("来源", "1.12.2 无数据驱动群系定义，切片按群系表层方块合成");
        return meta;
    }

    private static String hex(int rgb) {
        return String.format("#%06X", rgb & 0xFFFFFF);
    }

    // ------------------------------------------------------------------ 维度

    public static List<ResourceLocation> listDimensions(String namespace) {
        List<ResourceLocation> result = new ArrayList<>();
        if (namespace == null || "minecraft".equals(namespace)) {
            result.add(new ResourceLocation("minecraft", "overworld"));
            result.add(new ResourceLocation("minecraft", "the_nether"));
            result.add(new ResourceLocation("minecraft", "the_end"));
        }
        return result;
    }

    public static StructureData captureDimension(ResourceLocation id) {
        if (id == null) {
            return null;
        }
        String path = id.getResourcePath();
        boolean nether = "the_nether".equals(path) || "nether".equals(path);
        boolean end = "the_end".equals(path) || "end".equals(path);
        boolean overworld = "overworld".equals(path);
        if (!nether && !end && !overworld) {
            return null;
        }
        StructureData data = new StructureData(id, SLICE_X, SLICE_Y, SLICE_Z);
        // 当前维度里能直接读到真实地形就采样真实地形
        Minecraft mc = Minecraft.getMinecraft();
        boolean sampled = false;
        if (mc.world != null && matchesCurrentDimension(mc, path)) {
            int px = (int) Math.floor(mc.player == null ? 0 : mc.player.posX) - SLICE_X / 2;
            int pz = (int) Math.floor(mc.player == null ? 0 : mc.player.posZ) - SLICE_Z / 2;
            int py = (int) Math.floor(mc.player == null ? 64 : mc.player.posY) - SLICE_Y / 2;
            if (py < 0) {
                py = 0;
            }
            StructureData region = StructureCapture.captureRegion(mc.world, id,
                    new net.minecraft.util.math.BlockPos(px, py, pz), SLICE_X, SLICE_Y, SLICE_Z);
            if (region.nonAirCount > 0) {
                region.meta = dimensionMeta(id, path);
                region.colors = dimensionColors(mc.world, path);
                data = StructureCapture.compact(region);
                sampled = true;
            }
        }
        if (!sampled) {
            fillSynthetic(data, nether, end);
            data.meta = dimensionMeta(id, path);
            data.colors = syntheticDimensionColors(path);
            data.terrainMissing = false;
        }
        if (data.skyProfile == null) DimensionSky.attachDimension(data, id);
        return data;
    }

    private static boolean matchesCurrentDimension(Minecraft mc, String path) {
        if (mc.world == null || mc.world.provider == null) {
            return false;
        }
        int dim = mc.world.provider.getDimension();
        if ("overworld".equals(path)) {
            return dim == 0;
        }
        if ("the_nether".equals(path) || "nether".equals(path)) {
            return dim == -1;
        }
        if ("the_end".equals(path) || "end".equals(path)) {
            return dim == 1;
        }
        return false;
    }

    private static void fillSynthetic(StructureData data, boolean nether, boolean end) {
        for (int z = 0; z < SLICE_Z; z++) {
            for (int x = 0; x < SLICE_X; x++) {
                double wave = Math.sin((x + 1) * 0.5D) + Math.cos((z + 2) * 0.45D);
                int height = (int) Math.round(10.0D + 2.0D * wave);
                if (height < 4) {
                    height = 4;
                }
                for (int y = 0; y < height; y++) {
                    IBlockState state;
                    if (nether) {
                        state = y == 0 ? Blocks.LAVA.getDefaultState() : Blocks.NETHERRACK.getDefaultState();
                    } else if (end) {
                        state = Blocks.END_STONE.getDefaultState();
                    } else if (y == height - 1) {
                        state = Blocks.GRASS.getDefaultState();
                    } else if (y >= height - 4) {
                        state = Blocks.DIRT.getDefaultState();
                    } else {
                        state = Blocks.STONE.getDefaultState();
                    }
                    data.set(x, y, z, state);
                }
                if (nether) {
                    // 下界顶棚
                    for (int y = SLICE_Y - 3; y < SLICE_Y; y++) {
                        data.set(x, y, z, Blocks.NETHERRACK.getDefaultState());
                    }
                }
            }
        }
    }

    private static JsonObject dimensionMeta(ResourceLocation id, String path) {
        JsonObject definition = new JsonObject();
        definition.addProperty("name", path);
        definition.addProperty("dimension", dimensionId(path));
        definition.addProperty("provider", providerClass(path));
        JsonObject dimensionType = new JsonObject();
        dimensionType.addProperty("name", "minecraft:" + path);
        dimensionType.addProperty("id", dimensionId(path));
        dimensionType.addProperty("hasSkyLight", !("the_nether".equals(path) || "nether".equals(path)));
        dimensionType.addProperty("natural", !("the_end".equals(path) || "end".equals(path)));
        JsonObject meta = new JsonObject();
        meta.add("definition", definition);
        meta.add("dimensionType", dimensionType);
        meta.addProperty("来源", "1.12.2 无数据驱动维度定义，切片优先采样当前维度真实地形，其余按维度特征合成");
        return meta;
    }

    private static int dimensionId(String path) {
        if ("overworld".equals(path)) {
            return 0;
        }
        if ("the_nether".equals(path) || "nether".equals(path)) {
            return -1;
        }
        if ("the_end".equals(path) || "end".equals(path)) {
            return 1;
        }
        return 0;
    }

    private static String providerClass(String path) {
        try {
            DimensionType type;
            if ("overworld".equals(path)) {
                type = DimensionType.OVERWORLD;
            } else if ("the_nether".equals(path) || "nether".equals(path)) {
                type = DimensionType.NETHER;
            } else {
                type = DimensionType.THE_END;
            }
            WorldProvider provider = type.createDimension();
            return provider == null ? "" : provider.getClass().getName();
        } catch (Throwable t) {
            return "";
        }
    }

    private static JsonObject dimensionColors(World world, String path) {
        JsonObject colors = new JsonObject();
        net.minecraft.entity.Entity viewer = Minecraft.getMinecraft().player;
        if (viewer != null) {
            colors.addProperty("天空", hexVec(world.getSkyColor(viewer, 1.0F)));
        }
        colors.addProperty("水", hex(0x3F76E4));
        colors.addProperty("雾", hexVec(world.getFogColor(1.0F)));
        return colors;
    }

    private static String hexVec(net.minecraft.util.math.Vec3d color) {
        if (color == null) {
            return "#000000";
        }
        int r = (int) Math.round(Math.max(0.0, Math.min(1.0, color.x)) * 255.0);
        int g = (int) Math.round(Math.max(0.0, Math.min(1.0, color.y)) * 255.0);
        int b = (int) Math.round(Math.max(0.0, Math.min(1.0, color.z)) * 255.0);
        return hex((r << 16) | (g << 8) | b);
    }

    private static JsonObject syntheticDimensionColors(String path) {
        JsonObject colors = new JsonObject();
        if ("the_nether".equals(path) || "nether".equals(path)) {
            colors.addProperty("雾", "#330808");
            colors.addProperty("岩浆", "#FF6A00");
        } else if ("the_end".equals(path) || "end".equals(path)) {
            colors.addProperty("天空", "#0B080C");
            colors.addProperty("雾", "#0B080C");
        } else {
            colors.addProperty("天空", "#78A7FF");
            colors.addProperty("水", "#3F76E4");
            colors.addProperty("草", "#7CBD6B");
        }
        return colors;
    }
}
