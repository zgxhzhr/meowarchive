package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.block.Block;
import net.minecraft.block.BlockCocoa;
import net.minecraft.block.BlockDoublePlant;
import net.minecraft.block.BlockLeaves;
import net.minecraft.block.material.Material;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.client.resources.IResource;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.IIcon;
import net.minecraft.util.ResourceLocation;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 把 StructureData 烘焙成预览页可用的 JSON 数据（方块状态四边形 + 图集 + 方块实体/实体信息）。
 * 1.7.10 没有烘焙模型系统，这里按方块图标（原版 IIcon / 纹理图集精灵）拼出立方体或交叉植物面；
 * 方块实体与实体信息只输出 JSON，不做顶点级几何录制。
 */
public final class StructureModelBuilder {
    /** 方向光照系数：0=DOWN, 1=UP, 2=NORTH, 3=SOUTH, 4=WEST, 5=EAST。 */
    private static final float[] SHADE = {0.68F, 1.0F, 0.74F, 0.58F, 0.86F, 0.86F};

    public static final class Result {
        public final JsonObject json;
        public final BufferedImage atlas;

        Result(JsonObject json, BufferedImage atlas) {
            this.json = json;
            this.atlas = atlas;
        }
    }

    static final class Quad {
        final float[] xyz = new float[12];
        final float[] uv = new float[8];
        float r = 1.0F;
        float g = 1.0F;
        float b = 1.0F;
        int sprite;
        /** -1 表示不染色；1.7.10 没有 tintIndex，统一用 0 表示按方块颜色染色。 */
        int tintIndex = -1;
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
     * @param data    结构快照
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

    private static Result buildInternal(StructureData data, int originX, int originY, int originZ,
                                        boolean hasWorldOrigin) {
        Minecraft mc = Minecraft.getMinecraft();
        Atlas atlas = new Atlas();
        List<List<Quad>> stateQuads = new ArrayList<>();
        JsonArray statesJson = new JsonArray();
        // 按格子真实坐标取方块颜色；没有世界原点（模板）时退回方块默认渲染色。
        final boolean worldTint = hasWorldOrigin && mc != null && mc.theWorld != null;
        final StructureTints.TintProvider tintProvider = new StructureTints.TintProvider() {
            @Override
            public int color(StructureData.StateRef state, int x, int y, int z) {
                Block block = state == null ? null : state.block;
                if (block == null) {
                    return -1;
                }
                if (worldTint) {
                    return block.colorMultiplier(mc.theWorld, x, y, z);
                }
                return block.getRenderColor(state.meta);
            }
        };
        StructureLiquids models = new StructureLiquids(data, worldTint ? mc.theWorld : null, originX, originY, originZ);
        for (int si = 0; si < models.states.size(); si++) {
            StructureData.StateRef state = models.states.get(si);
            List<Quad> quads = new ArrayList<>();
            StructureLiquids.Surface surface = models.surfaces.get(si);
            try {
                if (surface == null) {
                    appendBlockModel(quads, state, atlas, mc);
                } else if (surface.faces != 0) {
                    int still = spriteId(mc, atlas, safeIcon(state.block, 1, state.meta));
                    int flow = spriteId(mc, atlas, safeIcon(state.block, 2, state.meta));
                    if (still >= 0 || flow >= 0) {
                        surface.append(quads, still >= 0 ? still : flow, flow >= 0 ? flow : still);
                    }
                }
            } catch (Throwable t) {
                ExporterLog.LOG.warn("结构方块模型烘焙失败 {}：{}", state, t.toString());
            }
            if (quads.isEmpty() && (surface == null || surface.faces != 0)) {
                TextureAtlasSprite missing = missingSprite(mc);
                int sprite = atlas.indexOf("missing", spriteImage(missing));
                if (sprite < 0) {
                    sprite = atlas.indexOf("synthetic-missing", checkerImage());
                }
                // 图集保底占位仍保留，游戏缺失精灵不能凭空给无几何的格子补出六面外壳。
                for (int side = 0; side < 6 && sprite >= 0 && usableParticle(missing, missing); side++) {
                    Quad quad = cubeFace(side);
                    quad.sprite = sprite;
                    quad.r = SHADE[side];
                    quad.g = SHADE[side];
                    quad.b = SHADE[side];
                    quads.add(quad);
                }
            }
            stateQuads.add(quads);
            JsonObject stateJson = new JsonObject();
            stateJson.addProperty("id", state.id());
            StructureNames.apply(stateJson, state.block);
            try {
                stateJson.addProperty("emission", state.block.getLightValue());
                stateJson.addProperty("lightBlock", Math.min(15, state.block.getLightOpacity()));
            } catch (RuntimeException | LinkageError ignored) {
                // Missing light properties are inferred by the viewer.
            }
            boolean translucent = surface != null && state.block.getMaterial() == Material.water;
            for (Quad quad : quads) {
                Sprite sprite = atlas.sprites.get(quad.sprite);
                if (sprite != null && sprite.semiTransparent) {
                    translucent = true;
                    break;
                }
            }
            stateJson.addProperty("translucent", translucent);
            // 树叶的透明孔洞应看到下一格正面，不能再叠加同一平面的镜像背面。
            if (state.block instanceof BlockLeaves && quads.size() == 6) {
                stateJson.addProperty("cullBackFaces", true);
            }
            statesJson.add(stateJson);
        }

        // 实体贴片必须在图集打包前加入，打包后才知道每个贴片的 UV。
        StructureEntityPreview.Capture entityPreview = StructureEntityPreview.capture(
                data, originX, originY, originZ, hasWorldOrigin, atlas);
        int[] outHeight = new int[1];
        BufferedImage atlasImage = packAtlas(atlas.sprites, outHeight);
        ExporterLog.LOG.info("结构 {}：{} 个状态，{} 张贴图，图集 {}x{}{}", data.id,
                models.states.size(), atlas.sprites.size(), atlasImage.getWidth(),
                atlasImage.getHeight(),
                atlas.failed > 0 ? "，读取失败 " + atlas.failed + " 张" : "");
        StructureTints[] tints = new StructureTints[statesJson.size()];
        for (int i = 0; i < stateQuads.size(); i++) {
            JsonArray quadsJson = new JsonArray();
            for (Quad quad : stateQuads.get(i)) {
                Sprite sprite = atlas.sprites.get(quad.sprite);
                if (sprite == null) {
                    continue;
                }
                if (quad.tintIndex >= 0) {
                    if (tints[i] == null) {
                        tints[i] = new StructureTints(models.states.get(i), i, statesJson, tintProvider);
                    }
                    // 四边形布局：4 顶点 × (x,y,z,u,v) 后紧跟 r,g,b；只替换 RGB。
                    tints[i].add(quad.tintIndex, quadsJson.size() + 20, quad.r);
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
        // 1.7.10 的状态 id 只有 方块+元数据（不含 part 等属性），不会识别出部件，hiddenCells 为空。
        Set<Integer> hiddenCells = new HashSet<>();
        new StructureParts(statesJson).hideCopies(data, hiddenCells);
        JsonArray blocksJson = new JsonArray();
        for (int y = 0; y < data.sizeY; y++) {
            for (int z = 0; z < data.sizeZ; z++) {
                for (int x = 0; x < data.sizeX; x++) {
                    int cell = data.index(x, y, z);
                    int state = models.cells.cell(cell);
                    if (state < 0) {
                        continue;
                    }
                    if (state < tints.length && tints[state] != null) {
                        int px = hasWorldOrigin ? originX + x : 0;
                        int py = hasWorldOrigin ? originY + y : 0;
                        int pz = hasWorldOrigin ? originZ + z : 0;
                        state = tints[state].at(px, py, pz);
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
        JsonObject sky = new JsonObject();
        if (data.skyProfile != null) sky.add("profile", data.skyProfile);
        addSkyTexture(sky, mc, "sun", "sun.png");
        addSkyTexture(sky, mc, "moon", "moon_phases.png");
        if (sky.entrySet().size() != 0) root.add("sky", sky);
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
            StructureNames.applyEntity(entity, snap.type.toString());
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
        if (data.templateSource != null) {
            root.add("templateSource", data.templateSource);
        }
        if (data.colors != null) {
            root.add("colors", data.colors);
        }
        if (data.terrainMissing) {
            root.addProperty("terrainMissing", true);
        }
        return new Result(root, atlasImage);
    }

    static int[] sampleCells(StructureData data) {
        int[] samples = new int[data.states.size()];
        java.util.Arrays.fill(samples, -1);
        int remaining = samples.length;
        for (int i : data.nonAirCells()) {
            int state = data.cell(i);
            if (state >= 0 && samples[state] < 0) {
                samples[state] = i;
                remaining--;
            }
        }
        return samples;
    }

    /** 只拦截用粒子/占位造外壳的最后一步：空精灵与游戏缺失精灵都不能当方块外壳。 */
    static boolean usableParticle(TextureAtlasSprite icon, TextureAtlasSprite missing) {
        return icon != null && icon != missing;
    }

    private static void appendBlockModel(List<Quad> out, StructureData.StateRef state, Atlas atlas,
                                        Minecraft mc) {
        Block block = state.block;
        if (block == null || block == Blocks.air) {
            return;
        }
        int meta = state.meta;
        if (block instanceof BlockCocoa) {
            int age = Math.min(2, BlockCocoa.func_149987_c(meta));
            int sprite = spriteId(mc, atlas, ((BlockCocoa) block).getCocoaIcon(age));
            if (sprite >= 0) {
                appendCocoa(out, sprite, age, meta & 3);
                return;
            }
        }
        // RenderBlocks 的交叉植物用两张对角面，预览器会双面绘制单面几何。
        boolean crossed = false;
        try {
            crossed = block.getRenderType() == 1;
        } catch (RuntimeException | LinkageError e) {
            ExporterLog.LOG.warn("读取 {} 渲染类型失败，按立方体导出", state, e);
        }
        boolean doublePlant = block instanceof BlockDoublePlant;
        if (crossed || doublePlant) {
            IIcon icon = null;
            if (doublePlant) {
                boolean top = (meta & 8) != 0;
                int species = top ? state.lowerPlantMeta : meta;
                if (species >= 0 && species < BlockDoublePlant.field_149892_a.length) {
                    icon = ((BlockDoublePlant) block).func_149888_a(top, species);
                }
            }
            int sprite = spriteId(mc, atlas, icon != null ? icon : safeIcon(block, 0, meta));
            if (sprite >= 0) {
                for (int i = 0; i < 2; i++) {
                    Quad plant = plantFace(i != 0);
                    plant.sprite = sprite;
                    // 交叉植物沿用原有做法：不做方向明暗，只按方块颜色染色。
                    plant.tintIndex = 0;
                    out.add(plant);
                }
                return;
            }
        }
        int[] spriteIds = new int[6];
        for (int side = 0; side < 6; side++) {
            IIcon icon = safeIcon(block, side, meta);
            if (icon == null) {
                icon = safeIcon(block, side == 0 ? 0 : (side == 1 ? 1 : 4), meta);
            }
            spriteIds[side] = spriteId(mc, atlas, icon);
        }
        if (spriteIds[0] < 0 && spriteIds[1] < 0 && spriteIds[2] < 0 && spriteIds[3] < 0
                && spriteIds[4] < 0 && spriteIds[5] < 0) {
            return;
        }
        for (int side = 0; side < 6; side++) {
            int sprite = spriteIds[side];
            if (sprite < 0) {
                sprite = spriteIds[side == 0 ? 1 : 0];
            }
            if (sprite < 0) {
                sprite = missingSpriteId(mc, atlas);
            }
            if (sprite < 0) {
                continue;
            }
            Quad quad = cubeFace(side);
            quad.sprite = sprite;
            float shade = SHADE[side];
            // 草方块侧面和底面已有泥土底色，不能整张乘上草色。
            boolean tint = block != Blocks.grass || side == 1;
            quad.r = shade;
            quad.g = shade;
            quad.b = shade;
            quad.tintIndex = tint ? 0 : -1;
            out.add(quad);
        }
    }

    private static IIcon safeIcon(Block block, int side, int meta) {
        try {
            return block.getIcon(side, meta);
        } catch (Throwable t) {
            return null;
        }
    }

    private static int spriteId(Minecraft mc, Atlas atlas, IIcon icon) {
        if (icon == null) {
            return -1;
        }
        String name = icon.getIconName();
        // 1.7.10 上传图集后会把非动画贴图的帧数据清空（getFrameTextureData 读不到像素），
        // 优先按图标名从资源包读取原始 PNG；读不到再退回图集帧数据。
        Integer existing = atlas.indices.get(name);
        if (existing != null) return existing;
        BufferedImage image = readSpriteResource(mc, name);
        if (image == null) {
            image = spriteImage(lookupSprite(mc, name));
        }
        return atlas.indexOf(name, image);
    }

    private static int missingSpriteId(Minecraft mc, Atlas atlas) {
        TextureAtlasSprite missing = missingSprite(mc);
        int id = atlas.indexOf("missing", spriteImage(missing));
        return id >= 0 ? id : atlas.indexOf("synthetic-missing", checkerImage());
    }

    private static TextureAtlasSprite lookupSprite(Minecraft mc, String name) {
        if (mc == null || name == null) {
            return null;
        }
        try {
            TextureMap map = mc.getTextureMapBlocks();
            if (map == null) {
                return null;
            }
            return map.getAtlasSprite(name);
        } catch (Throwable t) {
            return null;
        }
    }

    private static TextureAtlasSprite missingSprite(Minecraft mc) {
        TextureAtlasSprite sprite = lookupSprite(mc, "missingno");
        return sprite != null ? sprite : lookupSprite(mc, "missing");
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

    /** 按图标名（如 grass_side 或 modid:block_name）从资源包读取方块贴图原图，只取第一帧。 */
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
            IResourceManager manager = mc.getResourceManager();
            IResource resource = manager.getResource(location);
            if (resource == null) {
                return null;
            }
            InputStream in = resource.getInputStream();
            BufferedImage source;
            try {
                source = ImageIO.read(in);
            } finally {
                in.close();
            }
            if (source == null) {
                return null;
            }
            // 动画贴图是竖向多帧长条，只取第一帧
            int width = source.getWidth();
            int height = source.getHeight();
            if (height > width && height % width == 0) {
                source = source.getSubimage(0, 0, width, width);
            } else if (width > height && width % height == 0) {
                source = source.getSubimage(0, 0, height, height);
            }
            BufferedImage image = new BufferedImage(source.getWidth(), source.getHeight(),
                    BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = image.createGraphics();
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

    static Quad cubeFace(int side) {
        Quad quad = new Quad();
        int[] face = CUBE_FACES[side];
        for (int v = 0; v < 4; v++) {
            int i = v * 3;
            setVertex(quad, v, face[i], face[i + 1], face[i + 2],
                    v == 1 || v == 2 ? 1 : 0, v < 2 ? 1 : 0);
        }
        return quad;
    }

    // RenderBlocks.renderBlockCocoa：贴图左上为端面，右侧为果身，右上为双面果梗。
    static void appendCocoa(List<Quad> out, int sprite, int age, int direction) {
        int width = 4 + 2 * age, height = width + 1;
        int x0 = direction == 1 ? 1 : direction == 3 ? 15 - width : 8 - width / 2;
        int z0 = direction == 2 ? 1 : direction == 0 ? 15 - width : 8 - width / 2;
        for (int side = 0; side < 6; side++) {
            Quad q = cubeFace(side);
            q.sprite = sprite;
            for (int i = 0; i < 4; i++) {
                float x = q.xyz[i * 3], y = q.xyz[i * 3 + 1], z = q.xyz[i * 3 + 2];
                int cap = Math.min(width, 7);
                float u = side < 2 ? x * cap : 15 - width + q.uv[i * 2] * width;
                float v = side < 2 ? z * cap : 4 + (1 - y) * height;
                setVertex(q, i, (x0 + x * width) / 16, (12 - height + y * height) / 16,
                        (z0 + z * width) / 16, u / 16, v / 16);
            }
            out.add(q);
        }
        Quad stem = new Quad();
        stem.sprite = sprite;
        for (int i = 0; i < 4; i++) {
            boolean outer = i == 1 || i == 2;
            float distance = outer ? 0.5F : 0.25F;
            float x = 0.5F + (direction == 1 ? -distance : direction == 3 ? distance : 0);
            float z = 0.5F + (direction == 2 ? -distance : direction == 0 ? distance : 0);
            float u = outer == ((direction & 1) != 0) ? 1F : 0.75F;
            setVertex(stem, i, x, i < 2 ? 0.75F : 1F, z, u, i < 2 ? 0.25F : 0F);
        }
        out.add(stem);
    }

    static Quad plantFace(boolean reverse) {
        Quad quad = new Quad();
        float left = reverse ? 0.95F : 0.05F;
        float right = reverse ? 0.05F : 0.95F;
        setVertex(quad, 0, 0.05F, 0, left, 0, 1);
        setVertex(quad, 1, 0.95F, 0, right, 1, 1);
        setVertex(quad, 2, 0.95F, 1, right, 1, 0);
        setVertex(quad, 3, 0.05F, 1, left, 0, 0);
        return quad;
    }

    // 图集相邻精灵没有留白，保留 UV 精度并将边缘内缩少量像素。
    static float atlasUv(int offset, int length, float uv, int atlasLength) {
        return (offset + 0.02F + uv * (length - 0.04F)) / atlasLength;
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

    private static float round(float v) {
        return Math.round(v * 1000.0F) / 1000.0F;
    }

    // 天体沿用当前资源包。贴图缺失或过大时，仍可离线查看结构。
    private static void addSkyTexture(JsonObject sky, Minecraft mc,
                                      String key, String name) {
        ResourceLocation file = new ResourceLocation("minecraft", "textures/environment/" + name);
        try (java.io.InputStream in = mc.getResourceManager().getResource(file).getInputStream()) {
            java.io.ByteArrayOutputStream png = new java.io.ByteArrayOutputStream();
            byte[] buffer = new byte[4096];
            for (int n; (n = in.read(buffer)) != -1; ) {
                if (png.size() + n > 1024 * 1024) return;
                png.write(buffer, 0, n);
            }
            if (png.size() > 0) sky.addProperty(key, "data:image/png;base64,"
                    + java.util.Base64.getEncoder().encodeToString(png.toByteArray()));
        } catch (Exception ignored) {
            // 纯数据包资源可能没有客户端纹理。
        }
    }
}
