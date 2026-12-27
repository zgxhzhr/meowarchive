package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BlockModelShapes;
import net.minecraft.client.renderer.BlockRendererDispatcher;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.resources.model.IBakedModel;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.BlockPos;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidRegistry;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 把 StructureData 烘焙成预览页可用的 JSON 数据（方块状态四边形 + 图集 + 方块实体/实体信息）。
 * 1.8.9 使用烘焙模型（IBakedModel）的通用/逐面四边形作为预览几何，四边形 UV 从图集坐标换算为
 * 对应贴图内的局部 0..1 坐标；没有烘焙四边形的方块（流体等）退化为贴图立方体；
 * 方块实体与实体信息只输出 JSON，不做顶点级几何录制。
 */
public final class StructureModelBuilder {
    /** 方向光照系数：索引顺序同 EnumFacing.getIndex()（0=DOWN, 1=UP, 2=NORTH, 3=SOUTH, 4=WEST, 5=EAST）。 */
    private static final float[] SHADE = {0.68F, 1.0F, 0.74F, 0.58F, 0.86F, 0.86F};

    public static final class Result {
        public final JsonObject json;
        public final BufferedImage atlas;

        Result(JsonObject json, BufferedImage atlas) {
            this.json = json;
            this.atlas = atlas;
        }
    }

    private static final class Quad {
        final float[] xyz = new float[12];
        final float[] uv = new float[8];
        float r = 1.0F;
        float g = 1.0F;
        float b = 1.0F;
        int sprite;
    }

    static final class Sprite {
        final BufferedImage image;
        int x;
        int y;
        int w;
        int h;
        boolean blended;
        boolean semiTransparent;

        Sprite(BufferedImage image) {
            this.image = image;
            this.w = image.getWidth();
            this.h = image.getHeight();
            int partial = 0;
            int visible = 0;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int alpha = (image.getRGB(x, y) >>> 24) & 0xFF;
                    if (alpha > 0) {
                        visible++;
                        if (alpha < 250) {
                            partial++;
                        }
                    }
                }
            }
            this.semiTransparent = partial > 0;
            this.blended = partial > 0 && partial < visible;
        }
    }

    static final class Atlas {
        final List<Sprite> sprites = new ArrayList<>();
        final Map<String, Integer> indices = new HashMap<>();
        int failed;

        int indexOf(String key, BufferedImage image) {
            if (key == null || image == null) {
                failed++;
                return -1;
            }
            Integer existing = indices.get(key);
            if (existing != null) {
                return existing;
            }
            Sprite sprite = new Sprite(image);
            int id = sprites.size();
            sprites.add(sprite);
            indices.put(key, id);
            return id;
        }

        /** 实体贴片：每张单独占一个格子，不按名字去重。 */
        int add(BufferedImage image) {
            if (image == null) {
                return -1;
            }
            Sprite sprite = new Sprite(image);
            int id = sprites.size();
            sprites.add(sprite);
            return id;
        }
    }

    private StructureModelBuilder() {
    }

    /** 不依赖世界上下文的烘焙入口（结构模板）。 */
    public static Result build(StructureData data) {
        return build(data, 0, 0, 0, false);
    }

    /**
     * @param originX 结构世界原点，用于取生物群系染色
     */
    public static Result build(StructureData data, int originX, int originY, int originZ) {
        return build(data, originX, originY, originZ, true);
    }

    private static Result build(StructureData data, int originX, int originY, int originZ,
                                boolean hasWorldOrigin) {
        try {
            return buildInternal(data, originX, originY, originZ, hasWorldOrigin);
        } catch (Throwable t) {
            ExporterLog.LOG.warn("结构 {} 模型烘焙失败：{}", data.id, t.toString());
            JsonObject root = new JsonObject();
            root.addProperty("id", data.id.toString());
            JsonArray size = new JsonArray();
            size.add(new JsonPrimitive(data.sizeX));
            size.add(new JsonPrimitive(data.sizeY));
            size.add(new JsonPrimitive(data.sizeZ));
            root.add("size", size);
            root.add("states", new JsonArray());
            root.add("blocks", new JsonArray());
            BufferedImage blank = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
            JsonObject atlas = new JsonObject();
            atlas.addProperty("w", 16);
            atlas.addProperty("h", 16);
            root.add("atlas", atlas);
            root.add("blockEntities", new JsonObject());
            root.add("entities", new JsonArray());
            return new Result(root, blank);
        }
    }

    @SuppressWarnings("unchecked")
    private static Result buildInternal(StructureData data, int originX, int originY, int originZ,
                                        boolean hasWorldOrigin) {
        Minecraft mc = Minecraft.getMinecraft();
        BlockModelShapes shapes = null;
        TextureMap textureMap = null;
        Map<String, TextureAtlasSprite> uploaded = null;
        if (mc != null) {
            try {
                BlockRendererDispatcher dispatcher = mc.getBlockRendererDispatcher();
                if (dispatcher != null) {
                    shapes = dispatcher.getBlockModelShapes();
                }
            } catch (Throwable ignored) {
                shapes = null;
            }
            try {
                textureMap = mc.getTextureMapBlocks();
                uploaded = uploadedSprites(textureMap);
            } catch (Throwable ignored) {
                textureMap = null;
            }
        }
        Atlas atlas = new Atlas();
        List<List<Quad>> stateQuads = new ArrayList<>();
        JsonArray statesJson = new JsonArray();
        for (int si = 0; si < data.states.size(); si++) {
            IBlockState state = data.states.get(si);
            List<Quad> quads = new ArrayList<>();
            try {
                appendBlockQuads(quads, state, atlas, mc, shapes, textureMap, uploaded,
                        originX, originY, originZ, hasWorldOrigin);
            } catch (Throwable t) {
                ExporterLog.LOG.warn("结构方块模型烘焙失败 {}：{}", state, t.toString());
            }
            if (quads.isEmpty()) {
                TextureAtlasSprite missing = missingSprite(mc);
                int sprite = atlas.indexOf("missing", spriteImage(missing));
                if (sprite < 0) {
                    sprite = atlas.indexOf("synthetic-missing", checkerImage());
                }
                for (int side = 0; side < 6 && sprite >= 0; side++) {
                    Quad quad = new Quad();
                    quad.sprite = sprite;
                    quad.r = SHADE[side];
                    quad.g = SHADE[side];
                    quad.b = SHADE[side];
                    appendCubeFace(quad, side);
                    quads.add(quad);
                }
            }
            stateQuads.add(quads);
            JsonObject stateJson = new JsonObject();
            stateJson.addProperty("id", String.valueOf(state));
            boolean translucent = false;
            for (Quad quad : quads) {
                Sprite sprite = atlas.sprites.get(quad.sprite);
                if (sprite != null && sprite.semiTransparent) {
                    translucent = true;
                    break;
                }
            }
            stateJson.addProperty("translucent", translucent);
            statesJson.add(stateJson);
        }

        // 实体贴片必须在图集打包前加入，打包后才知道每个贴片的 UV。
        StructureEntityPreview.Capture entityPreview = StructureEntityPreview.capture(
                data, originX, originY, originZ, hasWorldOrigin, atlas);
        int[] outHeight = new int[1];
        BufferedImage atlasImage = packAtlas(atlas.sprites, outHeight);
        ExporterLog.LOG.info("结构 {}：{} 个状态，{} 张贴图，图集 {}x{}{}", data.id,
                data.states.size(), atlas.sprites.size(), atlasImage.getWidth(),
                atlasImage.getHeight(),
                atlas.failed > 0 ? "，读取失败 " + atlas.failed + " 张" : "");
        for (int i = 0; i < stateQuads.size(); i++) {
            JsonArray quadsJson = new JsonArray();
            for (Quad quad : stateQuads.get(i)) {
                Sprite sprite = atlas.sprites.get(quad.sprite);
                if (sprite == null) {
                    continue;
                }
                for (int v = 0; v < 4; v++) {
                    quadsJson.add(new JsonPrimitive(round(quad.xyz[v * 3])));
                    quadsJson.add(new JsonPrimitive(round(quad.xyz[v * 3 + 1])));
                    quadsJson.add(new JsonPrimitive(round(quad.xyz[v * 3 + 2])));
                    quadsJson.add(new JsonPrimitive(atlasUv(sprite.x, sprite.w, quad.uv[v * 2], atlasImage.getWidth())));
                    quadsJson.add(new JsonPrimitive(atlasUv(sprite.y, sprite.h, quad.uv[v * 2 + 1], atlasImage.getHeight())));
                }
                quadsJson.add(new JsonPrimitive(round(quad.r)));
                quadsJson.add(new JsonPrimitive(round(quad.g)));
                quadsJson.add(new JsonPrimitive(round(quad.b)));
            }
            statesJson.get(i).getAsJsonObject().add("q", quadsJson);
        }

        // 多格方块可能在每格返回同一份完整模型：只给确认是副本的格子打隐藏标记，
        // 保留原始状态、方块实体、拾取与碰撞，前端不再重复铺状态模型。
        Set<Integer> hiddenCells = new HashSet<>();
        new StructureParts(statesJson).hideCopies(data, hiddenCells);
        JsonArray blocksJson = new JsonArray();
        for (int y = 0; y < data.sizeY; y++) {
            for (int z = 0; z < data.sizeZ; z++) {
                for (int x = 0; x < data.sizeX; x++) {
                    int cell = data.index(x, y, z);
                    int state = data.cells[cell];
                    if (state < 0) {
                        continue;
                    }
                    JsonArray block = new JsonArray();
                    block.add(new JsonPrimitive(x));
                    block.add(new JsonPrimitive(y));
                    block.add(new JsonPrimitive(z));
                    block.add(new JsonPrimitive(state));
                    if (hiddenCells.contains(cell)) {
                        block.add(new JsonPrimitive(1));
                    }
                    blocksJson.add(block);
                }
            }
        }

        JsonObject root = new JsonObject();
        root.addProperty("id", data.id.toString());
        JsonArray size = new JsonArray();
        size.add(new JsonPrimitive(data.sizeX));
        size.add(new JsonPrimitive(data.sizeY));
        size.add(new JsonPrimitive(data.sizeZ));
        root.add("size", size);
        JsonObject atlasJson = new JsonObject();
        atlasJson.addProperty("w", atlasImage.getWidth());
        atlasJson.addProperty("h", atlasImage.getHeight());
        root.add("atlas", atlasJson);
        root.add("states", statesJson);
        root.add("blocks", blocksJson);

        JsonObject blockEntities = new JsonObject();
        for (Map.Entry<Integer, NBTTagCompound> entry : data.blockEntities.entrySet()) {
            int cell = entry.getKey();
            int x = cell % data.sizeX;
            int z = (cell / data.sizeX) % data.sizeZ;
            int y = cell / (data.sizeX * data.sizeZ);
            blockEntities.addProperty(x + "," + y + "," + z, entry.getValue().toString());
        }
        root.add("blockEntities", blockEntities);

        JsonArray entities = new JsonArray();
        for (StructureData.EntitySnap snap : data.entities) {
            JsonObject entity = new JsonObject();
            entity.addProperty("type", snap.type.toString());
            JsonArray pos = new JsonArray();
            pos.add(new JsonPrimitive(round((float) snap.x)));
            pos.add(new JsonPrimitive(round((float) snap.y)));
            pos.add(new JsonPrimitive(round((float) snap.z)));
            entity.add("pos", pos);
            entity.addProperty("nbt", snap.nbt);
            entity.add("box", entityPreview.boxOf(snap));
            entities.add(entity);
        }
        root.add("entities", entities);
        JsonArray entitySprites = entityPreview.spritesJson(atlas,
                atlasImage.getWidth(), atlasImage.getHeight());
        if (entitySprites.size() > 0) {
            root.add("entitySprites", entitySprites);
        }
        if (data.meta != null) {
            root.add("meta", data.meta);
        }
        if (data.colors != null) {
            root.add("colors", data.colors);
        }
        if (data.terrainMissing) {
            root.addProperty("terrainMissing", true);
        }
        return new Result(root, atlasImage);
    }

    /** 用 1.8.9 烘焙模型的通用/逐面四边形拼出预览几何；没有四边形时退化为贴图立方体。 */
    private static void appendBlockQuads(List<Quad> out, IBlockState state, Atlas atlas,
                                         Minecraft mc, BlockModelShapes shapes,
                                         TextureMap textureMap,
                                         Map<String, TextureAtlasSprite> uploaded,
                                         int originX, int originY, int originZ,
                                         boolean hasWorldOrigin) {
        if (state == null) {
            return;
        }
        Block block = state.getBlock();
        if (block == null || block == Blocks.air || shapes == null) {
            return;
        }
        IBakedModel model = null;
        try {
            model = shapes.getModelForState(state);
        } catch (Throwable ignored) {
            model = null;
        }
        if (model == null) {
            return;
        }
        TextureAtlasSprite fallback = null;
        try {
            fallback = shapes.getTexture(state);
        } catch (Throwable ignored) {
            fallback = null;
        }
        if (fallback == null) {
            try {
                fallback = model.getParticleTexture();
            } catch (Throwable ignored) {
                fallback = null;
            }
        }
        try {
            appendBaked(out, model.getGeneralQuads(), state, atlas, mc, fallback, uploaded,
                    originX, originY, originZ, hasWorldOrigin);
        } catch (Throwable ignored) {
            // 单个模型失败不影响其余面
        }
        for (EnumFacing face : EnumFacing.values()) {
            try {
                appendBaked(out, model.getFaceQuads(face), state, atlas, mc, fallback, uploaded,
                        originX, originY, originZ, hasWorldOrigin);
            } catch (Throwable ignored) {
                // 忽略单个面的失败
            }
        }
        if (!out.isEmpty()) {
            return;
        }
        // 无烘焙四边形（流体等）：优先使用流体静置贴图，其次模型粒子贴图
        TextureAtlasSprite cubeSprite = fluidSprite(block, textureMap);
        if (cubeSprite == null) {
            cubeSprite = fallback;
        }
        if (cubeSprite == null) {
            return;
        }
        int sprite = atlas.indexOf(spriteName(cubeSprite), spriteImage(cubeSprite));
        if (sprite < 0) {
            return;
        }
        int color = blockColor(state, mc, originX, originY, originZ, hasWorldOrigin, 0);
        float tr = 1.0F;
        float tg = 1.0F;
        float tb = 1.0F;
        if (color != -1 && color != 0xFFFFFF && color != 0xFFFFFFFF) {
            tr = ((color >> 16) & 0xFF) / 255.0F;
            tg = ((color >> 8) & 0xFF) / 255.0F;
            tb = (color & 0xFF) / 255.0F;
        }
        for (int side = 0; side < 6; side++) {
            Quad quad = new Quad();
            quad.sprite = sprite;
            float shade = SHADE[side];
            quad.r = tr * shade;
            quad.g = tg * shade;
            quad.b = tb * shade;
            appendCubeFace(quad, side);
            out.add(quad);
        }
    }

    private static void appendBaked(List<Quad> out, List<BakedQuad> bakedQuads, IBlockState state,
                                    Atlas atlas, Minecraft mc, TextureAtlasSprite fallback,
                                    Map<String, TextureAtlasSprite> uploaded,
                                    int originX, int originY, int originZ, boolean hasWorldOrigin) {
        if (bakedQuads == null || bakedQuads.isEmpty()) {
            return;
        }
        for (BakedQuad baked : bakedQuads) {
            if (baked == null) {
                continue;
            }
            int[] data = baked.getVertexData();
            if (data == null || data.length < 28) {
                continue;
            }
            float u0 = Float.MAX_VALUE;
            float v0 = Float.MAX_VALUE;
            float u1 = -Float.MAX_VALUE;
            float v1 = -Float.MAX_VALUE;
            for (int v = 0; v < 4; v++) {
                int b = v * 7;
                float u = Float.intBitsToFloat(data[b + 4]);
                float vv = Float.intBitsToFloat(data[b + 5]);
                u0 = Math.min(u0, u);
                u1 = Math.max(u1, u);
                v0 = Math.min(v0, vv);
                v1 = Math.max(v1, vv);
            }
            // 1.8.9 烘焙模型的 UV 已是图集归一化 0..1，直接用来匹配所在贴图
            TextureAtlasSprite sprite = resolveSprite(fallback, uploaded, u0, v0, u1, v1);
            if (sprite == null) {
                continue;
            }
            float minU = sprite.getMinU();
            float maxU = sprite.getMaxU();
            float minV = sprite.getMinV();
            float maxV = sprite.getMaxV();
            float du = maxU - minU;
            float dv = maxV - minV;
            int tint = -1;
            try {
                tint = baked.getTintIndex();
            } catch (Throwable ignored) {
                tint = -1;
            }
            float shade = 1.0F;
            try {
                EnumFacing face = baked.getFace();
                if (face != null) {
                    int idx = face.getIndex();
                    if (idx >= 0 && idx < SHADE.length) {
                        shade = SHADE[idx];
                    }
                }
            } catch (Throwable ignored) {
                // 无面向信息时不做方向明暗
            }
            int color = -1;
            if (tint >= 0) {
                color = blockColor(state, mc, originX, originY, originZ, hasWorldOrigin, tint);
            }
            float tr = 1.0F;
            float tg = 1.0F;
            float tb = 1.0F;
            if (color != -1 && color != 0xFFFFFF && color != 0xFFFFFFFF) {
                tr = ((color >> 16) & 0xFF) / 255.0F;
                tg = ((color >> 8) & 0xFF) / 255.0F;
                tb = (color & 0xFF) / 255.0F;
            }
            String spriteName = spriteName(sprite);
            BufferedImage spritePixels = readSpriteResource(mc, spriteName);
            if (spritePixels == null) {
                spritePixels = spriteImage(sprite);
            }
            int spriteId = atlas.indexOf(spriteName, spritePixels);
            if (spriteId < 0) {
                continue;
            }
            Quad quad = new Quad();
            quad.sprite = spriteId;
            for (int v = 0; v < 4; v++) {
                int b = v * 7;
                quad.xyz[v * 3] = Float.intBitsToFloat(data[b]);
                quad.xyz[v * 3 + 1] = Float.intBitsToFloat(data[b + 1]);
                quad.xyz[v * 3 + 2] = Float.intBitsToFloat(data[b + 2]);
                float u = Float.intBitsToFloat(data[b + 4]);
                float vv = Float.intBitsToFloat(data[b + 5]);
                quad.uv[v * 2] = du > 0.0F ? clamp01((u - minU) / du) : 0.0F;
                quad.uv[v * 2 + 1] = dv > 0.0F ? clamp01((vv - minV) / dv) : 0.0F;
            }
            quad.r = tr * shade;
            quad.g = tg * shade;
            quad.b = tb * shade;
            out.add(quad);
        }
    }

    private static float clamp01(float v) {
        if (v < 0.0F) {
            return 0.0F;
        }
        if (v > 1.0F) {
            return 1.0F;
        }
        return v;
    }

    private static int blockColor(IBlockState state, Minecraft mc, int x, int y, int z,
                                  boolean hasWorldOrigin, int tintIndex) {
        Block block = state.getBlock();
        if (block == null) {
            return -1;
        }
        try {
            if (hasWorldOrigin && mc != null && mc.theWorld != null) {
                return block.colorMultiplier(mc.theWorld, new BlockPos(x, y, z),
                        Math.max(0, tintIndex));
            }
            return block.getRenderColor(state);
        } catch (Throwable ignored) {
            return -1;
        }
    }

    private static TextureAtlasSprite fluidSprite(Block block, TextureMap textureMap) {
        if (block == null || textureMap == null) {
            return null;
        }
        Material material = block.getMaterial();
        if (material != Material.water && material != Material.lava) {
            return null;
        }
        try {
            Fluid fluid = FluidRegistry.lookupFluidForBlock(block);
            if (fluid == null) {
                return null;
            }
            ResourceLocation still = fluid.getStill();
            if (still == null) {
                return null;
            }
            TextureAtlasSprite sprite = textureMap.getAtlasSprite(still.toString());
            if (sprite == null) {
                sprite = textureMap.getAtlasSprite(still.getResourceDomain() + ":"
                        + still.getResourcePath());
            }
            return sprite;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static TextureAtlasSprite resolveSprite(TextureAtlasSprite fallback,
                                                    Map<String, TextureAtlasSprite> uploaded,
                                                    float u0, float v0, float u1, float v1) {
        if (fallback != null && containsUv(fallback, u0, v0, u1, v1, 0.002F)) {
            return fallback;
        }
        if (uploaded != null) {
            TextureAtlasSprite best = null;
            float bestArea = Float.MAX_VALUE;
            for (TextureAtlasSprite sprite : uploaded.values()) {
                if (sprite == null) {
                    continue;
                }
                if (!containsUv(sprite, u0, v0, u1, v1, 0.002F)) {
                    continue;
                }
                float area = (sprite.getMaxU() - sprite.getMinU())
                        * (sprite.getMaxV() - sprite.getMinV());
                if (area < bestArea) {
                    bestArea = area;
                    best = sprite;
                }
            }
            if (best != null) {
                return best;
            }
        }
        return fallback;
    }

    private static boolean containsUv(TextureAtlasSprite sprite, float u0, float v0,
                                      float u1, float v1, float eps) {
        return u0 >= sprite.getMinU() - eps && u1 <= sprite.getMaxU() + eps
                && v0 >= sprite.getMinV() - eps && v1 <= sprite.getMaxV() + eps;
    }

    @SuppressWarnings("unchecked")
    private static Map<String, TextureAtlasSprite> uploadedSprites(TextureMap map) {
        if (map == null) {
            return null;
        }
        // 1.8.9 开发环境字段名为 mapUploadedSprites，生产环境重混淆为 SRG 名 field_94252_e。
        for (String name : new String[]{"mapUploadedSprites", "field_94252_e"}) {
            try {
                java.lang.reflect.Field field = TextureMap.class.getDeclaredField(name);
                field.setAccessible(true);
                Object value = field.get(map);
                if (value instanceof Map) {
                    return (Map<String, TextureAtlasSprite>) value;
                }
            } catch (Throwable ignored) {
                // 尝试下一个候选名；都失败时退回按状态贴图
            }
        }
        return null;
    }

    private static String spriteName(TextureAtlasSprite sprite) {
        if (sprite == null) {
            return null;
        }
        String name = sprite.getIconName();
        if (name == null || name.isEmpty()) {
            name = "sprite-" + System.identityHashCode(sprite);
        }
        return name;
    }

    private static TextureAtlasSprite missingSprite(Minecraft mc) {
        if (mc == null) {
            return null;
        }
        try {
            TextureMap map = mc.getTextureMapBlocks();
            if (map == null) {
                return null;
            }
            TextureAtlasSprite sprite = map.getAtlasSprite("missingno");
            if (sprite == null) {
                sprite = map.getMissingSprite();
            }
            return sprite;
        } catch (Throwable t) {
            return null;
        }
    }


    /** 上传图集后非动画贴图帧数据会被清空，优先按图标名从资源包读原始 PNG，只取第一帧。 */
    private static BufferedImage readSpriteResource(Minecraft mc, String name) {
        if (mc == null || name == null || name.isEmpty()) {
            return null;
        }
        try {
            ResourceLocation raw = new ResourceLocation(name);
            String path = raw.getResourcePath();
            if (path.endsWith(".png")) {
                path = path.substring(0, path.length() - 4);
            }
            if (!path.startsWith("textures/")) {
                path = "textures/blocks/" + path;
            }
            ResourceLocation location = new ResourceLocation(raw.getResourceDomain(), path + ".png");
            net.minecraft.client.resources.IResourceManager manager = mc.getResourceManager();
            if (manager == null) {
                return null;
            }
            net.minecraft.client.resources.IResource resource = manager.getResource(location);
            if (resource == null) {
                return null;
            }
            java.io.InputStream in = resource.getInputStream();
            BufferedImage source;
            try {
                source = javax.imageio.ImageIO.read(in);
            } finally {
                in.close();
            }
            if (source == null) {
                return null;
            }
            int width = source.getWidth();
            int height = source.getHeight();
            if (height > width && height % width == 0) {
                source = source.getSubimage(0, 0, width, width);
            } else if (width > height && width % height == 0) {
                source = source.getSubimage(0, 0, height, height);
            }
            BufferedImage image = new BufferedImage(source.getWidth(), source.getHeight(),
                    BufferedImage.TYPE_INT_ARGB);
            java.awt.Graphics2D g = image.createGraphics();
            try {
                g.drawImage(source, 0, 0, null);
            } finally {
                g.dispose();
            }
            return image;
        } catch (Throwable t) {
            return null;
        }
    }

    private static BufferedImage spriteImage(TextureAtlasSprite icon) {
        if (icon == null) {
            return null;
        }
        try {
            int width = icon.getIconWidth();
            int height = icon.getIconHeight();
            if (width <= 0 || height <= 0) {
                return null;
            }
            int[][] frames = icon.getFrameTextureData(0);
            if (frames == null || frames.length == 0 || frames[0] == null
                    || frames[0].length < width * height) {
                return null;
            }
            BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
            image.setRGB(0, 0, width, height, frames[0], 0, width);
            return image;
        } catch (Throwable t) {
            return null;
        }
    }

    private static BufferedImage checkerImage() {
        BufferedImage image = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        for (int y = 0; y < 16; y++) {
            for (int x = 0; x < 16; x++) {
                boolean on = ((x >> 2) + (y >> 2)) % 2 == 0;
                image.setRGB(x, y, on ? 0xFFF800F8 : 0xFF000000);
            }
        }
        return image;
    }

    // 每面从贴图左下角起逆时针排列，法线向外。方向顺序同 Block.getIcon。
    private static final int[][] CUBE_FACES = {
            {0,0,0,  1,0,0,  1,0,1,  0,0,1}, // DOWN
            {0,1,1,  1,1,1,  1,1,0,  0,1,0}, // UP
            {1,0,0,  0,0,0,  0,1,0,  1,1,0}, // NORTH
            {0,0,1,  1,0,1,  1,1,1,  0,1,1}, // SOUTH
            {0,0,0,  0,0,1,  0,1,1,  0,1,0}, // WEST
            {1,0,1,  1,0,0,  1,1,0,  1,1,1}  // EAST
    };

    private static void appendCubeFace(Quad quad, int side) {
        int[] corners = CUBE_FACES[side];
        for (int v = 0; v < 4; v++) {
            int i = v * 3;
            setVertex(quad, v, corners[i], corners[i + 1], corners[i + 2],
                    v == 1 || v == 2 ? 1 : 0, v < 2 ? 1 : 0);
        }
    }

    private static void setVertex(Quad quad, int v, float x, float y, float z, float u, float vv) {
        quad.xyz[v * 3] = x;
        quad.xyz[v * 3 + 1] = y;
        quad.xyz[v * 3 + 2] = z;
        quad.uv[v * 2] = u;
        quad.uv[v * 2 + 1] = vv;
    }

    private static BufferedImage packAtlas(List<Sprite> sprites, int[] outHeight) {
        int width = 512;
        while (true) {
            int used = 0;
            int x = 0;
            int y = 0;
            int rowHeight = 0;
            boolean ok = true;
            for (Sprite sprite : sprites) {
                if (sprite.w > width) {
                    ok = false;
                    break;
                }
                if (x + sprite.w > width) {
                    x = 0;
                    y += rowHeight;
                    rowHeight = 0;
                }
                sprite.x = x;
                sprite.y = y;
                x += sprite.w;
                rowHeight = Math.max(rowHeight, sprite.h);
                used = Math.max(used, y + rowHeight);
            }
            if (ok || width >= 8192) {
                int height = 16;
                while (height < Math.max(1, used)) {
                    height *= 2;
                }
                BufferedImage atlas = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
                for (Sprite sprite : sprites) {
                    for (int sy = 0; sy < sprite.h; sy++) {
                        for (int sx = 0; sx < sprite.w; sx++) {
                            atlas.setRGB(sprite.x + sx, sprite.y + sy,
                                    sprite.image.getRGB(sx, sy));
                        }
                    }
                }
                outHeight[0] = height;
                return atlas;
            }
            width *= 2;
        }
    }

    // 图集精灵紧邻存放。仅在边缘内缩，避免三位小数舍入越过精灵边界。
    private static float atlasUv(int offset, int length, float uv, int atlasLength) {
        float pixel = Math.max(0.02F, Math.min(length - 0.02F, uv * length));
        return (offset + pixel) / atlasLength;
    }

    private static float round(float v) {
        return Math.round(v * 1000.0F) / 1000.0F;
    }
}
