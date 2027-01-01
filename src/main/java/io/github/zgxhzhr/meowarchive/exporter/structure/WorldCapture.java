package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import net.minecraft.block.Block;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.init.Blocks;
import net.minecraft.util.BlockPos;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.Vec3;
import net.minecraft.world.World;
import net.minecraft.world.biome.BiomeGenBase;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 旧版群系/维度采样。1.8.9 没有数据驱动的群系/维度 JSON 定义，
 * 这里枚举已注册的群系与维度，按群系表层方块（或维度特征方块）拼出一块合成切片，
 * 并附上定义摘要与色卡；当前所在维度优先采样真实地形。
 */
public final class WorldCapture {
    private static final int SLICE_X = 16;
    private static final int SLICE_Z = 16;
    private static final int SLICE_Y = 24;

    private WorldCapture() {
    }

    // ------------------------------------------------------------------ 群系

    public static List<ResourceLocation> listBiomes(String namespace) {
        List<ResourceLocation> result = new ArrayList<>();
        if (namespace != null && !"minecraft".equals(namespace)) {
            // 1.8.9 的群系没有命名空间，统一归到 minecraft
            return result;
        }
        for (BiomeGenBase biome : BiomeGenBase.getBiomeGenArray()) {
            if (biome == null || biome.biomeName == null) {
                continue;
            }
            result.add(new ResourceLocation("minecraft", biomePath(biome)));
        }
        Collections.sort(result, new Comparator<ResourceLocation>() {
            @Override
            public int compare(ResourceLocation a, ResourceLocation b) {
                return a.toString().compareTo(b.toString());
            }
        });
        return result;
    }

    private static String biomePath(BiomeGenBase biome) {
        return biome.biomeName.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_]+", "_");
    }

    public static StructureData captureBiome(ResourceLocation id) {
        if (id == null) {
            return null;
        }
        BiomeGenBase biome = null;
        for (BiomeGenBase candidate : BiomeGenBase.getBiomeGenArray()) {
            if (candidate != null && candidate.biomeName != null
                    && biomePath(candidate).equals(id.getResourcePath())) {
                biome = candidate;
                break;
            }
        }
        if (biome == null) {
            return null;
        }
        StructureData data = new StructureData(id, SLICE_X, SLICE_Y, SLICE_Z);
        float baseHeight = biome.minHeight;
        IBlockState top = biome.topBlock;
        IBlockState filler = biome.fillerBlock;
        if (top == null || top.getBlock() == Blocks.air) {
            top = Blocks.grass.getDefaultState();
        }
        if (filler == null || filler.getBlock() == Blocks.air) {
            filler = Blocks.dirt.getDefaultState();
        }
        int seaLevel = 8;
        boolean ocean = baseHeight < -0.1F;
        for (int z = 0; z < SLICE_Z; z++) {
            for (int x = 0; x < SLICE_X; x++) {
                double wave = Math.sin((x + biome.biomeName.hashCode() % 7 * 3) * 0.55D)
                        + Math.cos((z - biome.biomeName.hashCode() % 5 * 2) * 0.5D);
                int height = (int) Math.round(11.0D + baseHeight * 9.0D + 0.1D * 3.0D * wave);
                if (height < 2) {
                    height = 2;
                }
                if (height > SLICE_Y - 2) {
                    height = SLICE_Y - 2;
                }
                for (int y = 0; y < height; y++) {
                    if (y == height - 1) {
                        data.set(x, y, z, ocean ? Blocks.gravel.getDefaultState() : top);
                    } else if (y >= height - 4) {
                        data.set(x, y, z, ocean ? Blocks.gravel.getDefaultState() : filler);
                    } else {
                        data.set(x, y, z, Blocks.stone.getDefaultState());
                    }
                }
                if (ocean) {
                    for (int y = height; y < seaLevel; y++) {
                        data.set(x, y, z, Blocks.water.getDefaultState());
                    }
                }
            }
        }
        data.colors = biomeColors(biome);
        data.meta = biomeMeta(biome, top, filler);
        DimensionSky.attachBiome(data, id, biome);
        return StructureCapture.compact(data);
    }

    private static JsonObject biomeColors(BiomeGenBase biome) {
        JsonObject colors = new JsonObject();
        BlockPos sample = new BlockPos(0, 64, 0);
        colors.addProperty("草", hex(biome.getGrassColorAtPos(sample)));
        colors.addProperty("树叶", hex(biome.getFoliageColorAtPos(sample)));
        colors.addProperty("水", hex(biome.getWaterColorMultiplier()));
        colors.addProperty("天空", hex(biome.getSkyColorByTemp(biome.temperature)));
        return colors;
    }

    private static JsonObject biomeMeta(BiomeGenBase biome, IBlockState top, IBlockState filler) {
        JsonObject definition = new JsonObject();
        definition.addProperty("name", biome.biomeName);
        definition.addProperty("temperature", biome.temperature);
        definition.addProperty("rainfall", biome.rainfall);
        definition.addProperty("baseHeight", biome.minHeight);
        definition.addProperty("heightVariation", biome.maxHeight);
        definition.addProperty("topBlock", String.valueOf(Block.blockRegistry.getNameForObject(
                top == null ? null : top.getBlock())));
        definition.addProperty("fillerBlock", String.valueOf(Block.blockRegistry.getNameForObject(
                filler == null ? null : filler.getBlock())));
        JsonObject meta = new JsonObject();
        meta.add("definition", definition);
        meta.addProperty("来源", "1.8.9 无数据驱动群系定义，切片按群系表层方块合成");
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
        Minecraft mc = Minecraft.getMinecraft();
        boolean sampled = false;
        if (mc.theWorld != null && matchesCurrentDimension(mc, path)) {
            int px = (int) Math.floor(mc.thePlayer == null ? 0 : mc.thePlayer.posX) - SLICE_X / 2;
            int pz = (int) Math.floor(mc.thePlayer == null ? 0 : mc.thePlayer.posZ) - SLICE_Z / 2;
            int py = (int) Math.floor(mc.thePlayer == null ? 64 : mc.thePlayer.posY) - SLICE_Y / 2;
            if (py < 0) {
                py = 0;
            }
            StructureData region = StructureCapture.captureRegion(mc.theWorld, id,
                    px, py, pz, SLICE_X, SLICE_Y, SLICE_Z, false);
            if (region.nonAirCount > 0) {
                region.meta = dimensionMeta(id, path);
                region.colors = dimensionColors(mc.theWorld, path);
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
        if (mc.theWorld == null || mc.theWorld.provider == null) {
            return false;
        }
        int dim = mc.theWorld.provider.getDimensionId();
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
                    if (nether) {
                        data.set(x, y, z, y == 0 ? Blocks.lava.getDefaultState()
                                : Blocks.netherrack.getDefaultState());
                    } else if (end) {
                        data.set(x, y, z, Blocks.end_stone.getDefaultState());
                    } else if (y == height - 1) {
                        data.set(x, y, z, Blocks.grass.getDefaultState());
                    } else if (y >= height - 4) {
                        data.set(x, y, z, Blocks.dirt.getDefaultState());
                    } else {
                        data.set(x, y, z, Blocks.stone.getDefaultState());
                    }
                }
                if (nether) {
                    for (int y = SLICE_Y - 3; y < SLICE_Y; y++) {
                        data.set(x, y, z, Blocks.netherrack.getDefaultState());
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
        meta.addProperty("来源", "1.8.9 无数据驱动维度定义，切片优先采样当前维度真实地形，其余按维度特征合成");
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
        if ("overworld".equals(path)) {
            return "net.minecraft.world.WorldProviderSurface";
        }
        if ("the_nether".equals(path) || "nether".equals(path)) {
            return "net.minecraft.world.WorldProviderHell";
        }
        return "net.minecraft.world.WorldProviderEnd";
    }

    private static JsonObject dimensionColors(World world, String path) {
        JsonObject colors = new JsonObject();
        try {
            net.minecraft.entity.Entity viewer = Minecraft.getMinecraft().thePlayer;
            if (viewer != null) {
                colors.addProperty("天空", hexVec(world.getSkyColor(viewer, 1.0F)));
            }
            colors.addProperty("水", hex(0x3F76E4));
            colors.addProperty("雾", hexVec(world.getFogColor(1.0F)));
        } catch (Throwable ignored) {
            return syntheticDimensionColors(path);
        }
        return colors;
    }

    private static String hexVec(Vec3 color) {
        if (color == null) {
            return "#000000";
        }
        int r = (int) Math.round(Math.max(0.0, Math.min(1.0, color.xCoord)) * 255.0);
        int g = (int) Math.round(Math.max(0.0, Math.min(1.0, color.yCoord)) * 255.0);
        int b = (int) Math.round(Math.max(0.0, Math.min(1.0, color.zCoord)) * 255.0);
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
