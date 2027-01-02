package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockIconRenderer;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockRenderOptions;
import net.minecraft.block.material.Material;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BlockRendererDispatcher;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.IBakedModel;
import net.minecraft.client.renderer.color.BlockColors;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureMap;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.IBlockAccess;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidRegistry;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 把 StructureData 烘焙成预览页可用的 JSON 数据（方块状态四边形 + 图集 + 方块实体/实体信息）。
 * 1.12.2 的模型 API 没有世界上下文，方块实体几何退回原有离屏渲染图标。
 */
public final class StructureModelBuilder {
    // 仅对六个完整外向面组成的镂空树叶外壳启用背面剔除。
    private static boolean isCutoutLeafShell(IBlockState state, List<Quad> quads, List<Sprite> sprites) {
        if (!(state.getBlock() instanceof net.minecraft.block.BlockLeaves) || quads.size() != 6) return false;
        int faces = 0;
        for (Quad quad : quads) {
            if (quad.sprite < 0 || quad.sprite >= sprites.size()) return false;
            Sprite sprite = sprites.get(quad.sprite);
            if (sprite == null || sprite.semiTransparent) return false;
            boolean cutout = false;
            for (int y = 0; y < sprite.image.getHeight(); y++) {
                for (int x = 0; x < sprite.image.getWidth(); x++) {
                    int alpha = sprite.image.getRGB(x, y) >>> 24;
                    if (alpha != 0 && alpha != 255) return false;
                    if (alpha == 0) cutout = true;
                }
            }
            if (!cutout) return false;
            int corners = 0;
            for (int v = 0; v < 4; v++) {
                int corner = 0;
                for (int axis = 0; axis < 3; axis++) {
                    float c = quad.xyz[v * 3 + axis];
                    if (c != 0 && c != 1) return false;
                    if (c == 1) corner |= 1 << axis;
                }
                corners |= 1 << corner;
            }
            int face = -1;
            int[] masks = {85, 170, 51, 204, 15, 240};
            for (int i = 0; i < 6; i++) if (corners == masks[i]) face = i;
            if (face < 0 || (faces & (1 << face)) != 0) return false;
            // 两个三角形均须朝向对应格边外侧，排除交叉和反向绕序。
            int axis = face / 2;
            for (int t = 1; t <= 2; t++) {
                int a = 0, b = t, c = t + 1;
                int u = (axis + 1) % 3, v = (axis + 2) % 3;
                float cross = (quad.xyz[b*3+u]-quad.xyz[a*3+u])*(quad.xyz[c*3+v]-quad.xyz[a*3+v])
                        -(quad.xyz[b*3+v]-quad.xyz[a*3+v])*(quad.xyz[c*3+u]-quad.xyz[a*3+u]);
                if (cross * (face % 2 == 0 ? -1 : 1) <= 0) return false;
            }
            faces |= 1 << face;
        }
        return faces == 63;
    }

    /** 方向光照系数：DOWN, UP, NORTH, SOUTH, WEST, EAST。 */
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
        /** 模型面片的染色槽；-1 表示不染色。 */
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
        final Map<ResourceLocation, Integer> flowSprites = new HashMap<>();
        final List<Sprite> sprites = new ArrayList<>();
        final Map<TextureAtlasSprite, Integer> indices = new IdentityHashMap<>();
        int failed;

        int indexOf(TextureAtlasSprite icon) {
            if (icon == null) {
                return -1;
            }
            Integer existing = indices.get(icon);
            if (existing != null) {
                return existing;
            }
            String iconName = null;
            try {
                iconName = icon.getIconName();
            } catch (Throwable ignored) {
                // 取不到图标名时退回图集帧数据
            }
            BufferedImage image = readSpriteResource(Minecraft.getMinecraft(), iconName);
            if (image == null) {
                image = spriteImage(icon);
            }
            if (image == null) {
                failed++;
                return -1;
            }
            Sprite sprite = new Sprite(image);
            int id = sprites.size();
            sprites.add(sprite);
            indices.put(icon, id);
            return id;
        }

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

    private static BufferedImage readTexture(ResourceLocation textureId, int tint, int size) {
        if (textureId == null) {
            return null;
        }
        Minecraft mc = Minecraft.getMinecraft();
        ResourceLocation[] candidates = new ResourceLocation[]{
                new ResourceLocation(textureId.getResourceDomain(),
                        "textures/" + textureId.getResourcePath() + ".png"),
                new ResourceLocation(textureId.getResourceDomain(), textureId.getResourcePath())
        };
        BufferedImage source = null;
        for (ResourceLocation candidate : candidates) {
            try {
                InputStream in = mc.getResourceManager().getResource(candidate).getInputStream();
                try {
                    source = ImageIO.read(in);
                } finally {
                    in.close();
                }
                if (source != null) {
                    break;
                }
            } catch (Throwable ignored) {
                // 继续尝试下一个候选路径
            }
        }
        if (source == null) {
            return null;
        }
        // 动画贴图只取第一帧
        int w = source.getWidth();
        int h = source.getHeight();
        if (h > w && h % w == 0) {
            source = source.getSubimage(0, 0, w, w);
        } else if (w > h && w % h == 0) {
            source = source.getSubimage(0, 0, h, h);
        }
        BufferedImage out = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
        java.awt.Graphics2D g = out.createGraphics();
        g.drawImage(source, 0, 0, size, size, null);
        g.dispose();
        if (tint != -1) {
            int tr = (tint >> 16) & 0xFF;
            int tg = (tint >> 8) & 0xFF;
            int tb = tint & 0xFF;
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    int argb = out.getRGB(x, y);
                    int a = (argb >>> 24) & 0xFF;
                    int r = (((argb >> 16) & 0xFF) * tr) / 255;
                    int gg = (((argb >> 8) & 0xFF) * tg) / 255;
                    int b = ((argb & 0xFF) * tb) / 255;
                    out.setRGB(x, y, (a << 24) | (r << 16) | (gg << 8) | b);
                }
            }
        }
        return out;
    }

    private static float localUv(float uv, float min, float max) {
        return Math.abs(max - min) < 1.0E-6F ? 0.0F : (uv - min) / (max - min);
    }

    private static void appendQuad(List<Quad> out, BakedQuad baked, Atlas atlas) {
        TextureAtlasSprite icon = baked.getSprite();
        int sprite = atlas.indexOf(icon);
        if (sprite < 0) {
            return;
        }
        int[] data = baked.getVertexData();
        if (data == null || data.length % 4 != 0) return;
        int stride = data.length / 4;
        int uvOffset = baked.getFormat() != null && baked.getFormat().hasUvOffset(0)
                ? baked.getFormat().getUvOffsetById(0) / 4 : 4;
        if (uvOffset < 3 || uvOffset + 1 >= stride) return;
        // FaceBakery 已将 0..16 换算成原图集的 UV，重新打包前先还原精灵局部坐标。
        Quad quad = new Quad();
        for (int v = 0; v < 4; v++) {
            int base = v * stride;
            quad.xyz[v * 3] = Float.intBitsToFloat(data[base]);
            quad.xyz[v * 3 + 1] = Float.intBitsToFloat(data[base + 1]);
            quad.xyz[v * 3 + 2] = Float.intBitsToFloat(data[base + 2]);
            quad.uv[v * 2] = localUv(Float.intBitsToFloat(data[base + uvOffset]), icon.getMinU(), icon.getMaxU());
            quad.uv[v * 2 + 1] = localUv(Float.intBitsToFloat(data[base + uvOffset + 1]), icon.getMinV(), icon.getMaxV());
        }
        EnumFacing face = baked.getFace();
        float shade = face == null ? 1.0F : SHADE[face.getIndex()];
        int tintIndex = baked.getTintIndex();
        // 先写入方向明暗，稍后按方块所在坐标替换 RGB，保留 UV、透明与明暗关系。
        quad.r = shade;
        quad.g = shade;
        quad.b = shade;
        quad.tintIndex = tintIndex;
        quad.sprite = sprite;
        out.add(quad);
    }

    /** 流体（水/岩浆）：用静止贴图拼一个满方块并着色。 */
    private static int flowSprite(IBlockState state, Atlas atlas) {
        Fluid fluid = FluidRegistry.lookupFluidForBlock(state.getBlock());
        if (fluid == null || fluid.getFlowing() == null) return -1;
        ResourceLocation location = fluid.getFlowing();
        Integer existing = atlas.flowSprites.get(location);
        if (existing != null) return existing;
        int index = atlas.add(readTexture(location, -1, 16));
        atlas.flowSprites.put(location, index);
        return index;
    }

    private static boolean appendFluidCube(List<Quad> out, IBlockState state, Atlas atlas) {
        if (state == null) {
            return false;
        }
        Material material = state.getMaterial();
        if (material != Material.WATER && material != Material.LAVA) {
            return false;
        }
        Fluid fluid = FluidRegistry.lookupFluidForBlock(state.getBlock());
        if (fluid == null) {
            return false;
        }
        ResourceLocation still = fluid.getStill();
        if (still == null) {
            return false;
        }
        // 贴图保持原色，水/流体颜色改由四边形的 RGB 按方块坐标采样。
        Integer cached = atlas.flowSprites.get(still);
        int sprite;
        if (cached != null) {
            sprite = cached;
        } else {
            sprite = atlas.add(readTexture(still, -1, 16));
            atlas.flowSprites.put(still, sprite);
        }
        if (sprite < 0) {
            return false;
        }
        for (EnumFacing face : EnumFacing.values()) {
            Quad quad = new Quad();
            quad.sprite = sprite;
            float shade = SHADE[face.getIndex()];
            quad.r = shade;
            quad.g = shade;
            quad.b = shade;
            quad.tintIndex = 0;
            appendCubeFace(quad, face);
            out.add(quad);
        }
        return true;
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

    private static void appendCubeFace(Quad quad, EnumFacing face) {
        int[] corners = CUBE_FACES[face.getIndex()];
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

    /** 模型没有四边形时：退回原有离屏渲染图标，贴到南面作为一个平面。 */
    private static boolean appendOffscreenIcon(List<Quad> out, IBlockState state, NBTTagCompound tag,
                                               Atlas atlas,
                                               BlockColors blockColors, Minecraft mc, BlockPos tintPos) {
        if (mc.world == null) {
            return false;
        }
        BufferedImage icon;
        try {
            BlockRenderOptions options = new BlockRenderOptions();
            icon = BlockIconRenderer.render(state, tintPos, tag, 64, options);
        } catch (Throwable t) {
            icon = null;
        }
        if (icon == null) {
            return false;
        }
        int sprite = atlas.add(icon);
        if (sprite < 0) {
            return false;
        }
        Quad quad = new Quad();
        quad.sprite = sprite;
        float shade = SHADE[EnumFacing.SOUTH.getIndex()];
        quad.r = shade;
        quad.g = shade;
        quad.b = shade;
        // 稍微前移避免与相邻方块共面闪烁
        setVertex(quad, 0, 0.0F, 0.0F, 0.996F, 0.0F, 1.0F);
        setVertex(quad, 1, 0.0F, 1.0F, 0.996F, 0.0F, 0.0F);
        setVertex(quad, 2, 1.0F, 1.0F, 0.996F, 1.0F, 0.0F);
        setVertex(quad, 3, 1.0F, 0.0F, 0.996F, 1.0F, 1.0F);
        out.add(quad);
        return true;
    }

    private static void appendFallbackCube(List<Quad> out, TextureAtlasSprite icon, Atlas atlas) {
        // 缺失精灵只做图集保底占位，不能用它给没有任何几何的格子补出六面外壳。
        if (!usableParticle(icon, Minecraft.getMinecraft().getTextureMapBlocks().getMissingSprite())) {
            return;
        }
        int sprite = atlas.indexOf(icon);
        if (sprite < 0) {
            return;
        }
        for (EnumFacing face : EnumFacing.values()) {
            Quad quad = new Quad();
            quad.sprite = sprite;
            float shade = SHADE[face.getIndex()];
            quad.r = shade;
            quad.g = shade;
            quad.b = shade;
            appendCubeFace(quad, face);
            out.add(quad);
        }
    }

    private static BufferedImage packAtlas(List<Sprite> sprites, int[] outHeight) {
        int width = 256;
        while (width < 512) {
            width *= 2;
        }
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
                            atlas.setRGB(sprite.x + sx, sprite.y + sy, sprite.image.getRGB(sx, sy));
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

    private static void addAll(List<BakedQuad> target, List<BakedQuad> source) {
        if (source != null && !source.isEmpty()) {
            target.addAll(source);
        }
    }

    /**
     * @param data        结构快照
     * @param worldOrigin 结构世界原点（可为 null，仅用于取染色与离屏渲染上下文）
     */
    public static Result build(StructureData data, BlockPos worldOrigin) {
        try {
            return buildInternal(data, worldOrigin);
        } catch (Throwable t) {
            ExporterLog.LOG.warn("结构 {} 模型烘焙失败：{}", data.id, t.toString());
            JsonObject root = new JsonObject();
            root.addProperty("id", data.id.toString());
            JsonArray size = new JsonArray();
            size.add(data.sizeX);
            size.add(data.sizeY);
            size.add(data.sizeZ);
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

    private static Result buildInternal(StructureData original, BlockPos worldOrigin) {
        StructureLiquidPlan plan = new StructureLiquidPlan(original);
        StructureData data = plan.data;
        Minecraft mc = Minecraft.getMinecraft();
        BlockRendererDispatcher dispatcher = mc.getBlockRendererDispatcher();
        BlockColors blockColors = mc.getBlockColors();
        BlockPos tintPos = mc.player == null ? new BlockPos(0, 0, 0)
                : new BlockPos(mc.player.posX, mc.player.posY, mc.player.posZ);
        // 结构实际世界原点：选区导出沿用真实世界原点，模板从 0 开始。
        final int originX = worldOrigin == null ? 0 : worldOrigin.getX();
        final int originY = worldOrigin == null ? 0 : worldOrigin.getY();
        final int originZ = worldOrigin == null ? 0 : worldOrigin.getZ();
        // 选区导出直接对真实世界取色（含真实群系与邻居）；模板使用快照视图和固定平原群系。
        final IBlockAccess tintWorld = worldOrigin != null && mc.world != null
                ? mc.world : new StructureTintView(data, originX, originY, originZ, mc.world);
        final StructureTints.TintProvider tintProvider = new StructureTints.TintProvider() {
            @Override
            public int color(IBlockState state, int x, int y, int z, int tintIndex) {
                if (blockColors == null || state == null || tintIndex < 0) {
                    return -1;
                }
                return blockColors.colorMultiplier(state, tintWorld, new BlockPos(x, y, z), tintIndex);
            }
        };
        Atlas atlas = new Atlas();
        // 每种状态挑一份方块实体 NBT 当代表：模型几何按状态共享，做不到逐块贴不同内容
        Map<Integer, NBTTagCompound> stateTags = new HashMap<>();
        for (Map.Entry<Integer, NBTTagCompound> entry : data.blockEntities.entrySet()) {
            int cell = entry.getKey();
            if (cell >= 0 && cell < data.cellCount()) {
                stateTags.putIfAbsent(data.cell(cell), entry.getValue());
            }
        }

        List<List<Quad>> stateQuads = new ArrayList<>();
        JsonArray statesJson = new JsonArray();
        for (int si = 0; si < data.states.size(); si++) {
            IBlockState state = data.states.get(si);
            NBTTagCompound stateTag = stateTags.get(si);
            List<Quad> quads = new ArrayList<>();
            try {
                StructureLiquidPlan.Surface liquid = plan.surfaces.get(si);
                if (liquid != null && appendFluidCube(quads, state, atlas)) {
                    liquid.shape(quads, flowSprite(state, atlas));
                }
                IBakedModel model = liquid == null ? dispatcher.getModelForState(state) : null;
                if (model != null) {
                    List<BakedQuad> all = new ArrayList<>();
                    addAll(all, model.getQuads(state, null, 42L));
                    for (EnumFacing direction : EnumFacing.values()) {
                        addAll(all, model.getQuads(state, direction, 42L));
                    }
                    // 烘焙模型本身一个面片都没有（且不是缺失模型）：游戏用空模型表示这格不画方块，
                    // 例如隐形光源这类只有粒子贴图的方块；此时不再补粒子立方体外壳。
                    boolean blankModel = all.isEmpty();
                    for (BakedQuad quad : all) {
                        appendQuad(quads, quad, atlas);
                    }
                    if (quads.isEmpty()) {
                        if (BlockIconRenderer.isExplicitlyEmpty(state, stateTag)) {
                            // 方块明确不为该状态创建实体：保留普通烘焙几何（这里为空），不补投影或粒子。
                        } else if (!appendFluidCube(quads, state, atlas)
                                && !appendOffscreenIcon(quads, state, stateTag, atlas, blockColors, mc, tintPos)
                                && !blankModel) {
                            appendFallbackCube(quads, particleIcon(model, state), atlas);
                        }
                    }
                }
            } catch (Throwable t) {
                ExporterLog.LOG.warn("结构方块模型烘焙失败 {}：{}", state, t.toString());
            }
            stateQuads.add(quads);
            JsonObject stateJson = new JsonObject();
            stateJson.addProperty("id", String.valueOf(state));
            StructureNames.apply(stateJson, state);
            try {
                stateJson.addProperty("emission", state.getLightValue());
                stateJson.addProperty("lightBlock", Math.min(15, state.getLightOpacity()));
            } catch (RuntimeException | LinkageError ignored) {
                // Missing light properties are inferred by the viewer.
            }
            boolean translucent = false;
            for (Quad quad : quads) {
                Sprite sprite = atlas.sprites.get(quad.sprite);
                if (sprite != null && sprite.semiTransparent) {
                    translucent = true;
                    break;
                }
            }
            stateJson.addProperty("translucent", translucent);
            if (!translucent && isCutoutLeafShell(state, quads, atlas.sprites)) {
                stateJson.addProperty("cullBackFaces", true);
            }
            statesJson.add(stateJson);
        }

        // 实体贴片必须在图集打包前加入，打包后才知道每个贴片的 UV。
        StructureEntityPreview.Capture entityPreview = StructureEntityPreview.capture(
                data, originX, originY, originZ, worldOrigin != null, atlas);
        int[] outHeight = new int[1];
        BufferedImage atlasImage = packAtlas(atlas.sprites, outHeight);
        ExporterLog.LOG.info("结构 {}：{} 个状态，{} 张贴图，图集 {}x{}{}", data.id,
                data.states.size(), atlas.sprites.size(), atlasImage.getWidth(), atlasImage.getHeight(),
                atlas.failed > 0 ? "，读取失败 " + atlas.failed + " 张" : "");
        StructureTints[] tints = new StructureTints[statesJson.size()];
        for (int i = 0; i < stateQuads.size(); i++) {
            JsonArray quadsJson = new JsonArray();
            for (Quad quad : stateQuads.get(i)) {
                Sprite sprite = atlas.sprites.get(quad.sprite);
                if (sprite == null) {
                    continue;
                }
                if (quad.tintIndex >= 0 && i < data.states.size()) {
                    if (tints[i] == null) {
                        tints[i] = new StructureTints(data.states.get(i), i, statesJson, tintProvider);
                    }
                    // 四边形布局：4 顶点 × (x,y,z,u,v) 后紧跟 r,g,b；只替换 RGB。
                    tints[i].add(quad.tintIndex, quadsJson.size() + 20, quad.r);
                }
                for (int v = 0; v < 4; v++) {
                    quadsJson.add(round(quad.xyz[v * 3]));
                    quadsJson.add(round(quad.xyz[v * 3 + 1]));
                    quadsJson.add(round(quad.xyz[v * 3 + 2]));
                    quadsJson.add(atlasUv(sprite.x, sprite.w, quad.uv[v * 2], atlasImage.getWidth()));
                    quadsJson.add(atlasUv(sprite.y, sprite.h, quad.uv[v * 2 + 1], atlasImage.getHeight()));
                }
                quadsJson.add(round(quad.r));
                quadsJson.add(round(quad.g));
                quadsJson.add(round(quad.b));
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
                    int state = data.cell(cell);
                    if (state < 0) {
                        continue;
                    }
                    if (state < tints.length && tints[state] != null) {
                        state = tints[state].at(originX + x, originY + y, originZ + z);
                    }
                    JsonArray block = new JsonArray();
                    block.add(x);
                    block.add(y);
                    block.add(z);
                    block.add(state);
                    if (hiddenCells.contains(cell)) {
                        block.add(1);
                    }
                    blocksJson.add(block);
                }
            }
        }

        JsonObject root = new JsonObject();
        root.addProperty("id", data.id.toString());
        JsonArray size = new JsonArray();
        size.add(data.sizeX);
        size.add(data.sizeY);
        size.add(data.sizeZ);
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
            pos.add(round((float) snap.x));
            pos.add(round((float) snap.y));
            pos.add(round((float) snap.z));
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

    /** 只拦截用粒子/占位造外壳的最后一步：空精灵与游戏缺失精灵都不能当方块外壳。 */
    static boolean usableParticle(TextureAtlasSprite icon, TextureAtlasSprite missing) {
        return icon != null && icon != missing;
    }

    private static TextureAtlasSprite particleIcon(IBakedModel model, IBlockState state) {
        try {
            TextureAtlasSprite icon = model.getParticleTexture();
            if (icon != null) {
                return icon;
            }
        } catch (Throwable ignored) {
            // 某些模型没有粒子贴图
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (net.minecraftforge.fml.common.registry.ForgeRegistries.BLOCKS.getKey(state.getBlock()) != null) {
            IBlockState defaultState = state.getBlock().getDefaultState();
            if (defaultState != state) {
                IBakedModel fallback = mc.getBlockRendererDispatcher().getModelForState(defaultState);
                if (fallback != null && fallback.getParticleTexture() != null) {
                    return fallback.getParticleTexture();
                }
            }
        }
        return mc.getTextureMapBlocks().getMissingSprite();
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
