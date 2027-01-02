package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.platform.Services;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockEntityModelCapture;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockIconRenderer;
import io.github.zgxhzhr.meowarchive.exporter.render.FluidIconRenderer;
import io.github.zgxhzhr.meowarchive.exporter.render.ModelContextQuads;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceProvider;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.AbstractBannerBlock;
import net.minecraft.world.level.block.AbstractSkullBlock;
import net.minecraft.world.level.block.SkullBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import org.joml.Vector3fc;

import javax.imageio.ImageIO;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 把一份 {@link StructureData} 编译成「体素 + 按状态分组的模型面片 + 一张纹理图集」。
 *
 * <p>面片保留方块内的 0~1 局部坐标，前端按状态实例化绘制，数据量只随
 * 「状态数 × 单个状态的四边形数」增长，与结构里有多少个方块基本无关。
 *
 * <p>26.x 的离屏渲染改成异步回读，方块实体主导的状态（箱子、告示牌）要用回调拿图，
 * 所以构建过程拆成「开始 → 每帧 tick 推进 → 返回结果」的状态机，由调用方在渲染帧里驱动。
 */
public final class StructureModelBuilder {
    // 仅对六个完整外向面组成的镂空树叶外壳启用背面剔除。
    private static boolean isCutoutLeafShell(BlockState state, List<Quad> quads, List<Sprite> sprites) {
        if (!(state.getBlock() instanceof net.minecraft.world.level.block.LeavesBlock) || quads.size() != 6) return false;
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
    private static final int ATLAS_WIDTH = 1024;

    /** 异步图标渲染的等待上限（帧）：超过这个帧数还没回读就把缺的图当透明，避免构建永远卡住。 */
    private static final int WAIT_FRAMES = 600;

    /** 编译结果：可直接内嵌进 HTML 的 JSON + 拼好的图集。 */
    public static final class Result {
        public final JsonObject json;
        public final BufferedImage atlas;

        Result(JsonObject json, BufferedImage atlas) {
            this.json = json;
            this.atlas = atlas;
        }
    }

    /** 一个待输出的四边形：4 个顶点的局部坐标与 sprite 局部 UV。 */
    static final class Quad {
        final float[] xyz = new float[12];
        final float[] uv = new float[8];
        float r;
        float g;
        float b;
        int sprite;
        BlockTintSource tintSource;
        float shade;
    }

    static final class Sprite {
        final BufferedImage image;
        final int w;
        final int h;
        /** 贴图里存在「半透明」像素（0 < alpha < 250），这类方块必须走半透明通道。 */
        final boolean semiTransparent;
        /**
         * 半透明像素占可见像素的比例足够高，才真的按混合通道画。
         *
         * <p>整机模型（神社这类）的贴图常常只有几百个抗锯齿边缘像素是半透明的，
         * 其余全是不透明；只要有一个半透明像素就整批丢进「不写深度」的混合通道，
         * 前后遮挡顺序全乱，会看到莫名其妙的黑洞和穿插。
         */
        final boolean blended;
        int x;
        int y;

        Sprite(BufferedImage image) {
            this.image = image;
            this.w = image.getWidth();
            this.h = image.getHeight();
            int[] counts = scanAlpha(image);
            this.semiTransparent = counts[0] > 0;
            this.blended = semiTransparent && counts[0] * 8 >= counts[1];
        }

        /** @return {半透明像素数, 可见像素数} */
        private static int[] scanAlpha(BufferedImage image) {
            int partial = 0;
            int visible = 0;
            for (int y = 0; y < image.getHeight(); y++) {
                for (int x = 0; x < image.getWidth(); x++) {
                    int alpha = (image.getRGB(x, y) >>> 24) & 0xFF;
                    if (alpha == 0) {
                        continue;
                    }
                    visible++;
                    if (alpha < 250) {
                        partial++;
                    }
                }
            }
            return new int[]{partial, visible};
        }
    }

    /** 图集：sprite → 序号，同时负责按需读图。 */
    static final class Atlas {
        final Map<TextureAtlasSprite, Integer> indices = new IdentityHashMap<>();
        final Map<Identifier, Integer> textures = new HashMap<>();
        final List<Sprite> sprites = new ArrayList<>();
        final StructureSprites lookup = new StructureSprites();
        final StructureMotion motion = new StructureMotion();
        int failed;

        /** 直接塞一张已经画好的图（方块实体六面渲染的结果）。 */
        int add(BufferedImage image) {
            sprites.add(new Sprite(image));
            return sprites.size() - 1;
        }

        /** 打包当前图集并回填每张 sprite 的格子位置；结构导出与离线测试共用同一入口。 */
        BufferedImage pack() {
            return packAtlas(sprites);
        }

        /**
         * 方块实体录到的贴图 + UV → 图集里的精灵序号，同时把 UV 改成该精灵内的 0~1。
         *
         * <p>箱子、床、旗帜、告示牌在 1.21 走动态图集（{@code textures/atlas/...}），
         * 资源包里没有拼好的整图，但录到的 UV 是图集坐标，可以按坐标反查精灵，
         * 再走和方块图集完全一样的「读源 PNG」路径。普通文件贴图的 UV 本来就是 0~1。
         */
        int resolve(Identifier texture, float[] uv) {
            if (!texture.getPath().startsWith("textures/atlas/")) {
                return indexOfTexture(texture);
            }
            TextureAtlasSprite sprite = lookup.find(texture, uv);
            if (sprite == null) {
                return -1;
            }
            int index = indexOf(sprite);
            remapLocal(sprite, uv);
            return index;
        }

        /** 图集坐标 → 精灵内 0~1；方块图集那条路用的是同一套换算。 */
        private static void remapLocal(TextureAtlasSprite sprite, float[] uv) {
            float du = sprite.getU1() - sprite.getU0();
            float dv = sprite.getV1() - sprite.getV0();
            if (du <= 1.0E-6F || dv <= 1.0E-6F) {
                return;
            }
            for (int i = 0; i < 4; i++) {
                uv[i * 2] = (uv[i * 2] - sprite.getU0()) / du;
                uv[i * 2 + 1] = (uv[i * 2 + 1] - sprite.getV0()) / dv;
            }
        }

        /**
         * 按贴图路径加一张图（非图集的普通文件贴图）。
         * 读不到时返回 -1，由调用方丢掉这批面片而不是铺洋红色。
         */
        int indexOfTexture(Identifier texture) {
            Integer existing = textures.get(texture);
            if (existing != null) {
                return existing;
            }
            BufferedImage image = readEntityTexture(texture);
            int index = -1;
            if (image == null) {
                failed++;
                if (failed <= 8) {
                    ExporterLog.LOG.warn("结构方块实体贴图读取失败：{}", texture);
                }
            } else {
                index = add(image);
            }
            textures.put(texture, index);
            return index;
        }

        /** RenderType 里存的已经是 {@code textures/xxx.png}，少数模组只给裸路径，补齐后再读。 */
        private static BufferedImage readEntityTexture(Identifier texture) {
            String normalized = texture.getPath();
            if (!normalized.startsWith("textures/")) {
                normalized = "textures/" + normalized;
            }
            if (!normalized.endsWith(".png")) {
                normalized += ".png";
            }
            BufferedImage image = readTexture(
                    Identifier.fromNamespaceAndPath(texture.getNamespace(), normalized));
            if (image == null && !normalized.equals(texture.getPath())) {
                image = readTexture(texture);
            }
            return image != null ? image : readRegisteredTexture(texture);
        }

    /** 自定义模型包可能只向纹理管理器注册皮肤。只读已有纹理，避免主动加载并缓存缺失占位图。 */
    private static BufferedImage readRegisteredTexture(Identifier key) {
        if (!com.mojang.blaze3d.systems.RenderSystem.isOnRenderThread()) return null;
        try {
            var manager = Minecraft.getInstance().getTextureManager();
            if (!(manager instanceof io.github.zgxhzhr.meowarchive.exporter.mixin.TextureManagerAccess access)) return null;
            var texture = access.meowarchive$textures().get(key);
            if (texture == null || texture == access.meowarchive$textures().get(net.minecraft.client.renderer.texture.MissingTextureAtlasSprite.getLocation())) return null;
            // 动态生成的皮肤保留 CPU 像素副本，直接复制；不使用会触发加载的 getTexture。
            if (texture instanceof net.minecraft.client.renderer.texture.DynamicTexture dynamic) {
                return copyDynamicPixels(dynamic);
            }
        } catch (RuntimeException | LinkageError e) {
            ExporterLog.LOG.debug("无法读取已注册的模型纹理 {}", key, e);
        }
        return null;
    }

    private static BufferedImage copyDynamicPixels(net.minecraft.client.renderer.texture.DynamicTexture dynamic) {
        try {
            var pixels = dynamic.getPixels();
            if (pixels == null || pixels.isClosed()) return null;
            int w = pixels.getWidth(), h = pixels.getHeight();
            if (w <= 0 || h <= 0 || w > 4096 || h > 4096 || (long) w * h > 4194304) return null;
            BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            boolean visible = false;
            for (int y = 0; y < h; y++) {
                for (int x = 0; x < w; x++) {
                    int argb = pixels.getPixel(x, y);
                    image.setRGB(x, y, argb);
                    if ((argb >>> 24) != 0) visible = true;
                }
            }
            return visible ? image : null;
        } catch (RuntimeException | LinkageError e) {
            ExporterLog.LOG.debug("动态纹理像素不可读", e);
            return null;
        }
    }


        int indexOf(TextureAtlasSprite sprite) {
            Integer existing = indices.get(sprite);
            if (existing != null) {
                return existing;
            }
            BufferedImage image = toImage(sprite);
            if (image == null) {
                failed++;
                if (failed <= 8) {
                    ExporterLog.LOG.warn("结构贴图读取失败：{}", spriteName(sprite));
                }
                image = placeholder();
            }
            int index = sprites.size();
            Sprite made = new Sprite(image);
            indices.put(sprite, index);
            sprites.add(made);
            try {
                motion.capture(index, StructureSprites.textureFile(sprite.atlasLocation(), sprite.contents().name()),
                        made.w, made.h, -1, 255);
            } catch (Throwable ignored) {
                // 原版动画元数据缺失时保留静态贴图
            }
            return index;
        }

        private static String spriteName(TextureAtlasSprite sprite) {
            try {
                return sprite.contents().name().toString();
            } catch (Throwable t) {
                return "<unknown>";
            }
        }

        private static BufferedImage placeholder() {
            BufferedImage image = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = image.createGraphics();
            try {
                g.setColor(new Color(0xFF00FF));
                g.fillRect(0, 0, 16, 16);
            } finally {
                g.dispose();
            }
            return image;
        }
    }

    private StructureModelBuilder() {
    }

    public static Build start(StructureData data) {
        return start(data, null);
    }

    /**
     * @param worldOrigin 选区在真实世界里的原点；非 null 时逐个读取客户端世界里真实的
     *                    方块实体来录制几何（多方块机器整机渲染只有真实例画得出来），
     *                    并把这些四边形作为「结构绝对坐标」写进 {@code extra}。
     *                    结构导出（虚空放置）传 null，保持按状态共享几何。
     */
    public static Build start(StructureData data, BlockPos worldOrigin) {
        return new Build(data, worldOrigin);
    }

    /** 不访问客户端模型、世界或离屏渲染器。无法还原的状态保留坐标和 NBT，并列入缺失清单。 */
    public static Result fromResources(StructureData data, ResourceProvider resources) {
        return new Build(data, null, resources, true).tick();
    }

    /** 一次异步图标渲染任务（交叉竖面两图 / 六面立方体六图）。回调可能来自后续帧。 */
    private static final class Pending {
        final BlockState state;
        final CompoundTag tag;
        final List<Quad> out;
        final TextureAtlasSprite particle;
        boolean cube;
        // 烘焙模型本身零面片（非缺失模型）：只尝试方块实体投影 / 交叉竖面，不补粒子外壳。
        boolean blank;
        BufferedImage[] images = new BufferedImage[6];
        int expected;
        int received;
        int frames;

        Pending(BlockState state, CompoundTag tag, List<Quad> out, TextureAtlasSprite particle) {
            this.state = state;
            this.tag = tag;
            this.out = out;
            this.particle = particle;
        }

        synchronized void set(int index, BufferedImage image) {
            images[index] = image;
            received++;
        }

        synchronized boolean isDone() {
            return received >= expected;
        }

        synchronized void forceFinish() {
            received = expected;
        }
    }

    /**
     * 构建状态机：{@link #tick()} 每帧推进一次，等异步图标回读时返回 null，
     * 全部状态处理完返回 {@link Result}。
     */
    public static final class Build {
        private final StructureData data;
        private final BlockPos worldOrigin;
        private final ResourceProvider resources;
        private final boolean resourcesOnly;
        private final JsonArray missingModels = new JsonArray();
        private int resourceModels;
        private final Atlas atlas = new Atlas();
        private final Map<Integer, CompoundTag> stateTags = new HashMap<>();
        private final List<List<Quad>> stateQuads = new ArrayList<>();
        private final List<Quad> extraQuads = new ArrayList<>();
        private final List<Quad> entityQuads = new ArrayList<>();
        /** 一次导出的实体预览：三维录制、主模型兜底、GeckoLib 适配与异步贴片都归它管。 */
        private StructureEntities previews;
        private final Set<Integer> hiddenCells = new HashSet<>();
        private final Set<Integer> fluidStateIndices = new HashSet<>();
        private final Map<String, Integer> fluidSpriteCache = new HashMap<>();
        private final JsonArray statesJson = new JsonArray();
        private int stateIndex;
        private Pending pending;

        Build(StructureData data, BlockPos worldOrigin) {
            this(data, worldOrigin, Minecraft.getInstance().getResourceManager(), false);
        }

        private Build(StructureData data, BlockPos worldOrigin, ResourceProvider resources, boolean resourcesOnly) {
            this.resourcesOnly = resourcesOnly;
            this.resources = resources;
            this.data = data;
            this.worldOrigin = worldOrigin;
            if (resourcesOnly) return;
            // 每种状态挑一份方块实体 NBT 当代表：模型几何按状态共享，做不到逐块贴不同内容
            for (Map.Entry<Integer, CompoundTag> entry : data.blockEntities.entrySet()) {
                int cell = entry.getKey();
                if (cell >= 0 && cell < data.cellCount()) {
                    stateTags.putIfAbsent(data.cell(cell), entry.getValue());
                }
            }
            captureSkullBlockEntities(data, atlas, extraQuads, hiddenCells);
            if (worldOrigin != null) {
                captureLiveBlockEntities(data, worldOrigin, atlas, extraQuads, hiddenCells);
            }
            // 实体预览独立初始化：capture 中途抛错时也要保留已创建的 StructureEntities 与已发起的
            // 异步贴片；有 pending 时由 tick() 的 pollIcons 继续等待，不提前打包、不重复 finish。
            try {
                previews = new StructureEntities(atlas);
                previews.capture(data, worldOrigin, extraQuads, entityQuads);
            } catch (Throwable t) {
                ExporterLog.LOG.warn("结构实体预览初始化失败: {}", t.toString());
            }
        }

        /** 推进一帧；还在等异步图标时返回 null，构建完成返回结果。 */
        public Result tick() {
            // 实体贴片走 GPU 异步回读：必须先等到图并放进图集，才能继续处理方块状态与打包。
            if (previews != null && !previews.pollIcons(WAIT_FRAMES)) {
                return null;
            }
            if (pending != null) {
                if (!pending.isDone()) {
                    pending.frames++;
                    if (pending.frames < WAIT_FRAMES) {
                        return null;
                    }
                    // 超时：没回读到的图按透明处理，继续往下走
                    pending.forceFinish();
                }
                Pending finished = pending;
                pending = null;
                if (!finishPending(finished)) {
                    pending = finished;
                    return null;
                }
                // 上一帧 beginState 已经往 stateQuads 里加过这一项，这里必须补上 statesJson，
                // 否则 finishBuild 遍历 stateQuads 时越界，整次结构导出失败、文件不落盘
                finishState(finished.state, finished.out);
                stateIndex++;
            }
            while (stateIndex < data.states.size()) {
                BlockState state = data.states.get(stateIndex);
                List<Quad> quads = new ArrayList<>();
                stateQuads.add(quads);
                Pending started = beginState(state, quads);
                if (started != null) {
                    pending = started;
                    if (!started.isDone()) {
                        return null;
                    }
                    // 回调当帧就同步回来了（渲染直接失败），不用等下一帧
                    pending = null;
                    if (!finishPending(started)) {
                        pending = started;
                        return null;
                    }
                }
                finishState(state, quads);
                stateIndex++;
            }
            return finishBuild();
        }

        private Pending beginState(BlockState state, List<Quad> quads) {
            if (resourcesOnly) {
                if (!appendResourceCube(state, quads)) missingModels.add(stateIndex);
                return null;
            }
            Minecraft mc = Minecraft.getInstance();
            BlockPos tintPos = mc.player == null ? BlockPos.ZERO
                    : BlockPos.containing(mc.player.position());
            if (!state.getFluidState().isEmpty()) {
                // 纯流体走逐格流体几何；含水方块仍要画自身模型，再额外叠加流体
                fluidStateIndices.add(stateIndex);
                if (StructureFluids.fluidOnly(state)) {
                    return null;
                }
            }
            BlockStateModel model = null;
            boolean skipRest = false;
            boolean blankModel = false;
            try {
                BlockStateModelSet models = modelSet(mc);
                model = models == null ? null : models.get(state);
                boolean missing = models != null && model == models.missingModel();
                if (missing && appendResourceCube(state, quads)) return null;
                if (model != null) {
                    RandomSource random = RandomSource.create(42L);
                    List<BlockStateModelPart> parts = new ArrayList<>();
                    model.collectParts(random, parts);
                    appendParts(mc, state, tintPos, parts, quads);
                    // 烘焙模型本身没有面片（且不是缺失模型）：游戏用空模型表示这格不画方块（如隐形光源）。
                    blankModel = !missing && quads.isEmpty();
                    // 方块实体渲染器画出来的几何（箱子、头颅、旗帜、告示牌、附魔台的书等）：
                    // 方块模型里没有这些面片，靠现场录制补进来；录制不到时下面再兜底。
                    // 刷怪笼笼体由方块模型绘制，展示生物另按生成数据分组录制并旋转。
                    if (!StructureSpawners.handles(state)) {
                        // 占位格仍可有独立的烘焙面片，只禁止额外补出实体或粒子方块。
                        skipRest = !appendBlockEntityGeometry(quads, state, stateTags.get(stateIndex), atlas);
                    }
                }
            } catch (RuntimeException | LinkageError t) {
                ExporterLog.LOG.warn("结构方块模型烘焙失败 {}: {}", state, t.toString());
                if (!appendResourceCube(state, quads) && quads.isEmpty()) missingModels.add(stateIndex);
                return null;
            }
            // 明确没有实体的部件在排队前就结束：保留已有烘焙面片，不补外壳也不计入缺模型。
            if (skipRest) return null;
            if (!quads.isEmpty() || appendResourceCube(state, quads)) return null;
            if (model == null) {
                missingModels.add(stateIndex);
                return null;
            }
            // 模型没有四边形、录制也失败：流体（水/岩浆）用流体静止贴图拼立方体并着色；
            // 旗帜/头颅这类不成块的整体走交叉竖面；其余交给方块实体渲染器
            // 六面离屏渲染；都不行才退回粒子图标
            boolean live = worldOrigin != null && stateTags.containsKey(stateIndex);
            if (live) {
                // 选区导出：这种方块的几何由真实方块实体那段单独提供，
                // 编一个假外形只会多出一堆方块壳
                return null;
            }
            Pending job = new Pending(state, stateTags.get(stateIndex), quads, particleSprite(model));
            job.blank = blankModel;
            if (prefersBillboard(state)) {
                startBillboard(job);
            } else {
                startCube(job);
            }
            return job;
        }

        /** 所有面都读到后才替换残缺模型。一次构建内按资源路径共享贴图。 */
        private boolean appendResourceCube(BlockState state, List<Quad> out) {
            if (state.hasBlockEntity() || !state.getFluidState().isEmpty()) return false;
            try {
                Identifier[] files = StructureCubeResources.faces(resources, state, CUBE_DIRECTIONS);
                if (files == null) return false;
                if (files.length == 0) return out.isEmpty();
                int[] indices = new int[files.length];
                for (int i = 0; i < files.length; i++) {
                    Identifier file = files[i];
                    Integer index = atlas.textures.get(file);
                    if (index == null) {
                        try (var in = resources.open(file)) {
                            BufferedImage image = ImageIO.read(in);
                            if (image == null) return false;
                            var animation = resources.getResourceOrThrow(file).metadata()
                                    .getSection(net.minecraft.client.resources.metadata.animation.AnimationMetadataSection.TYPE);
                            if (animation.isPresent()) {
                                var size = animation.get().calculateFrameSize(image.getWidth(), image.getHeight());
                                index = atlas.add(image.getSubimage(0, 0, size.width(), size.height()));
                                atlas.motion.add(index, image, animation.get(), size.width(), size.height(), -1, 255);
                            } else {
                                index = atlas.add(image);
                            }
                            atlas.textures.put(file, index);
                        }
                    }
                    if (index < 0) return false;
                    indices[i] = index;
                }
                out.clear();
                for (int i = 0; i < files.length; i++) appendCubeFace(out, i, indices[i], CUBE_SHADES[i]);
                resourceModels++;
                return true;
            } catch (java.io.IOException | RuntimeException e) {
                ExporterLog.LOG.debug("标准方块资源不可用 {}", state, e);
                return false;
            }
        }

        /** 逐格生成纯流体几何：水和岩浆交给浏览器模拟，其它模组流体仍在这里生成静态面片。 */
        private void appendFluidCells() {
            if (fluidStateIndices.isEmpty()) {
                return;
            }
            Set<Integer> motionStates = new HashSet<>();
            boolean waterRegistered = false;
            for (int si : fluidStateIndices) {
                BlockState state = data.states.get(si);
                FluidState fluidState = state.getFluidState();
                if (fluidState.isEmpty()) {
                    continue;
                }
                Fluid fluid = fluidState.getType();
                boolean water = fluid.isSame(Fluids.WATER);
                boolean lava = fluid.isSame(Fluids.LAVA);
                if (!water && !lava) {
                    continue;
                }
                int tint = Services.PLATFORM.fluidTint(fluid);
                if ((tint & 0xFFFFFF) == 0xFFFFFF) {
                    tint = -1;
                }
                if (water && tint < 0) {
                    tint = 0xFF3F76E4;
                }
                Identifier still = Services.PLATFORM.fluidStillTexture(fluid);
                if (still == null) {
                    still = StructureFluids.stillTexture(fluid);
                }
                Identifier sideTexture = Services.PLATFORM.fluidFlowingTexture(fluid);
                if (sideTexture == null || sideTexture.equals(still)) {
                    sideTexture = Identifier.fromNamespaceAndPath("minecraft", water ? "block/water_flow" : "block/lava_flow");
                }
                int topSprite = fluidSprite(still, tint, water, false);
                int sideSprite = fluidSprite(sideTexture, tint, water, true);
                if (topSprite < 0 || sideSprite < 0) {
                    continue;
                }
                if (state.is(net.minecraft.world.level.block.Blocks.BUBBLE_COLUMN)) {
                    atlas.motion.bubble = atlas.indexOfTexture(
                            Identifier.fromNamespaceAndPath("minecraft", "textures/particle/bubble.png"));
                }
                int level = !StructureFluids.fluidOnly(state) ? -1
                        : fluidState.isSource() ? 0
                        : fluidState.getAmount() == 8 ? 8 : 8 - fluidState.getAmount();
                atlas.motion.fluid(water ? "water" : "lava", si, level, topSprite, sideSprite);
                if (water) waterRegistered = true;
                motionStates.add(si);
            }
            if (!motionStates.isEmpty()) {
                atlas.motion.shapes(new FluidView(data));
                if (waterRegistered && data.states.stream().anyMatch(StructureFluids::waterOverlay)) {
                    atlas.motion.overlay = atlas.indexOfTexture(
                            Identifier.fromNamespaceAndPath("minecraft", "textures/block/water_overlay.png"));
                }
            }
            for (int cell : data.nonAirCells()) {
                int si = data.cell(cell);
                if (si < 0 || !fluidStateIndices.contains(si) || motionStates.contains(si)) {
                    continue;
                }
                int x = cell % data.sizeX;
                int z = (cell / data.sizeX) % data.sizeZ;
                int y = cell / (data.sizeX * data.sizeZ);
                BlockState state = data.states.get(si);
                FluidState fluidState = state.getFluidState();
                if (fluidState.isEmpty()) {
                    continue;
                }
                Fluid fluid = fluidState.getType();
                int tint = Services.PLATFORM.fluidTint(fluid);
                if ((tint & 0xFFFFFF) == 0xFFFFFF) {
                    tint = -1;
                }
                Identifier still = Services.PLATFORM.fluidStillTexture(fluid);
                if (still == null) {
                    still = Identifier.fromNamespaceAndPath(
                            BuiltInRegistries.FLUID.getKey(fluid).getNamespace(),
                            "block/" + BuiltInRegistries.FLUID.getKey(fluid).getPath() + "_still");
                }
                Identifier sideTexture = Services.PLATFORM.fluidFlowingTexture(fluid);
                if (sideTexture == null || sideTexture.equals(still)) {
                    sideTexture = still;
                }
                int topSprite = fluidSprite(still, tint, false, false);
                int sideSprite = fluidSprite(sideTexture, tint, false, false);
                if (topSprite < 0 || sideSprite < 0) {
                    continue;
                }
                boolean above = sameFluidCell(x, y + 1, z, fluid);
                float own = Math.max(1.0F / 16.0F, Math.min(1.0F, fluidState.getOwnHeight()));
                float height = above ? 1.0F : own;
                float[] corners = fluidCorners(x, y, z, fluid, height);
                boolean below = sameFluidCell(x, y - 1, z, fluid);
                if (!above && !isFullBlockAt(x, y + 1, z)) {
                    appendFluidFace(extraQuads, 0, x, y, z, height, 0.0F, topSprite, false, corners);
                }
                if (!below && !isFullBlockAt(x, y - 1, z)) {
                    appendFluidFace(extraQuads, 1, x, y, z, height, 0.0F, topSprite, false, corners);
                }
                appendFluidSide(x, y, z, fluid, 4, sideSprite, corners);
                appendFluidSide(x, y, z, fluid, 5, sideSprite, corners);
                appendFluidSide(x, y, z, fluid, 2, sideSprite, corners);
                appendFluidSide(x, y, z, fluid, 3, sideSprite, corners);
            }
        }

        private void appendFluidSide(int x, int y, int z, Fluid fluid, int faceIndex, int sprite,
                                     float[] corners) {
            int dx = faceIndex == 4 ? 1 : faceIndex == 5 ? -1 : 0;
            int dz = faceIndex == 2 ? 1 : faceIndex == 3 ? -1 : 0;
            if (sameFluidCell(x + dx, y, z + dz, fluid)) {
                return;
            }
            if (isFullBlockAt(x + dx, y, z + dz)) {
                return;
            }
            appendFluidFace(extraQuads, faceIndex, x, y, z, 1.0F, 0.0F, sprite, true, corners);
        }

        /** 水面四角高度，按原版 FluidRenderer 的加权平均规则计算，非固体邻格按 0 参与。 */
        private float[] fluidCorners(int x, int y, int z, Fluid fluid, float height) {
            float[] corners = new float[4];
            if (height >= 1.0F) {
                java.util.Arrays.fill(corners, 1.0F);
                return corners;
            }
            for (int cx = 0; cx <= 1; cx++) {
                for (int cz = 0; cz <= 1; cz++) {
                    int sx = cx == 0 ? -1 : 1;
                    int sz = cz == 0 ? -1 : 1;
                    float sideX = fluidHeightAt(x + sx, y, z, fluid);
                    float sideZ = fluidHeightAt(x, y, z + sz, fluid);
                    corners[cx * 2 + cz] = averageCornerHeight(height, sideX, sideZ,
                            x + sx, y, z + sz, fluid);
                }
            }
            return corners;
        }

        private float averageCornerHeight(float own, float sideA, float sideB,
                                          int diagX, int y, int diagZ, Fluid fluid) {
            if (sideA >= 1.0F && sideB >= 1.0F) {
                return 1.0F;
            }
            float sum = 0.0F;
            float weight = 0.0F;
            float[] acc = new float[2];
            if (sideA > 0.0F || sideB > 0.0F) {
                float diag = fluidHeightAt(diagX, y, diagZ, fluid);
                if (diag >= 1.0F) {
                    return 1.0F;
                }
                addWeightedHeight(acc, diag);
            }
            addWeightedHeight(acc, own);
            addWeightedHeight(acc, sideA);
            addWeightedHeight(acc, sideB);
            return acc[1] <= 0.0F ? own : acc[0] / acc[1];
        }

        private static void addWeightedHeight(float[] acc, float h) {
            if (h >= 0.8F) {
                acc[0] += h * 10.0F;
                acc[1] += 10.0F;
            } else if (h >= 0.0F) {
                acc[0] += h;
                acc[1] += 1.0F;
            }
        }

        /** 完整固体方块会把那一侧的流体面完全遮住；再画就会和固体表面共面闪烁。 */
        private boolean isFullBlockAt(int x, int y, int z) {
            if (x < 0 || y < 0 || z < 0 || x >= data.sizeX || y >= data.sizeY || z >= data.sizeZ) {
                return false;
            }
            int si = data.cellAt(x, y, z);
            if (si < 0 || si >= data.states.size()) {
                return false;
            }
            BlockState state = data.states.get(si);
            if (state.isAir()) {
                return false;
            }
            net.minecraft.world.phys.shapes.VoxelShape shape = state.getCollisionShape(
                    net.minecraft.world.level.EmptyBlockGetter.INSTANCE, BlockPos.ZERO);
            if (shape.isEmpty()) {
                return false;
            }
            return shape.min(net.minecraft.core.Direction.Axis.X) <= 0.001F
                    && shape.max(net.minecraft.core.Direction.Axis.X) >= 0.999F
                    && shape.min(net.minecraft.core.Direction.Axis.Y) <= 0.001F
                    && shape.max(net.minecraft.core.Direction.Axis.Y) >= 0.999F
                    && shape.min(net.minecraft.core.Direction.Axis.Z) <= 0.001F
                    && shape.max(net.minecraft.core.Direction.Axis.Z) >= 0.999F;
        }

        private float fluidHeightAt(int x, int y, int z, Fluid fluid) {
            if (x < 0 || y < 0 || z < 0 || x >= data.sizeX || y >= data.sizeY || z >= data.sizeZ) {
                return 0.0F;
            }
            int si = data.cellAt(x, y, z);
            if (si < 0 || si >= data.states.size()) {
                return 0.0F;
            }
            BlockState state = data.states.get(si);
            FluidState other = state.getFluidState();
            if (!other.isEmpty() && other.getType().isSame(fluid)) {
                if (sameFluidCell(x, y + 1, z, fluid)) {
                    return 1.0F;
                }
                return Math.max(1.0F / 16.0F, Math.min(1.0F, other.getOwnHeight()));
            }
            return state.isSolid() ? -1.0F : 0.0F;
        }

        private int fluidSprite(Identifier texture, int tint, boolean translucent, boolean nativeFrame) {
            String key = texture + "|" + tint + "|" + (translucent ? "t" : "o") + "|" + (nativeFrame ? "n" : "s");
            Integer cached = fluidSpriteCache.get(key);
            if (cached != null) {
                return cached;
            }
            BufferedImage image;
            try {
                image = nativeFrame
                        ? FluidIconRenderer.loadFlowIcon(texture, tint)
                        : FluidIconRenderer.loadStillIcon(texture, tint, 16);
            } catch (Throwable t) {
                image = null;
            }
            if (image == null) {
                fluidSpriteCache.put(key, -1);
                return -1;
            }
            if (translucent) {
                image = withOpacity(image, 158);
            }
            int index = atlas.add(image);
            try {
                String path = texture.getPath();
                if (!path.startsWith("textures/")) path = "textures/" + path;
                if (!path.endsWith(".png")) path += ".png";
                atlas.motion.capture(index, Identifier.fromNamespaceAndPath(texture.getNamespace(), path),
                        image.getWidth(), image.getHeight(), tint, translucent ? 158 : 255);
            } catch (Throwable ignored) {
                // 原版动画元数据缺失时保留静态贴图
            }
            fluidSpriteCache.put(key, index);
            return index;
        }

        private boolean sameFluidCell(int x, int y, int z, Fluid fluid) {
            if (x < 0 || y < 0 || z < 0 || x >= data.sizeX || y >= data.sizeY || z >= data.sizeZ) {
                return false;
            }
            int si = data.cellAt(x, y, z);
            if (si < 0 || si >= data.states.size()) {
                return false;
            }
            FluidState other = data.states.get(si).getFluidState();
            return !other.isEmpty() && other.getType().isSame(fluid);
        }

        private static BufferedImage withOpacity(BufferedImage source, int alpha) {
            BufferedImage target = new BufferedImage(source.getWidth(), source.getHeight(),
                    BufferedImage.TYPE_INT_ARGB);
            for (int py = 0; py < source.getHeight(); py++) {
                for (int px = 0; px < source.getWidth(); px++) {
                    int argb = source.getRGB(px, py);
                    int a = ((argb >>> 24) & 0xFF) * alpha / 255;
                    target.setRGB(px, py, (a << 24) | (argb & 0xFFFFFF));
                }
            }
            return target;
        }

        private void finishState(BlockState state, List<Quad> quads) {
            JsonObject stateJson = new JsonObject();
            stateJson.addProperty("id", state.toString());
            StructureNames.apply(stateJson, state);
            // 是否走半透明通道只看贴图本身：有半透明像素（玻璃、水、冰）才需要，
            // 树叶这类只有「全透明/不透明」的应该按镂空处理，否则会透视叠色
            boolean translucent = StructureFluids.fluidOnly(state)
                    && state.getFluidState().getType().isSame(Fluids.WATER);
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

        /**
         * 异步图标回读完毕：先把图拼进当前状态的面片。
         *
         * @return true 表示这个状态已收尾；false 表示交叉竖面没画出来，已转入六面立方体任务
         */
        private boolean finishPending(Pending job) {
            if (!job.cube) {
                if (appendBillboard(job.out, job.state, job.images[0], job.images[1], atlas)) {
                    return true;
                }
                startCube(job);
                if (!job.isDone()) {
                    return false;
                }
            }
            if (!appendBlockEntityCube(job.out, job.state, job.images, atlas) && !job.blank) {
                appendFallbackCube(job.out, job.particle, atlas);
            }
            return true;
        }

        private void startBillboard(Pending job) {
            job.cube = false;
            job.images = new BufferedImage[2];
            job.expected = 2;
            job.received = 0;
            renderBillboardFace(job, 0, Direction.SOUTH);
            renderBillboardFace(job, 1, Direction.EAST);
        }

        private static void renderBillboardFace(Pending job, int index, Direction face) {
            try {
                BlockIconRenderer.renderBillboardFaceAsync(job.state, BlockPos.ZERO, job.tag, FACE_SIZE,
                        face, image -> job.set(index, image));
            } catch (Throwable t) {
                ExporterLog.LOG.warn("结构图标渲染失败 {}: {}", job.state, t.toString());
                job.set(index, null);
            }
        }

        private void startCube(Pending job) {
            job.cube = true;
            job.images = new BufferedImage[CUBE_DIRECTIONS.length];
            job.expected = CUBE_DIRECTIONS.length;
            job.received = 0;
            for (int f = 0; f < CUBE_DIRECTIONS.length; f++) {
                renderCubeFace(job, f, CUBE_DIRECTIONS[f]);
            }
        }

        private static void renderCubeFace(Pending job, int index, Direction face) {
            try {
                BlockIconRenderer.renderCubeFaceAsync(job.state, BlockPos.ZERO, job.tag, FACE_SIZE,
                        face, image -> job.set(index, image));
            } catch (Throwable t) {
                ExporterLog.LOG.warn("结构方块实体渲染失败 {}: {}", job.state, t.toString());
                job.set(index, null);
            }
        }

        private void appendParts(Minecraft mc, BlockState state, BlockPos pos, List<BlockStateModelPart> parts,
                                 List<Quad> quads) {
            for (var part : parts) {
                if (part == null) continue;
                appendQuads(quads, part.getQuads(null), state, mc, pos, atlas);
                for (var direction : Direction.values()) {
                    appendQuads(quads, part.getQuads(direction), state, mc, pos, atlas);
                }
            }
        }

        // 按格查询动态模型，再按几何去重。一个状态可能既有填满的拐角，亦有缺角。
        // 变体只用于导出，不改变快照。邻居查询始终能读到原始方块状态。
        private Map<Integer, Integer> contextualModels(Minecraft mc, List<BlockState> palette) {
            if (mc == null) return Map.of();
            var models = modelSet(mc);
            if (models == null) return Map.of();
            var collectors = new java.lang.reflect.Method[data.states.size()];
            boolean any = false;
            for (int i = 0; i < collectors.length; i++) {
                var state = data.states.get(i);
                if (state.hasBlockEntity() || StructureFluids.fluidOnly(state)) continue;
                collectors[i] = ModelContextQuads.collector(models.get(state));
                any |= collectors[i] != null;
            }
            if (!any) return Map.of();
            var view = worldOrigin == null ? new StructureTintView(data) : mc.level;
            if (view == null) return Map.of();
            var origin = worldOrigin == null ? data.tintOrigin : worldOrigin;
            var variants = new HashMap<Integer, List<Integer>>();
            var result = new HashMap<Integer, Integer>();
            for (int cell : data.nonAirCells()) {
                int base = data.cell(cell);
                if (base < 0 || collectors[base] == null || hiddenCells.contains(cell)) continue;
                var state = data.states.get(base);
                var pos = origin.offset(cell % data.sizeX, cell / (data.sizeX * data.sizeZ), cell / data.sizeX % data.sizeZ);
                var quads = new ArrayList<Quad>();
                try {
                    var parts = ModelContextQuads.capture(collectors[base], models.get(state), view, state, pos);
                    appendParts(mc, state, pos, parts, quads);
                } catch (ReflectiveOperationException | RuntimeException | LinkageError failure) {
                    collectors[base] = null;
                    ExporterLog.LOG.debug("结构动态模型无法按邻居展开 {}", state, failure);
                    continue;
                }
                if (quads.isEmpty() || sameGeometry(stateQuads.get(base), quads)) continue;
                var indices = variants.computeIfAbsent(base, k -> new ArrayList<>());
                int index = -1;
                for (int variant : indices) {
                    if (sameGeometry(stateQuads.get(variant), quads)) {
                        index = variant;
                        break;
                    }
                }
                if (index < 0) {
                    index = palette.size();
                    palette.add(state);
                    indices.add(index);
                    stateQuads.add(quads);
                    finishState(state, quads);
                    atlas.motion.alias(base, index);
                }
                result.put(cell, index);
            }
            if (!result.isEmpty()) ExporterLog.LOG.debug("结构 {} 按邻居烘焙 {} 格，新增 {} 种几何",
                    data.id, result.size(), palette.size() - data.states.size());
            return result;
        }

        private Result finishBuild() {
            Minecraft mc = resourcesOnly ? null : Minecraft.getInstance();
            // 兜底：正常由 tick() 等到贴片回读后再进入这里；确保贴片图在打包前已全部进图集。
            if (previews != null) {
                previews.finishIcons();
            }
            var palette = new ArrayList<>(data.states);
            var contextual = contextualModels(mc, palette);
            appendFluidCells();
            Map<StructureSpawners.Key, StructureSpawners.Group> spawners = resourcesOnly ? Map.of()
                    : StructureSpawners.collect(data, mc.level == null ? 0 : mc.level.getGameTime());
            Map<StructureSpawners.Key, List<Quad>> displays = new java.util.LinkedHashMap<>();
            spawners.forEach((key, group) -> {
                List<Quad> display = new ArrayList<>();
                appendBlockEntityGeometry(display, key.state(), group.tag(), atlas);
                if (!display.isEmpty()) displays.put(key, display);
            });
            BufferedImage atlasImage = packAtlas(atlas.sprites);
            displays.forEach((key, display) -> {
                JsonArray q = new JsonArray(), alpha = new JsonArray();
                appendQuadList(display, q, alpha, atlasImage, atlas);
                atlas.motion.spawner(spawners.get(key).offsets(), key.speed(), key.delay(), q, alpha);
            });
            ExporterLog.LOG.info("结构 {}：{} 个状态，{} 张贴图，图集 {}x{}{}", data.id,
                    data.states.size(), atlas.sprites.size(), atlasImage.getWidth(),
                    atlasImage.getHeight(),
                    atlas.failed > 0 ? "，读取失败 " + atlas.failed + " 张" : "");
            // 图集排好之后才知道每张 sprite 的格子位置，这时再把 UV 换算成图集坐标
            var tints = new StructureTints[stateQuads.size()];
            var tintView = mc == null ? null : data.tintBiomes == null ? mc.level : new StructureTintView(data);
            for (int i = 0; i < stateQuads.size(); i++) {
                JsonArray quadsJson = new JsonArray();
                JsonArray alphaJson = new JsonArray();
                for (Quad quad : stateQuads.get(i)) {
                    Sprite sprite = atlas.sprites.get(quad.sprite);
                    if (sprite == null) {
                        continue;
                    }
                    if (quad.tintSource != null && tintView != null) {
                        if (tints[i] == null) tints[i] = new StructureTints(palette.get(i), i, statesJson);
                        int offset = (sprite.semiTransparent ? alphaJson : quadsJson).size() + 20;
                        tints[i].add(quad.tintSource, sprite.semiTransparent, offset, quad.shade);
                    }
                    if (sprite.semiTransparent) {
                        appendQuadJson(alphaJson, quad, sprite, atlasImage);
                    } else {
                        appendQuadJson(quadsJson, quad, sprite, atlasImage);
                    }
                }
                statesJson.get(i).getAsJsonObject().add("q", quadsJson);
                if (!alphaJson.isEmpty()) {
                    statesJson.get(i).getAsJsonObject().add("qAlpha", alphaJson);
                }
            }

            // 真实方块实体几何：绝对坐标，前端只画一份；按贴图是否半透明分两个通道
            JsonArray extraJson = new JsonArray();
            JsonArray extraAlphaJson = new JsonArray();
            appendQuadList(extraQuads, extraJson, extraAlphaJson, atlasImage, atlas);
            JsonArray entityJson = new JsonArray();
            JsonArray entityAlphaJson = new JsonArray();
            appendQuadList(entityQuads, entityJson, entityAlphaJson, atlasImage, atlas);

            new StructureParts(statesJson).hideCopies(data, hiddenCells);
            var tintOrigin = worldOrigin != null ? worldOrigin : data.tintOrigin;
            var tintPos = new BlockPos.MutableBlockPos();
            FluidView snapshotView = new FluidView(data);
            boolean[] sampledProperties = new boolean[palette.size()];
            JsonArray blocksJson = new JsonArray();
            TerrainTiles tiles = data.terrainRegion ? new TerrainTiles(data.sizeX, data.sizeY, data.sizeZ) : null;
            for (int cell : data.nonAirCells()) {
                int state = data.cell(cell);
                if (state < 0) {
                    continue;
                }
                int x = cell % data.sizeX;
                int rest = cell / data.sizeX;
                int z = rest % data.sizeZ;
                int y = rest / data.sizeZ;
                if (!contextual.isEmpty()) state = contextual.getOrDefault(cell, state);
                if (!sampledProperties[state]) {
                    sampledProperties[state] = true;
                    addStateProperties(statesJson.get(state).getAsJsonObject(), palette.get(state),
                            snapshotView, new BlockPos(x, y, z));
                }
                if (tints[state] != null) {
                    tintPos.setWithOffset(tintOrigin, x, y, z);
                    int baseState = state;
                    state = tints[state].at(tintView, tintPos);
                    if (state != baseState) atlas.motion.alias(baseState, state);
                }
                if (tiles != null) {
                    tiles.add(x, y, z, state, !hiddenCells.isEmpty() && hiddenCells.contains(cell));
                    continue;
                }
                JsonArray block = new JsonArray();
                block.add(x);
                block.add(y);
                block.add(z);
                block.add(state);
                if (hiddenCells.contains(cell)) {
                    // 真实方块实体或相邻主格已经绘制完整模型。保留本格的状态、拾取和碰撞。
                    block.add(1);
                }
                blocksJson.add(block);
            }

            JsonObject root = new JsonObject();
            root.addProperty("id", data.id.toString());
            if (resourcesOnly) root.addProperty("resourcesOnly", true);
            if (!missingModels.isEmpty()) root.add("missingModels", missingModels);
            if (resourceModels > 0) root.addProperty("resourceModels", resourceModels);
            if (data.templateSource != null) root.add("templateSource", data.templateSource);
            if (data.generation != null) root.add("generation", data.generation);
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
            if (data.skyProfile != null) sky.add("profile", SkyEffects.resolve(data.skyProfile, resources));
            addSkyTexture(sky, resources, "sun", "celestial/sun.png");
            addSkyTexture(sky, resources, "moon", "celestial/moon/full_moon.png");
            if (sky.entrySet().size() != 0) root.add("sky", sky);
            root.add("states", statesJson);
            if (tiles != null) root.add("terrainTiles", tiles.finish());
            else root.add("blocks", blocksJson);
            if (!extraJson.isEmpty() || !extraAlphaJson.isEmpty()) {
                root.add("extra", extraJson);
                root.add("extraAlpha", extraAlphaJson);
            }
            if (!entityJson.isEmpty() || !entityAlphaJson.isEmpty()) {
                root.add("entityExtra", entityJson);
                root.add("entityAlpha", entityAlphaJson);
            }

            JsonObject blockEntities = new JsonObject();
            for (Map.Entry<Integer, CompoundTag> entry : data.blockEntities.entrySet()) {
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
                if (data.terrainRegion) {
                    var source = data.meta.getAsJsonObject("terrainSource");
                    if (source != null && source.has("previewEntityStart")
                            && entities.size() >= source.get("previewEntityStart").getAsInt())
                        entity.addProperty("preview", true);
                }
                JsonArray pos = new JsonArray();
                pos.add(round((float) snap.x));
                pos.add(round((float) snap.y));
                pos.add(round((float) snap.z));
                entity.add("pos", pos);
                // 空数组表示未录到模型，旧版没有 box 字段。
                entity.add("box", previews == null ? new JsonArray() : previews.bounds(snap));
                entity.addProperty("nbt", snap.nbt);
                entities.add(entity);
            }
            root.add("entities", entities);
            // 贴片 UV 依赖图集排版后的格子位置，只能在 packAtlas 之后写。
            if (previews != null) {
                previews.writeSprites(root, atlasImage);
            }
            // 群系/维度把定义与色卡一起塞进预览数据，页面左侧直接展示
            if (data.meta != null) {
                root.add("meta", data.meta);
            }
            if (data.colors != null) {
                root.add("colors", data.colors);
            }
            if (data.terrainMissing) {
                root.addProperty("terrainMissing", true);
            }
            atlas.motion.write(root, index -> {
                Sprite sprite = index >= 0 && index < atlas.sprites.size() ? atlas.sprites.get(index) : null;
                JsonArray tile = new JsonArray();
                if (sprite == null) {
                    tile.add(0);
                    tile.add(0);
                    tile.add(1);
                    tile.add(1);
                } else {
                    tile.add(sprite.x);
                    tile.add(sprite.y);
                    tile.add(sprite.w);
                    tile.add(sprite.h);
                }
                return tile;
            });
            return new Result(root, atlasImage);
        }
    }

    private static BlockStateModelSet modelSet(Minecraft mc) {
        try {
            return mc.getModelManager().getBlockStateModelSet();
        } catch (Throwable t) {
            return null;
        }
    }

    private static TextureAtlasSprite particleSprite(BlockStateModel model) {
        try {
            Material.Baked material = model == null ? null : model.particleMaterial();
            return material == null ? null : material.sprite();
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 逐个读取选区里真实的方块实体，录下渲染器画出的几何，并换算到结构坐标系。
     *
     * <p>多方块机器（整座神社）的方块本身只有草和祭坛，外观全靠方块实体渲染器
     * 在渲染阶段整机画出来；用「状态 + NBT 复刻一个副本」录制会缺运行态字段
     * （例如祭坛的 IsRender），所以选区导出直接画世界里那一个真实例。
     *
     * @param hidden 录到几何的格子，前端不再按状态模型重复铺设
     */
    /** 附录：把任意一组四边形写成前端图集 UV 数据。 */
    private static void appendQuadList(List<Quad> quads, JsonArray opaque, JsonArray alpha,
                                       BufferedImage atlasImage, Atlas atlas) {
        for (Quad quad : quads) {
            Sprite sprite = atlas.sprites.get(quad.sprite);
            if (sprite == null) {
                continue;
            }
            JsonArray target = sprite.blended && quadBlended(sprite, quad.uv, atlasImage)
                    ? alpha : opaque;
            for (int v = 0; v < 4; v++) {
                target.add(round(quad.xyz[v * 3]));
                target.add(round(quad.xyz[v * 3 + 1]));
                target.add(round(quad.xyz[v * 3 + 2]));
                target.add(round((sprite.x + quad.uv[v * 2] * sprite.w) / atlasImage.getWidth()));
                target.add(round((sprite.y + quad.uv[v * 2 + 1] * sprite.h) / atlasImage.getHeight()));
            }
            target.add(round(quad.r));
            target.add(round(quad.g));
            target.add(round(quad.b));
        }
    }

    /**
     * 头颅贴图/旋转取决于各自方块实体的 NBT，不能按方块状态共用一份代表几何，
     * 否则同旋转的不同头颅会共用同一张皮肤。逐格按自己的 NBT 录制。
     */
    private static final Map<String, BufferedImage> SKIN_CACHE = new HashMap<>();

    /** 从 1.20.5+ 的 profile 组件里解出皮肤纹理 URL 的 hash；旧 Owner 格式也兼容。 */
    private static String playerSkinHash(CompoundTag tag) {
        try {
            CompoundTag profile = tag.getCompound("profile").orElse(null);
            if (profile == null) {
                profile = tag.getCompound("Owner").orElse(null);
            }
            if (profile == null) {
                profile = tag.getCompound("SkullOwner").orElse(null);
            }
            if (profile == null) {
                return null;
            }
            net.minecraft.nbt.ListTag props = profile.getList("properties").orElse(null);
            if (props == null) {
                return null;
            }
            for (int i = 0; i < props.size(); i++) {
                CompoundTag prop = props.getCompound(i).orElse(null);
                if (prop == null || !"textures".equals(prop.getStringOr("name", ""))) {
                    continue;
                }
                String value = prop.getStringOr("value", "");
                if (value.isEmpty()) {
                    continue;
                }
                String json = new String(Base64.getDecoder().decode(value), java.nio.charset.StandardCharsets.UTF_8);
                JsonObject root = JsonParser.parseString(json).getAsJsonObject();
                JsonObject skin = root.getAsJsonObject("textures");
                if (skin == null || !skin.has("SKIN")) {
                    continue;
                }
                String url = skin.getAsJsonObject("SKIN").get("url").getAsString();
                int slash = url.lastIndexOf('/');
                return slash >= 0 ? url.substring(slash + 1) : url;
            }
        } catch (Throwable ignored) {
            // 解析失败就当没有自定义皮肤
        }
        return null;
    }

    /** 下载并缓存 Mojang 皮肤；离线/失败返回 null。 */
    private static BufferedImage loadPlayerSkin(String hash) {
        BufferedImage cached = SKIN_CACHE.get(hash);
        if (cached != null) {
            return cached;
        }
        try {
            Path dir = Path.of(System.getProperty("java.io.tmpdir"), "meowarchive-skins");
            Path file = dir.resolve(hash + ".png");
            BufferedImage image = null;
            if (Files.isRegularFile(file)) {
                image = ImageIO.read(file.toFile());
            }
            if (image == null) {
                Files.createDirectories(dir);
                java.net.URLConnection conn = java.net.URI.create(
                        "http://textures.minecraft.net/texture/" + hash).toURL().openConnection();
                conn.setConnectTimeout(4000);
                conn.setReadTimeout(8000);
                try (java.io.InputStream in = conn.getInputStream()) {
                    image = ImageIO.read(in);
                }
                if (image != null) {
                    ImageIO.write(image, "png", file.toFile());
                }
            }
            if (image != null) {
                SKIN_CACHE.put(hash, image);
            }
            return image;
        } catch (Throwable t) {
            ExporterLog.LOG.debug("头颅皮肤下载失败 {}: {}", hash, t.toString());
            return null;
        }
    }

    /** 自定义 player_head 的 8×8×8 头颅立方体（含帽子层）；按方块状态旋转并放到格子坐标。 */
    private static boolean appendCustomPlayerHead(BlockState state, CompoundTag tag, Atlas atlas,
                                                 List<Quad> out, int bx, int by, int bz) {
        if (!(state.getBlock() instanceof AbstractSkullBlock skull)
                || !(skull.getType() instanceof SkullBlock.Types)
                || skull.getType() != SkullBlock.Types.PLAYER) {
            return false;
        }
        if (!state.hasProperty(SkullBlock.ROTATION)) {
            return false;
        }
        String hash = playerSkinHash(tag);
        if (hash == null) {
            return false;
        }
        BufferedImage skin = loadPlayerSkin(hash);
        if (skin == null) {
            return false;
        }
        int sprite = atlas.add(skin);
        int rotation = state.getValue(SkullBlock.ROTATION);
        double angle = Math.toRadians(-rotation * 22.5D);
        float cs = (float) Math.cos(angle);
        float sn = (float) Math.sin(angle);
        float texW = skin.getWidth();
        float texH = skin.getHeight();
        // 顺序与 CUBE_FACES 一致：UP, DOWN, SOUTH, NORTH, EAST, WEST
        int[][] base = {
                {8, 0, 16, 8}, {16, 0, 24, 8}, {8, 8, 16, 16},
                {24, 8, 32, 16}, {16, 8, 24, 16}, {0, 8, 8, 16}
        };
        int[][] hat = {
                {40, 0, 48, 8}, {48, 0, 56, 8}, {40, 8, 48, 16},
                {56, 8, 64, 16}, {48, 8, 56, 16}, {32, 8, 40, 16}
        };
        boolean hasHat = skin.getWidth() >= 64 && skin.getHeight() >= 64;
        for (int layer = 0; layer < (hasHat ? 2 : 1); layer++) {
            float inflate = layer == 0 ? 0.0F : 0.01F;
            float x0 = 0.25F - inflate, x1 = 0.75F + inflate;
            float y0 = 0.0F - inflate, y1 = 0.5F + inflate;
            float z0 = 0.25F - inflate, z1 = 0.75F + inflate;
            int[][] regions = layer == 0 ? base : hat;
            for (int faceIndex = 0; faceIndex < 6; faceIndex++) {
                float[][] face = CUBE_FACES[faceIndex];
                int[] region = regions[faceIndex];
                float u0 = region[0] / texW, v0 = region[1] / texH;
                float u1 = region[2] / texW, v1 = region[3] / texH;
                Quad quad = new Quad();
                for (int v = 0; v < 4; v++) {
                    float px = x0 + face[v][0] * (x1 - x0);
                    float py = y0 + face[v][1] * (y1 - y0);
                    float pz = z0 + face[v][2] * (z1 - z0);
                    float dx = px - 0.5F;
                    float dz = pz - 0.5F;
                    float rx = 0.5F + dx * cs + dz * sn;
                    float rz = 0.5F - dx * sn + dz * cs;
                    quad.xyz[v * 3] = bx + rx;
                    quad.xyz[v * 3 + 1] = by + py;
                    quad.xyz[v * 3 + 2] = bz + rz;
                    quad.uv[v * 2] = u0 + face[v][3] * (u1 - u0);
                    quad.uv[v * 2 + 1] = v0 + face[v][4] * (v1 - v0);
                }
                float shade = CUBE_SHADES[faceIndex];
                quad.r = shade;
                quad.g = shade;
                quad.b = shade;
                quad.sprite = sprite;
                out.add(quad);
            }
        }
        return true;
    }

    private static void captureSkullBlockEntities(StructureData data, Atlas atlas,
                                                  List<Quad> out, Set<Integer> hidden) {
        int captured = 0;
        for (Map.Entry<Integer, CompoundTag> entry : data.blockEntities.entrySet()) {
            int cell = entry.getKey();
            if (cell < 0 || cell >= data.cellCount()) {
                continue;
            }
            int stateIndex = data.cell(cell);
            if (stateIndex < 0 || stateIndex >= data.states.size()) {
                continue;
            }
            BlockState state = data.states.get(stateIndex);
            if (!(state.getBlock() instanceof AbstractSkullBlock)) {
                continue;
            }
            int x = cell % data.sizeX;
            int z = (cell / data.sizeX) % data.sizeZ;
            int y = cell / (data.sizeX * data.sizeZ);
            try {
                if (appendCustomPlayerHead(state, entry.getValue(), atlas, out, x, y, z)) {
                    hidden.add(cell);
                    captured++;
                    continue;
                }
                List<BlockEntityModelCapture.Quad> quads = BlockEntityModelCapture.capture(state, entry.getValue());
                int added = 0;
                for (BlockEntityModelCapture.Quad source : quads) {
                    Quad quad = new Quad();
                    for (int v = 0; v < 4; v++) {
                        quad.xyz[v * 3] = source.xyz[v * 3] + x;
                        quad.xyz[v * 3 + 1] = source.xyz[v * 3 + 1] + y;
                        quad.xyz[v * 3 + 2] = source.xyz[v * 3 + 2] + z;
                    }
                    System.arraycopy(source.uv, 0, quad.uv, 0, quad.uv.length);
                    int sprite = atlas.resolve(source.texture, quad.uv);
                    if (sprite < 0) {
                        continue;
                    }
                    quad.r = source.r;
                    quad.g = source.g;
                    quad.b = source.b;
                    quad.sprite = sprite;
                    out.add(quad);
                    added++;
                }
                if (added > 0) {
                    hidden.add(cell);
                    captured++;
                }
            } catch (Throwable t) {
                ExporterLog.LOG.debug("头颅方块实体录制失败 {}: {}", cell, t.toString());
            }
        }
        if (captured > 0) {
            ExporterLog.LOG.info("头颅逐格录制：{} 个", captured);
        }
    }

    private static void captureLiveBlockEntities(StructureData data, BlockPos origin, Atlas atlas,
                                                 List<Quad> out, Set<Integer> hidden) {
        var level = Minecraft.getInstance().level;
        if (level == null) {
            return;
        }
        int captured = 0;
        int empty = 0;
        for (Map.Entry<Integer, CompoundTag> entry : data.blockEntities.entrySet()) {
            int cell = entry.getKey();
            if (cell < 0 || cell >= data.cellCount() || hidden.contains(cell)) {
                continue;
            }
            int x = cell % data.sizeX;
            int z = (cell / data.sizeX) % data.sizeZ;
            int y = cell / (data.sizeX * data.sizeZ);
            try {
                var blockEntity = level.getBlockEntity(origin.offset(x, y, z));
                List<BlockEntityModelCapture.Quad> quads = BlockEntityModelCapture.capture(blockEntity);
                int added = 0;
                for (BlockEntityModelCapture.Quad source : quads) {
                    Quad quad = new Quad();
                    for (int v = 0; v < 4; v++) {
                        quad.xyz[v * 3] = source.xyz[v * 3] + x;
                        quad.xyz[v * 3 + 1] = source.xyz[v * 3 + 1] + y;
                        quad.xyz[v * 3 + 2] = source.xyz[v * 3 + 2] + z;
                    }
                    System.arraycopy(source.uv, 0, quad.uv, 0, quad.uv.length);
                    int sprite = atlas.resolve(source.texture, quad.uv);
                    if (sprite < 0) {
                        continue;
                    }
                    quad.r = source.r;
                    quad.g = source.g;
                    quad.b = source.b;
                    quad.sprite = sprite;
                    out.add(quad);
                    added++;
                }
                if (added > 0) {
                    hidden.add(cell);
                    captured++;
                } else {
                    empty++;
                }
            } catch (Throwable t) {
                empty++;
                ExporterLog.LOG.debug("选区方块实体录制失败 {}: {}", origin.offset(x, y, z), t.toString());
            }
        }
        ExporterLog.LOG.info("选区方块实体录制：{} 个有几何，{} 个没有（共 {} 个方块实体，{} 条面片）",
                captured, empty, data.blockEntities.size(), out.size());
    }

    private static void appendQuadJson(JsonArray out, Quad quad, Sprite sprite, BufferedImage atlasImage) {
        for (int v = 0; v < 4; v++) {
            out.add(round(quad.xyz[v * 3]));
            out.add(round(quad.xyz[v * 3 + 1]));
            out.add(round(quad.xyz[v * 3 + 2]));
            out.add(round((sprite.x + quad.uv[v * 2] * sprite.w) / atlasImage.getWidth()));
            out.add(round((sprite.y + quad.uv[v * 2 + 1] * sprite.h) / atlasImage.getHeight()));
        }
        out.add(round(quad.r));
        out.add(round(quad.g));
        out.add(round(quad.b));
    }

    /** 只比几何本身（顶点、UV、贴图），颜色可能随坐标变化，不算差异。 */
    private static boolean sameGeometry(List<Quad> a, List<Quad> b) {
        if (a.size() != b.size()) {
            return false;
        }
        for (int i = 0; i < a.size(); i++) {
            Quad p = a.get(i);
            Quad q = b.get(i);
            if (p.sprite != q.sprite) {
                return false;
            }
            for (int k = 0; k < 12; k++) {
                if (Math.abs(p.xyz[k] - q.xyz[k]) > 1.0E-3F) {
                    return false;
                }
            }
            for (int k = 0; k < 8; k++) {
                if (Math.abs(p.uv[k] - q.uv[k]) > 1.0E-3F) {
                    return false;
                }
            }
        }
        return true;
    }

    private static void appendQuads(List<Quad> out, List<BakedQuad> quads, BlockState state,
                                    Minecraft mc, BlockPos tintPos, Atlas atlas) {
        if (quads == null || quads.isEmpty()) {
            return;
        }
        for (BakedQuad quad : quads) {
            appendQuad(out, quad, state, mc, tintPos, atlas);
        }
    }

    private static void appendQuad(List<Quad> out, BakedQuad quad, BlockState state, Minecraft mc,
                                   BlockPos tintPos, Atlas atlas) {
        BakedQuad.MaterialInfo info = quad.materialInfo();
        TextureAtlasSprite sprite = info == null ? null : info.sprite();
        if (sprite == null) {
            return;
        }
        int tint = 0xFFFFFF;
        BlockTintSource tintSource = null;
        if (info.tintIndex() >= 0) {
            try {
                BlockTintSource source = mc.getBlockColors().getTintSource(state, info.tintIndex());
                if (source != null) {
                    tintSource = source;
                    int color = mc.level != null ? source.colorInWorld(state, mc.level, tintPos)
                            : source.color(state);
                    if (color != -1) {
                        tint = color & 0xFFFFFF;
                    }
                }
            } catch (Throwable ignored) {
                // 取不到染色就按白色
            }
        }
        float shade = shadeOf(quad.direction());
        Quad target = new Quad();
        target.tintSource = tintSource;
        target.shade = shade;
        target.r = ((tint >> 16) & 0xFF) / 255.0F * shade;
        target.g = ((tint >> 8) & 0xFF) / 255.0F * shade;
        target.b = (tint & 0xFF) / 255.0F * shade;
        target.sprite = atlas.indexOf(sprite);
        for (int i = 0; i < 4; i++) {
            Vector3fc position = quad.position(i);
            target.xyz[i * 3] = position.x();
            target.xyz[i * 3 + 1] = position.y();
            target.xyz[i * 3 + 2] = position.z();
            long packed = quad.packedUV(i);
            target.uv[i * 2] = UVPair.unpackU(packed);
            target.uv[i * 2 + 1] = UVPair.unpackV(packed);
        }
        normalizeUv(sprite, target.uv);
        if (!UV_LOGGED) {
            UV_LOGGED = true;
            ExporterLog.LOG.info("结构 UV 采样：state={} 原始uv=[{},{},{},{}] sprite=({}..{}, {}..{})",
                    state, target.uv[0], target.uv[2], target.uv[4], target.uv[6],
                    sprite.getU0(), sprite.getU1(), sprite.getV0(), sprite.getV1());
        }
        out.add(target);
    }

    /**
     * 不同版本 / 不同模组的 BakedQuad 有两种 UV：sprite 局部 0~1，或者直接是原版图集 UV。
     * 判断依据是四个顶点是否都落在该 sprite 在图集里的范围内；是的话先归一化回 0~1，
     * 否则按局部 UV 直接用。不做这一步，图集 UV 会被当成 0~1 再压一遍，整张贴图缩成一个像素。
     */
    private static boolean UV_LOGGED;

    private static void normalizeUv(TextureAtlasSprite sprite, float[] uv) {
        float u0 = sprite.getU0();
        float u1 = sprite.getU1();
        float v0 = sprite.getV0();
        float v1 = sprite.getV1();
        float du = u1 - u0;
        float dv = v1 - v0;
        if (du <= 1.0E-6F || dv <= 1.0E-6F) {
            return;
        }
        for (int i = 0; i < 4; i++) {
            float u = uv[i * 2];
            float v = uv[i * 2 + 1];
            if (u < u0 - 1.0E-4F || u > u1 + 1.0E-4F || v < v0 - 1.0E-4F || v > v1 + 1.0E-4F) {
                return;
            }
        }
        for (int i = 0; i < 4; i++) {
            uv[i * 2] = (uv[i * 2] - u0) / du;
            uv[i * 2 + 1] = (uv[i * 2 + 1] - v0) / dv;
        }
    }

    /** 立方体六个面：顶点按「本面平面内的 U/V」排好，顺序与 {@link #CUBE_FACES} 一致。 */
    private static final Direction[] CUBE_DIRECTIONS = {
            Direction.UP, Direction.DOWN, Direction.SOUTH, Direction.NORTH, Direction.EAST,
            Direction.WEST
    };

    private static final float[][][] CUBE_FACES = {
            {{0, 1, 0, 0, 0}, {0, 1, 1, 0, 1}, {1, 1, 1, 1, 1}, {1, 1, 0, 1, 0}},
            {{0, 0, 1, 0, 0}, {0, 0, 0, 0, 1}, {1, 0, 0, 1, 1}, {1, 0, 1, 1, 0}},
            {{0, 0, 1, 0, 1}, {1, 0, 1, 1, 1}, {1, 1, 1, 1, 0}, {0, 1, 1, 0, 0}},
            {{1, 0, 0, 0, 1}, {0, 0, 0, 1, 1}, {0, 1, 0, 1, 0}, {1, 1, 0, 0, 0}},
            {{1, 0, 1, 0, 1}, {1, 0, 0, 1, 1}, {1, 1, 0, 1, 0}, {1, 1, 1, 0, 0}},
            {{0, 0, 0, 0, 1}, {0, 0, 1, 1, 1}, {0, 1, 1, 1, 0}, {0, 1, 0, 0, 0}},
    };

    /** 每个面的明暗系数，按 UP/DOWN/SOUTH/NORTH/EAST/WEST 排列。 */
    private static final float[] CUBE_SHADES = {1.0F, 0.5F, 0.8F, 0.8F, 0.6F, 0.6F};

    /** 立方体单面的像素尺寸：告示牌文字要看得清，又不能把图集撑爆。 */
    private static final int FACE_SIZE = 64;

    /**
     * 录制方块实体渲染器实际画出的几何：位置已经在方块局部 0~1 空间，UV 是各自贴图的 0~1。
     * 贴图读不到的面片直接丢弃（例如容器里物品用的动态方块图集），不影响其余部分。
     * @return 仅当方块明确不为该部件创建实体时返回 false，禁止后续补画。
     */
    private static boolean appendBlockEntityGeometry(List<Quad> out, BlockState state, CompoundTag tag,
                                                     Atlas atlas) {
        List<BlockEntityModelCapture.Quad> captured;
        try {
            var part = BlockEntityModelCapture.capturePart(state, tag);
            if (part.isEmpty()) return false;
            captured = part.get();
        } catch (Throwable t) {
            ExporterLog.LOG.debug("结构方块实体录制失败 {}: {}", state, t.toString());
            return true;
        }
        for (BlockEntityModelCapture.Quad source : captured) {
            Quad quad = new Quad();
            System.arraycopy(source.xyz, 0, quad.xyz, 0, quad.xyz.length);
            System.arraycopy(source.uv, 0, quad.uv, 0, quad.uv.length);
            int sprite = atlas.resolve(source.texture, quad.uv);
            if (sprite < 0) {
                continue;
            }
            quad.r = source.r;
            quad.g = source.g;
            quad.b = source.b;
            quad.sprite = sprite;
            out.add(quad);
        }
        return true;
    }

    /**
     * 方块实体主导的状态（模型本身没有四边形）：六个正投影方向各渲染一张。
     *
     * <p>不能直接把整张图贴到一整个方块上——头颅只有半格、旗帜只有两像素厚，
     * 那样会被拉成一整个方块。这里先用每面实际不透明像素的范围（U/V）反推出
     * 物体在方块内的包围盒，再把六张图各自裁到自己的范围、贴到包围盒对应的那面上。
     * 一面都没画出来时返回 false，由调用方退回粒子图标。
     */
    private static boolean appendBlockEntityCube(List<Quad> out, BlockState state,
                                                 BufferedImage[] images, Atlas atlas) {
        int faces = CUBE_DIRECTIONS.length;
        float[][] regions = new float[faces][];
        boolean any = false;
        for (int f = 0; f < faces; f++) {
            if (images[f] == null) {
                continue;
            }
            int[] pixels = opaqueBounds(images[f]);
            if (pixels == null) {
                images[f] = null;
                continue;
            }
            regions[f] = new float[]{pixels[0] / (float) FACE_SIZE, pixels[1] / (float) FACE_SIZE,
                    (pixels[2] + 1) / (float) FACE_SIZE, (pixels[3] + 1) / (float) FACE_SIZE};
            any = true;
        }
        if (!any) {
            return false;
        }
        float[] box = boxOfFaces(regions);
        for (int f = 0; f < faces; f++) {
            if (images[f] == null) {
                continue;
            }
            appendBoxFace(out, f, atlas.add(images[f]), regions[f], box);
        }
        return true;
    }

    /** 返回不透明内容的像素范围 {x0, y0, x1, y1}，全透明时返回 null。 */
    private static int[] opaqueBounds(BufferedImage image) {
        int x0 = Integer.MAX_VALUE;
        int y0 = Integer.MAX_VALUE;
        int x1 = -1;
        int y1 = -1;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                if (((image.getRGB(x, y) >>> 24) & 0xFF) > 8) {
                    if (x < x0) {
                        x0 = x;
                    }
                    if (x > x1) {
                        x1 = x;
                    }
                    if (y < y0) {
                        y0 = y;
                    }
                    if (y > y1) {
                        y1 = y;
                    }
                }
            }
        }
        return x1 < 0 ? null : new int[]{x0, y0, x1, y1};
    }

    /**
     * 六个面的内容范围（U/V，0~1）反推方块内的包围盒 {x0,y0,z0,x1,y1,z1}。
     * 每个轴取「看得到这个轴的那两个面」的最大范围；某个轴完全没数据时退回整格。
     */
    private static float[] boxOfFaces(float[][] regions) {
        float x0 = 1.0F, y0 = 1.0F, z0 = 1.0F;
        float x1 = 0.0F, y1 = 0.0F, z1 = 0.0F;
        for (int f = 0; f < regions.length; f++) {
            float[] r = regions[f];
            if (r == null) {
                continue;
            }
            float u0 = r[0], v0 = r[1], u1 = r[2], v1 = r[3];
            switch (f) {
                case 0 -> {          // UP：u→x，v→z
                    x0 = Math.min(x0, u0);
                    x1 = Math.max(x1, u1);
                    z0 = Math.min(z0, v0);
                    z1 = Math.max(z1, v1);
                }
                case 1 -> {          // DOWN：u→x，v→-z
                    x0 = Math.min(x0, u0);
                    x1 = Math.max(x1, u1);
                    z0 = Math.min(z0, 1.0F - v1);
                    z1 = Math.max(z1, 1.0F - v0);
                }
                case 2 -> {          // SOUTH：u→x，v→-y
                    x0 = Math.min(x0, u0);
                    x1 = Math.max(x1, u1);
                    y0 = Math.min(y0, 1.0F - v1);
                    y1 = Math.max(y1, 1.0F - v0);
                }
                case 3 -> {          // NORTH：u→-x，v→-y
                    x0 = Math.min(x0, 1.0F - u1);
                    x1 = Math.max(x1, 1.0F - u0);
                    y0 = Math.min(y0, 1.0F - v1);
                    y1 = Math.max(y1, 1.0F - v0);
                }
                case 4 -> {          // EAST：u→-z，v→-y
                    z0 = Math.min(z0, 1.0F - u1);
                    z1 = Math.max(z1, 1.0F - u0);
                    y0 = Math.min(y0, 1.0F - v1);
                    y1 = Math.max(y1, 1.0F - v0);
                }
                case 5 -> {          // WEST：u→z，v→-y
                    z0 = Math.min(z0, u0);
                    z1 = Math.max(z1, u1);
                    y0 = Math.min(y0, 1.0F - v1);
                    y1 = Math.max(y1, 1.0F - v0);
                }
                default -> {
                }
            }
        }
        if (x1 - x0 < 1.0E-3F) {
            x0 = 0.0F;
            x1 = 1.0F;
        }
        if (y1 - y0 < 1.0E-3F) {
            y0 = 0.0F;
            y1 = 1.0F;
        }
        if (z1 - z0 < 1.0E-3F) {
            z0 = 0.0F;
            z1 = 1.0F;
        }
        return new float[]{x0, y0, z0, x1, y1, z1};
    }

    /** 把一个面的四边形画到包围盒对应那一面上，UV 只取该面图的有效区域。 */
    private static void appendBoxFace(List<Quad> out, int faceIndex, int spriteIndex,
                                      float[] region, float[] box) {
        Quad quad = new Quad();
        float[][] face = CUBE_FACES[faceIndex];
        for (int v = 0; v < 4; v++) {
            quad.xyz[v * 3] = box[0] + face[v][0] * (box[3] - box[0]);
            quad.xyz[v * 3 + 1] = box[1] + face[v][1] * (box[4] - box[1]);
            quad.xyz[v * 3 + 2] = box[2] + face[v][2] * (box[5] - box[2]);
            quad.uv[v * 2] = region[0] + face[v][3] * (region[2] - region[0]);
            quad.uv[v * 2 + 1] = region[1] + face[v][4] * (region[3] - region[1]);
        }
        // 离屏渲染里已经打过光，这里不再压暗
        quad.r = 1.0F;
        quad.g = 1.0F;
        quad.b = 1.0F;
        quad.sprite = spriteIndex;
        out.add(quad);
    }

    /**
     * 头颅、旗帜这类「不是一整个方块」的方块实体：用两片交叉的竖面代替六面包围盒。
     *
     * <p>六面包围盒会把三面投影贴到四面墙上，旗帜因此四面都是旗、头颅变成半透明方盒；
     * 交叉竖面各用自己方向的投影（正面看是旗面、侧面看是布边），并且取景放宽到两格高，
     * 旗帜这种两格高的模型才不会被裁掉。
     */
    private static boolean appendBillboard(List<Quad> out, BlockState state, BufferedImage front,
                                           BufferedImage side, Atlas atlas) {
        int[] fp = front == null ? null : opaqueBounds(front);
        int[] sp = side == null ? null : opaqueBounds(side);
        if (fp == null && sp == null) {
            return false;
        }
        float size = FACE_SIZE;
        // 取景框：水平方向覆盖 -0.5~1.5，竖直方向覆盖 0~2
        float yTop = -10.0F;
        float yBot = 10.0F;
        if (fp != null) {
            yTop = Math.max(yTop, 2.0F - 2.0F * fp[1] / size);
            yBot = Math.min(yBot, 2.0F - 2.0F * (fp[3] + 1) / size);
        }
        if (sp != null) {
            yTop = Math.max(yTop, 2.0F - 2.0F * sp[1] / size);
            yBot = Math.min(yBot, 2.0F - 2.0F * (sp[3] + 1) / size);
        }
        float x0 = 0.0F;
        float x1 = 1.0F;
        if (fp != null) {
            x0 = 2.0F * fp[0] / size - 0.5F;
            x1 = 2.0F * (fp[2] + 1) / size - 0.5F;
        }
        float z0 = 0.0F;
        float z1 = 1.0F;
        if (sp != null) {
            z0 = 1.5F - 2.0F * (sp[2] + 1) / size;
            z1 = 1.5F - 2.0F * sp[0] / size;
        }
        if (fp != null) {
            Quad quad = new Quad();
            float zMid = (z0 + z1) * 0.5F;
            setBillboardCorner(quad, 0, x0, yBot, zMid, fp[0] / size, (fp[3] + 1) / size);
            setBillboardCorner(quad, 1, x1, yBot, zMid, (fp[2] + 1) / size, (fp[3] + 1) / size);
            setBillboardCorner(quad, 2, x1, yTop, zMid, (fp[2] + 1) / size, fp[1] / size);
            setBillboardCorner(quad, 3, x0, yTop, zMid, fp[0] / size, fp[1] / size);
            quad.sprite = atlas.add(front);
            out.add(quad);
        }
        if (sp != null) {
            Quad quad = new Quad();
            float xMid = (x0 + x1) * 0.5F;
            // EAST 视角下 u 与 z 反向：u 越大 z 越小
            setBillboardCorner(quad, 0, xMid, yBot, z1, sp[0] / size, (sp[3] + 1) / size);
            setBillboardCorner(quad, 1, xMid, yBot, z0, (sp[2] + 1) / size, (sp[3] + 1) / size);
            setBillboardCorner(quad, 2, xMid, yTop, z0, (sp[2] + 1) / size, sp[1] / size);
            setBillboardCorner(quad, 3, xMid, yTop, z1, sp[0] / size, sp[1] / size);
            quad.sprite = atlas.add(side);
            out.add(quad);
        }
        return true;
    }

    private static void setBillboardCorner(Quad quad, int index, float x, float y, float z,
                                           float u, float v) {
        quad.xyz[index * 3] = x;
        quad.xyz[index * 3 + 1] = y;
        quad.xyz[index * 3 + 2] = z;
        quad.uv[index * 2] = u;
        quad.uv[index * 2 + 1] = v;
        // 离屏渲染里已经打过光，不再压暗
        quad.r = 1.0F;
        quad.g = 1.0F;
        quad.b = 1.0F;
    }

    /** 哪些方块实体适合用交叉竖面：旗帜（两格高、薄片）与头颅（半格大小）。 */
    private static boolean prefersBillboard(BlockState state) {
        return state.getBlock() instanceof AbstractBannerBlock
                || state.getBlock() instanceof AbstractSkullBlock;
    }

    /**
     * 流体方块（水、岩浆、模组流体）：方块模型是空的，贴图也不带颜色——
     * 水在原版里是靠群系水色染出来的，直接拿粒子图标就是这个灰白样子。
     * 这里跟单方块导出走同一套逻辑：流体静止贴图首帧 + 流体色（水退回群系水色）。
     */
    /** 流体单面：顶/底面整面映射，侧面 v 段按液面高度裁剪。 */
    private static void appendFluidFace(List<Quad> out, int faceIndex, int bx, int by, int bz,
                                        float topHeight, float bottomHeight, int spriteIndex,
                                        boolean side, float[] corners) {
        Quad quad = new Quad();
        float[][] face = CUBE_FACES[faceIndex];
        for (int v = 0; v < 4; v++) {
            int corner = (face[v][0] > 0.5F ? 2 : 0) + (face[v][2] > 0.5F ? 1 : 0);
            float vertexTop = corners == null ? topHeight : corners[corner];
            boolean upper = face[v][1] > 0.5F;
            quad.xyz[v * 3] = bx + face[v][0];
            quad.xyz[v * 3 + 1] = by + (side ? (upper ? vertexTop : bottomHeight)
                    : (faceIndex == 0 ? vertexTop : bottomHeight));
            quad.xyz[v * 3 + 2] = bz + face[v][2];
            quad.uv[v * 2] = face[v][3];
            quad.uv[v * 2 + 1] = side ? (upper ? 1.0F - vertexTop : 1.0F - bottomHeight)
                    : face[v][4];
        }
        float shade = CUBE_SHADES[faceIndex];
        quad.r = shade;
        quad.g = shade;
        quad.b = shade;
        quad.sprite = spriteIndex;
        out.add(quad);
    }

    private static boolean appendFluidCube(List<Quad> out, BlockState state, Atlas atlas) {
        FluidState fluidState;
        try {
            fluidState = state.getFluidState();
        } catch (Throwable t) {
            return false;
        }
        if (fluidState.isEmpty()) {
            return false;
        }
        Fluid fluid = fluidState.getType();
        Identifier still = Services.PLATFORM.fluidStillTexture(fluid);
        if (still == null) {
            still = Identifier.fromNamespaceAndPath(
                    BuiltInRegistries.FLUID.getKey(fluid).getNamespace(),
                    "block/" + BuiltInRegistries.FLUID.getKey(fluid).getPath() + "_still");
        }
        int tint = Services.PLATFORM.fluidTint(fluid);
        if ((tint & 0xFFFFFF) == 0xFFFFFF) {
            // 纯白等于没指定颜色
            tint = -1;
        }
        if (fluid.isSame(Fluids.WATER) && tint < 0) {
            tint = waterColor();
        }
        BufferedImage image;
        try {
            image = FluidIconRenderer.loadStillIcon(still, tint, 16);
        } catch (Throwable t) {
            return false;
        }
        if (image == null) {
            return false;
        }
        int sprite = atlas.add(image);
        for (int f = 0; f < CUBE_FACES.length; f++) {
            appendCubeFace(out, f, sprite, CUBE_SHADES[f]);
        }
        return true;
    }

    /** 水的颜色跟着群系走，取当前所在群系的平均水色，取不到再用默认蓝。 */
    private static int waterColor() {
        Minecraft mc = Minecraft.getInstance();
        try {
            BlockPos pos = mc.player == null ? BlockPos.ZERO : BlockPos.containing(mc.player.position());
            return 0xFF000000 | (BiomeColors.getAverageWaterColor(mc.level, pos) & 0xFFFFFF);
        } catch (Throwable t) {
            return 0xFF3F76E4;
        }
    }

    /** 模型没有面片时的兜底立方体：用粒子图标把六个面贴上。 */
    // 只拦截用粒子造外壳的最后一步：缺失精灵、游戏缺失纹理和水都不能当方块外壳。
    static boolean usableParticle(Identifier id) {
        return !Identifier.withDefaultNamespace("missingno").equals(id) && !StructureFluids.waterTexture(id);
    }

    private static void appendFallbackCube(List<Quad> out, TextureAtlasSprite sprite, Atlas atlas) {
        if (sprite == null || !usableParticle(sprite.contents().name())) {
            return;
        }
        int spriteIndex = atlas.indexOf(sprite);
        for (int f = 0; f < CUBE_FACES.length; f++) {
            appendCubeFace(out, f, spriteIndex, CUBE_SHADES[f]);
        }
    }

    private static void appendCubeFace(List<Quad> out, int faceIndex, int spriteIndex, float shade) {
        Quad quad = new Quad();
        float[][] face = CUBE_FACES[faceIndex];
        for (int v = 0; v < 4; v++) {
            quad.xyz[v * 3] = face[v][0];
            quad.xyz[v * 3 + 1] = face[v][1];
            quad.xyz[v * 3 + 2] = face[v][2];
            quad.uv[v * 2] = face[v][3];
            quad.uv[v * 2 + 1] = face[v][4];
        }
        quad.r = shade;
        quad.g = shade;
        quad.b = shade;
        quad.sprite = spriteIndex;
        out.add(quad);
    }

    /** 优先读取客户端已处理的像素；不可用时再按资源包路径读取。 */
    private static BufferedImage toImage(TextureAtlasSprite sprite) {
        try {
            BufferedImage frame = StructureSprites.firstFrame(sprite.contents());
            if (frame != null) return frame;
        } catch (RuntimeException | LinkageError e) {
            ExporterLog.LOG.debug("精灵像素不可读，转用资源包", e);
        }
        try {
            SpriteContents contents = sprite.contents();
            int w = contents.width();
            int h = contents.height();
            if (w <= 0 || h <= 0) {
                return null;
            }
            Identifier name = contents.name();
            BufferedImage full = readTexture(StructureSprites.textureFile(sprite.atlasLocation(), name));
            if (full == null) {
                // 少数资源包把贴图放在非标准位置，再按原路径直接找一次
                full = readTexture(Identifier.fromNamespaceAndPath(name.getNamespace(),
                        name.getPath() + ".png"));
            }
            if (full == null) {
                return null;
            }
            // 动画贴图在文件里是纵向排列的多帧，左上角那一格就是第一帧
            int cw = Math.min(w, full.getWidth());
            int ch = Math.min(h, full.getHeight());
            return full.getSubimage(0, 0, cw, ch);
        } catch (Throwable t) {
            ExporterLog.LOG.debug("贴图读取失败: {}", t.toString());
            return null;
        }
    }

    private static BufferedImage readTexture(Identifier file) {
        try {
            var resource = Minecraft.getInstance().getResourceManager().getResource(file);
            if (resource.isEmpty()) {
                return null;
            }
            try (var in = resource.get().open()) {
                return ImageIO.read(in);
            }
        } catch (Throwable t) {
            return null;
        }
    }

    /** 货架式排布：按高度降序塞进固定宽度的图集，高度取到 2 的幂。 */
    private static BufferedImage packAtlas(List<Sprite> sprites) {
        if (sprites.isEmpty()) {
            return new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        }
        List<Sprite> sorted = new ArrayList<>(sprites);
        sorted.sort(Comparator.comparingInt((Sprite s) -> s.h).reversed());
        // 避免高清资源包中超过默认宽度的贴图被 Graphics2D 裁掉。
        int width = ATLAS_WIDTH;
        for (Sprite sprite : sorted) {
            while (width < sprite.w) width = Math.multiplyExact(width, 2);
        }
        int cursorX = 0;
        int cursorY = 0;
        int rowHeight = 0;
        for (Sprite sprite : sorted) {
            int w = Math.max(1, sprite.w);
            int h = Math.max(1, sprite.h);
            if (cursorX + w > width) {
                cursorX = 0;
                cursorY += rowHeight;
                rowHeight = 0;
            }
            sprite.x = cursorX;
            sprite.y = cursorY;
            cursorX += w;
            rowHeight = Math.max(rowHeight, h);
        }
        int totalHeight = cursorY + rowHeight;
        int atlasHeight = 16;
        while (atlasHeight < totalHeight) {
            atlasHeight = Math.multiplyExact(atlasHeight, 2);
        }
        BufferedImage atlas = new BufferedImage(width, atlasHeight, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = atlas.createGraphics();
        try {
            for (Sprite sprite : sorted) {
                g.drawImage(sprite.image, sprite.x, sprite.y, null);
            }
        } finally {
            g.dispose();
        }
        return atlas;
    }

    private static float shadeOf(Direction direction) {
        if (direction == null) {
            return 0.9F;
        }
        return switch (direction) {
            case UP -> 1.0F;
            case DOWN -> 0.5F;
            case NORTH, SOUTH -> 0.8F;
            case EAST, WEST -> 0.6F;
        };
    }

    /**
     * 逐 quad 判断是否真的需要走半透明通道：只检查该面 UV 覆盖的区域。
     * 同一张实体贴图常同时包含不透明主体与半透明外层（史莱姆、恶魂等），
     * 按整张贴图判定会把不透明主体也丢进不写深度的混合通道，内外层互相穿插。
     */
    private static boolean quadBlended(Sprite sprite, float[] uv, BufferedImage atlas) {
        if (sprite == null || sprite.image == null) {
            return false;
        }
        // quad.uv 是 sprite 内的局部 UV（0~1），不能直接当整张图集的 UV 去采样，否则会采到别的贴图
        float minU = Math.min(Math.min(uv[0], uv[2]), Math.min(uv[4], uv[6]));
        float maxU = Math.max(Math.max(uv[0], uv[2]), Math.max(uv[4], uv[6]));
        float minV = Math.min(Math.min(uv[1], uv[3]), Math.min(uv[5], uv[7]));
        float maxV = Math.max(Math.max(uv[1], uv[3]), Math.max(uv[5], uv[7]));
        int w = sprite.w;
        int h = sprite.h;
        int x0 = Math.max(0, Math.min(w - 1, (int) Math.floor(minU * w)));
        int x1 = Math.max(x0, Math.min(w - 1, (int) Math.ceil(maxU * w) - 1));
        int y0 = Math.max(0, Math.min(h - 1, (int) Math.floor(minV * h)));
        int y1 = Math.max(y0, Math.min(h - 1, (int) Math.ceil(maxV * h) - 1));
        int partial = 0;
        int visible = 0;
        for (int y = y0; y <= y1; y++) {
            for (int x = x0; x <= x1; x++) {
                int alpha = (sprite.image.getRGB(x, y) >>> 24) & 0xFF;
                if (alpha == 0) {
                    continue;
                }
                visible++;
                if (alpha < 250) {
                    partial++;
                }
            }
        }
        return partial > 0 && partial * 8 >= visible;
    }

    private static float round(float value) {
        return Math.round(value * 10000.0F) / 10000.0F;
    }

    // 每种状态在结构快照中的首个实际位置采样一次，染色副本沿用该形状。
    private static void addStateProperties(JsonObject json, BlockState state, FluidView view, BlockPos pos) {
        addCameraShape(json, state, view, pos);
        try {
            json.addProperty("emission", state.getLightEmission());
            int opacity = state.getLightDampening();
            json.addProperty("lightBlock", opacity);
            if (opacity < 15 && state.canOcclude() && state.useShapeForLightOcclusion()) {
                net.minecraft.world.phys.shapes.VoxelShape shape = state.getOcclusionShape();
                int faces = 0;
                for (Direction direction : Direction.values()) {
                    if (net.minecraft.world.level.block.Block.isFaceFull(shape, direction)) {
                        faces |= 1 << direction.ordinal();
                    }
                }
                if (faces != 0) json.addProperty("lightFaces", faces);
            }
        } catch (RuntimeException | LinkageError ignored) {
            // 个别模组依赖真实世界，缺失的光照属性由预览器估算。
        }
    }

    // true 表示满格，空数组表示可通过，其他数组每六个数是一组局部包围盒。
    private static void addCameraShape(JsonObject json, BlockState state, FluidView view, BlockPos pos) {
        try {
            JsonArray boxes = new JsonArray();
            if (!(state.getBlock() instanceof net.minecraft.world.level.block.DoorBlock)
                    && !(state.getBlock() instanceof net.minecraft.world.level.block.TrapDoorBlock)
                    && !(state.getBlock() instanceof net.minecraft.world.level.block.FenceGateBlock)
                    && state.getBlock() != net.minecraft.world.level.block.Blocks.GLASS_PANE
                    && !(state.getBlock() instanceof net.minecraft.world.level.block.StainedGlassPaneBlock)) {
                java.util.List<net.minecraft.world.phys.AABB> shape = state.getCollisionShape(view, pos).toAabbs();
                for (net.minecraft.world.phys.AABB box : shape) {
                    if (box.minX == 0 && box.minY == 0 && box.minZ == 0
                            && box.maxX == 1 && box.maxY == 1 && box.maxZ == 1) {
                        json.addProperty("collision", true);
                        return;
                    }
                    boxes.add(box.minX);
                    boxes.add(box.minY);
                    boxes.add(box.minZ);
                    boxes.add(box.maxX);
                    boxes.add(box.maxY);
                    boxes.add(box.maxZ);
                }
            }
            json.add("collision", boxes);
        } catch (RuntimeException | LinkageError ignored) {
            // 依赖真实世界或方块实体的模组可由预览器按模型边界估算。
        }
    }

    // 天体沿用当前资源包。贴图缺失或过大时，仍可离线查看结构。
    private static void addSkyTexture(JsonObject sky, ResourceProvider resources,
                                      String key, String name) {
        Identifier file = Identifier.fromNamespaceAndPath("minecraft", "textures/environment/" + name);
        try (java.io.InputStream in = resources.open(file)) {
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
