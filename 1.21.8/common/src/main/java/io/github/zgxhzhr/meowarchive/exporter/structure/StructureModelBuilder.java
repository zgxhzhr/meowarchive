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
import io.github.zgxhzhr.meowarchive.exporter.structure.StructureAtlas.Sprite;
import io.github.zgxhzhr.meowarchive.exporter.structure.StructureMesh.Quad;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.block.model.BlockModelPart;
import net.minecraft.client.renderer.block.model.BlockStateModel;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceProvider;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.AbstractBannerBlock;
import net.minecraft.world.level.block.AbstractSkullBlock;
import net.minecraft.world.level.block.SkullBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;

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
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * 把一份 {@link StructureData} 编译成「体素 + 按状态分组的模型面片 + 一张纹理图集」。
 *
 * <p>面片保留方块内的 0~1 局部坐标，前端按状态实例化绘制，数据量只随
 * 「状态数 × 单个状态的四边形数」增长，与结构里有多少个方块基本无关。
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

    /** 编译结果：可直接内嵌进 HTML 的 JSON + 拼好的图集。 */
    public static final class Result {
        public final JsonObject json;
        public final BufferedImage atlas;

        Result(JsonObject json, BufferedImage atlas) {
            this.json = json;
            this.atlas = atlas;
        }
    }

    private StructureModelBuilder() {
    }

    public static void build(StructureData data, java.util.function.Consumer<Result> done) {
        build(data, null, done);
    }

    /**
     * @param worldOrigin 选区在真实世界里的原点；非 null 时逐个读取客户端世界里真实的
     *                    方块实体来录制几何（多方块机器整机渲染只有真实例画得出来），
     *                    并把这些四边形作为「结构绝对坐标」写进 {@code extra}。
     *                    结构导出（虚空放置）传 null，保持按状态共享几何。
     */
    public static void build(StructureData data, BlockPos worldOrigin,
                             java.util.function.Consumer<Result> done) {
        new BuildSession(data, worldOrigin, done).start();
    }

    /** 不访问客户端模型、世界或离屏渲染器。无法还原的状态保留坐标和 NBT，并列入缺失清单。 */
    public static Result fromResources(StructureData data, ResourceProvider resources) {
        if (data == null) {
            return null;
        }
        Result[] holder = new Result[1];
        new BuildSession(data, null, resources, true, result -> holder[0] = result).start();
        return holder[0];
    }

    /**
     * 1.21.5 起方块/方块实体的离屏渲染是异步的（读回结果在后续帧回调），
     * 所以烘焙过程拆成状态机：同步部分照旧一次做完，遇到需要离屏渲染的状态时
     * 发起异步请求并暂停，回调到达后继续处理剩余状态，最后统一出图集与 JSON。
     */
    private static final class BuildSession {
        private final StructureData data;
        private final BlockPos worldOrigin;
        private final java.util.function.Consumer<Result> done;
        private final boolean resourcesOnly;
        private final ResourceProvider resources;
        private final JsonArray missingModels = new JsonArray();
        private int resourceModels;
        private final Minecraft mc;
        private final BlockRenderDispatcher dispatcher;
        private final BlockColors blockColors;
        private final BlockPos tintPos;
        private final StructureAtlas atlas = new StructureAtlas();
        private final Map<Integer, CompoundTag> stateTags = new HashMap<>();
        private final List<List<Quad>> stateQuads = new ArrayList<>();
        // 与 stateQuads / statesJson 逐项对齐的状态表：contextualModels 追加几何变体时同步扩容，
        // 不能直接用 data.states.get(i)，否则变体索引会越过原始状态表。
        private final List<BlockState> palette;
        private final List<Quad> extraQuads = new ArrayList<>();
        private final List<Quad> entityQuads = new ArrayList<>();
        // 每次导出独立的实体预览：三维录制同步完成，贴片异步回调结束后通过 iconsDone 唤醒构建
        private final StructureEntities previews = new StructureEntities(atlas, this::iconsDone);
        private final java.util.Set<Integer> hiddenCells = new java.util.HashSet<>();
        private final FluidState[] fluids;
        private final JsonArray statesJson = new JsonArray();
        private final Map<String, Integer> terrainFluids = new HashMap<>();

        private int si;
        private int stage;
        private List<Quad> currentQuads;
        private BlockStateModel currentModel;
        // 当前状态的烘焙模型本身是否零面片（且不是缺失模型）：游戏用空模型表示这格不画方块。
        private boolean blankModel;
        private int pendingFaces;
        private boolean entitiesStarted;
        private BufferedImage billboardFront;
        private BufferedImage billboardSide;
        private BufferedImage[] cubeImages;
        private boolean waiting;
        private boolean inAdvance;
        private boolean resumeRequested;
        private boolean finished;

        BuildSession(StructureData data, BlockPos worldOrigin,
                     java.util.function.Consumer<Result> done) {
            this(data, worldOrigin, Minecraft.getInstance().getResourceManager(), false, done);
        }

        BuildSession(StructureData data, BlockPos worldOrigin, ResourceProvider resources,
                     boolean resourcesOnly, java.util.function.Consumer<Result> done) {
            this.data = data;
            this.worldOrigin = worldOrigin;
            this.done = done;
            this.resourcesOnly = resourcesOnly;
            this.resources = resources;
            this.fluids = data == null || resourcesOnly ? new FluidState[0] : new FluidState[data.states.size()];
            this.palette = new ArrayList<>(data.states);
            if (resourcesOnly) {
                this.mc = null;
                this.dispatcher = null;
                this.blockColors = null;
                this.tintPos = BlockPos.ZERO;
            } else {
                this.mc = Minecraft.getInstance();
                this.dispatcher = mc.getBlockRenderer();
                this.blockColors = mc.getBlockColors();
                this.tintPos = mc.player == null ? BlockPos.ZERO
                        : BlockPos.containing(mc.player.position());
            }
        }

        void start() {
            if (data == null) {
                done.accept(null);
                return;
            }
            if (resourcesOnly) {
                advance();
                return;
            }
            try {
                for (Map.Entry<Integer, CompoundTag> entry : data.blockEntities.entrySet()) {
                    int cell = entry.getKey();
                    if (cell >= 0 && cell < data.cellCount()) {
                        stateTags.putIfAbsent(data.cell(cell), entry.getValue());
                    }
                }
                new StructureHeads(atlas).capture(data, extraQuads, hiddenCells);
                if (worldOrigin != null) {
                    captureLiveBlockEntities(data, worldOrigin, atlas, extraQuads, hiddenCells);
                }
            } catch (Throwable t) {
                ExporterLog.LOG.warn("结构模型初始化失败: {}", t.toString());
                done.accept(null);
                return;
            }
            advance();
        }

        private void finishWith(Result result) {
            if (finished) {
                return;
            }
            finished = true;
            done.accept(result);
        }

        private void advance() {
            if (inAdvance) {
                resumeRequested = true;
                return;
            }
            inAdvance = true;
            try {
                while (true) {
                    resumeRequested = false;
                    // 实体预览独立初始化：即使中途抛错，已创建的 StructureEntities 与已发起的异步贴片
                    // 也要保留；有 pending 时先返回，等回调唤醒后再继续烘焙方块状态与打包图集。
                    if (!entitiesStarted) {
                        entitiesStarted = true;
                        if (!resourcesOnly && data != null) {
                            try {
                                previews.capture(data, worldOrigin, extraQuads, entityQuads);
                            } catch (Throwable t) {
                                ExporterLog.LOG.warn("结构实体预览初始化失败: {}", t.toString());
                            }
                            // 贴片在后续帧回调里完成；等它们全部落盘再继续。
                            if (previews.pendingIcons() > 0) {
                                return;
                            }
                        }
                    }
                    if (si >= data.states.size()) {
                        if (previews.pendingIcons() > 0) {
                            return;
                        }
                        try {
                            finish();
                        } catch (Throwable t) {
                            ExporterLog.LOG.warn("结构模型烘焙失败: {}", t.toString());
                            finishWith(null);
                        }
                        return;
                    }
                    boolean complete = processState();
                    if (complete) {
                        si++;
                        stage = 0;
                        currentQuads = null;
                        currentModel = null;
                        continue;
                    }
                    if (waiting) {
                        return;
                    }
                }
            } finally {
                inAdvance = false;
            }
        }

        private void faceDone() {
            if (--pendingFaces > 0) {
                return;
            }
            waiting = false;
            if (inAdvance) {
                resumeRequested = true;
            } else {
                advance();
            }
        }

        /** 所有实体贴片回调结束（或全部同步失败）后恢复烘焙；贴片请求只在 advance() 首次进入时发起。 */
        private void iconsDone() {
            if (inAdvance) {
                resumeRequested = true;
                return;
            }
            waiting = false;
            advance();
        }

        private void requestBillboard(BlockState state, CompoundTag tag) {
            billboardFront = null;
            billboardSide = null;
            pendingFaces = 2;
            waiting = true;
            BlockIconRenderer.renderBillboardFaceAsync(state, BlockPos.ZERO, tag, FACE_SIZE,
                    Direction.SOUTH, image -> {
                        billboardFront = image;
                        faceDone();
                    });
            BlockIconRenderer.renderBillboardFaceAsync(state, BlockPos.ZERO, tag, FACE_SIZE,
                    Direction.EAST, image -> {
                        billboardSide = image;
                        faceDone();
                    });
        }

        private void requestCube(BlockState state, CompoundTag tag) {
            cubeImages = new BufferedImage[CUBE_DIRECTIONS.length];
            pendingFaces = CUBE_DIRECTIONS.length;
            waiting = true;
            for (int f = 0; f < CUBE_DIRECTIONS.length; f++) {
                final int index = f;
                BlockIconRenderer.renderCubeFaceAsync(state, BlockPos.ZERO, tag, FACE_SIZE,
                        CUBE_DIRECTIONS[f], image -> {
                            cubeImages[index] = image;
                            faceDone();
                        });
            }
        }

        private boolean processState() {
            BlockState state = data.states.get(si);
            // 大地貌里未接入流体模拟的模组液体保留原始液位和动画纹理。
            FluidState terrainFluid = state.getFluidState();
            if (data.terrainRegion && StructureFluids.fluidOnly(state) && !terrainFluid.isEmpty()
                    && !terrainFluid.getType().isSame(Fluids.WATER)
                    && !terrainFluid.getType().isSame(Fluids.LAVA)) {
                currentQuads = new ArrayList<>();
                currentModel = null;
                int tile = StructureFluidMesh.terrainSprite(terrainFluid.getType(), atlas, terrainFluids);
                if (tile >= 0) {
                    for (int face = 0; face < 6; face++)
                        appendCubeFace(currentQuads, face, tile, CUBE_SHADES[face]);
                } else {
                    missingModels.add(si);
                }
                completeState(state);
                return true;
            }
            if (resourcesOnly) {
                currentQuads = new ArrayList<>();
                if (!appendResourceCube(state, currentQuads)) {
                    missingModels.add(si);
                }
                completeState(state);
                return true;
            }
            if (stage == 0) {
                currentQuads = new ArrayList<>();
                currentModel = null;
                blankModel = false;
                FluidState fluid = state.getFluidState();
                if (!fluid.isEmpty()) {
                    fluids[si] = fluid;
                }
                // 气泡柱也由流体渲染器负责。给空模型补粒子贴图会把灰色水立方体叠到水面上。
                boolean pureFluid = StructureFluids.fluidOnly(state);
                try {
                    BlockStateModel model = pureFluid ? null : dispatcher.getBlockModel(state);
                    boolean missing = model != null
                            && model == mc.getModelManager().getMissingBlockStateModel();
                    boolean skipRest = missing && appendResourceCube(state, currentQuads);
                    if (!skipRest && model != null) {
                        currentModel = model;
                        List<BakedQuad> all = allQuads(model);
                        // 烘焙模型一个面片都没有（且不是缺失模型）：游戏用空模型表示这格不画方块。
                        blankModel = !missing && all.isEmpty();
                        for (BakedQuad quad : all) {
                            appendQuad(currentQuads, quad, state, blockColors, mc, tintPos, atlas);
                        }
                        if (!StructureSpawners.handles(state)) {
                            // 占位格仍可有独立的烘焙面片，只禁止额外补出实体或粒子方块。
                            skipRest = !appendBlockEntityGeometry(currentQuads, state, stateTags.get(si), atlas);
                        }
                    }
                    if (!skipRest && !pureFluid) {
                        boolean live = worldOrigin != null && stateTags.containsKey(si);
                        if (currentQuads.isEmpty() && !live) {
                            if (!appendResourceCube(state, currentQuads)) {
                                if (model == null) {
                                    missingModels.add(si);
                                    completeState(state);
                                    return true;
                                }
                                if (prefersBillboard(state)) {
                                    stage = 1;
                                    requestBillboard(state, stateTags.get(si));
                                } else {
                                    stage = 2;
                                    requestCube(state, stateTags.get(si));
                                }
                                if (waiting) {
                                    return false;
                                }
                            }
                        }
                    }
                    completeState(state);
                    return true;
                } catch (Throwable t) {
                    ExporterLog.LOG.warn("结构方块模型烘焙失败 {}: {}", state, t.toString());
                    if (!appendResourceCube(state, currentQuads) && currentQuads.isEmpty()) {
                        missingModels.add(si);
                    }
                    completeState(state);
                    return true;
                }
            }
            if (stage == 1) {
                boolean ok = false;
                try {
                    ok = appendBillboardFromImages(currentQuads, billboardFront, billboardSide, atlas);
                } catch (Throwable t) {
                    ExporterLog.LOG.warn("结构方块实体渲染失败 {}: {}", state, t.toString());
                }
                billboardFront = null;
                billboardSide = null;
                if (ok) {
                    completeState(state);
                    return true;
                }
                stage = 2;
                requestCube(state, stateTags.get(si));
                if (waiting) {
                    return false;
                }
            }
            if (stage == 2) {
                boolean ok = false;
                try {
                    ok = appendBlockEntityCubeFromImages(currentQuads, cubeImages, atlas);
                } catch (Throwable t) {
                    ExporterLog.LOG.warn("结构方块实体渲染失败 {}: {}", state, t.toString());
                }
                cubeImages = null;
                if (!ok && !blankModel) {
                    appendFallbackCube(currentQuads, currentModel != null ? currentModel.particleIcon()
                            : null, atlas);
                }
                completeState(state);
                return true;
            }
            return false;
        }

        /** 标准立方体资源兜底：模型缺失或烘焙异常时沿资源包状态/模型父链/纹理还原六面。 */
        private boolean appendResourceCube(BlockState state, List<Quad> out) {
            if (state.hasBlockEntity() || !state.getFluidState().isEmpty()) {
                return false;
            }
            try {
                ResourceLocation[] files = StructureCubeResources.faces(resources, state, CUBE_DIRECTIONS);
                if (files == null) {
                    return false;
                }
                if (files.length == 0) return out.isEmpty();
                int[] indices = new int[files.length];
                for (int i = 0; i < files.length; i++) {
                    int index = atlas.resourceTexture(files[i], resources);
                    if (index < 0) {
                        return false;
                    }
                    indices[i] = index;
                }
                out.clear();
                for (int i = 0; i < files.length; i++) {
                    appendCubeFace(out, i, indices[i], CUBE_SHADES[i]);
                }
                resourceModels++;
                return true;
            } catch (java.io.IOException | RuntimeException e) {
                ExporterLog.LOG.debug("标准方块资源不可用 {}", state, e);
                return false;
            }
        }

        private void completeState(BlockState state) {
            stateQuads.add(currentQuads);
            JsonObject stateJson = new JsonObject();
            stateJson.addProperty("id", state.toString());
            StructureNames.apply(stateJson, state);
            // 纯水面保存在 extraAlpha。状态仍需标明可穿过，避免自由视角撞上空气墙。
            boolean translucent = StructureFluids.fluidOnly(state)
                    && state.getFluidState().getType().isSame(Fluids.WATER);
            for (Quad quad : currentQuads) {
                Sprite sprite = atlas.sprites.get(quad.sprite);
                if (sprite != null && sprite.semiTransparent) {
                    translucent = true;
                    break;
                }
            }
            stateJson.addProperty("translucent", translucent);
            if (!translucent && isCutoutLeafShell(state, currentQuads, atlas.sprites)) {
                stateJson.addProperty("cullBackFaces", true);
            }
            statesJson.add(stateJson);
        }

        private void finish() {
            // 先初始化形状表，再让 contextualModels 新增的变体按序 alias
            if (!resourcesOnly) {
                StructureFluidMesh.append(data, atlas, fluids, extraQuads);
            }
            // 连接纹理/覆盖率这类外观取决于邻居，按状态共享的几何画不出来，逐格补录
            Map<Integer, Integer> contextual = Map.of();
            if (worldOrigin != null) {
                captureWorldModels(data, worldOrigin, atlas, blockColors, stateQuads, extraQuads,
                        hiddenCells);
            } else if (!resourcesOnly) {
                // 结构导出没有实时世界：用快照视图按邻居烘焙，再按几何去重成调色板变体
                contextual = contextualModels(mc, dispatcher, blockColors, data, atlas, stateQuads, statesJson, palette,
                        hiddenCells);
            }

            var spawners = resourcesOnly ? Map.<StructureSpawners.Key, StructureSpawners.Group>of()
                    : StructureSpawners.collect(data, mc.level == null ? 0 : mc.level.getGameTime());
            Map<StructureSpawners.Key, List<Quad>> displays = new java.util.LinkedHashMap<>();
            spawners.forEach((key, group) -> {
                List<Quad> display = new ArrayList<>();
                appendBlockEntityGeometry(display, key.state(), group.tag(), atlas);
                if (!display.isEmpty()) displays.put(key, display);
            });
            BufferedImage atlasImage = atlas.pack();
            displays.forEach((key, display) -> {
                JsonArray q = new JsonArray(), alpha = new JsonArray();
                appendQuadList(display, q, alpha, atlasImage, atlas);
                atlas.motion.spawner(spawners.get(key).offsets(), key.speed(), key.delay(), q, alpha);
            });
            ExporterLog.LOG.info("结构 {}：{} 个状态，{} 张贴图，图集 {}x{}{}", data.id,
                    data.states.size(), atlas.sprites.size(), atlasImage.getWidth(),
                    atlasImage.getHeight(),
                    atlas.failed > 0 ? "，读取失败 " + atlas.failed + " 张" : "");
            var tints = new StructureTints[stateQuads.size()];
            var tintView = mc == null ? null : data.tintBiomes == null ? mc.level : new StructureTintView(data);
            // 方块注册了 BlockColor 但模型没有 tintIndex 时（自定义加载器、资源兜底立方体），
            // 仍要按真实坐标染色，否则灰度纹理会原样输出成灰块。
            boolean[] stateTinted = new boolean[palette.size()];
            if (tintView != null && blockColors != null) {
                BlockPos tintProbe = data.tintOrigin;
                for (int i = 0; i < stateTinted.length && i < palette.size(); i++) {
                    try {
                        stateTinted[i] = blockColors.getColor(palette.get(i), tintView, tintProbe, 0) != -1;
                    } catch (Throwable ignored) {
                        // 染色源依赖真实世界上下文时保持按 quad 的旧判定。
                    }
                }
            }
            for (int i = 0; i < stateQuads.size(); i++) {
                JsonArray quadsJson = new JsonArray();
                JsonArray alphaJson = new JsonArray();
                for (Quad quad : stateQuads.get(i)) {
                    Sprite sprite = atlas.sprites.get(quad.sprite);
                    if (sprite == null) {
                        continue;
                    }
                    // 自定义模型加载器/资源兜底几何不带 tintIndex，染色改由方块状态注册决定。
                    int tintSlot = quad.tintIndex;
                    if (tintSlot < 0 && tintView != null && blockColors != null && i < palette.size() && stateTinted[i]) {
                        tintSlot = 0;
                    }
                    if (tintSlot >= 0 && tintView != null) {
                        if (tints[i] == null) {
                            tints[i] = new StructureTints(palette.get(i), i, statesJson, blockColors::getColor);
                        }
                        int offset = (sprite.semiTransparent ? alphaJson : quadsJson).size() + 20;
                        tints[i].add(tintSlot, sprite.semiTransparent, offset, quad.shade, quad.whiteFallback);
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

            JsonArray extraJson = new JsonArray();
            JsonArray extraAlphaJson = new JsonArray();
            appendQuadList(extraQuads, extraJson, extraAlphaJson, atlasImage, atlas);
            JsonArray entityJson = new JsonArray();
            JsonArray entityAlphaJson = new JsonArray();
            appendQuadList(entityQuads, entityJson, entityAlphaJson, atlasImage, atlas);

            new StructureParts(statesJson).hideCopies(data, hiddenCells);
            var tintOrigin = worldOrigin != null ? worldOrigin : data.tintOrigin;
            var sample = new BlockPos.MutableBlockPos();
            FluidView snapshotView = new FluidView(data);
            boolean[] sampledProperties = new boolean[statesJson.size()];
            JsonArray blocksJson = new JsonArray();
            TerrainTiles tiles = data.terrainRegion ? new TerrainTiles(data.sizeX, data.sizeY, data.sizeZ) : null;
            for (int y = 0; y < data.sizeY; y++) {
                for (int z = 0; z < data.sizeZ; z++) {
                    for (int x = 0; x < data.sizeX; x++) {
                        int cell = data.index(x, y, z);
                        int state = contextual.getOrDefault(cell, data.cell(cell));
                        if (state < 0) {
                            continue;
                        }
                        if (!sampledProperties[state]) {
                            sampledProperties[state] = true;
                            // 变体与原状态是同一个 BlockState：属性采样借用原状态索引
                            int probe = state < data.states.size() ? state : data.cell(cell);
                            addStateProperties(statesJson.get(state).getAsJsonObject(), data.states.get(probe),
                                    snapshotView, new BlockPos(x, y, z));
                        }
                        if (tints[state] != null) {
                            sample.setWithOffset(tintOrigin, x, y, z);
                            int baseState = state;
                            state = tints[state].at(tintView, sample);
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
                }
            }

            JsonObject root = new JsonObject();
            root.addProperty("id", data.id.toString());
            if (resourcesOnly) {
                root.addProperty("resourcesOnly", true);
            }
            if (!missingModels.isEmpty()) {
                root.add("missingModels", missingModels);
            }
            if (resourceModels > 0) {
                root.addProperty("resourceModels", resourceModels);
            }
            if (data.templateSource != null) {
                root.add("templateSource", data.templateSource);
            }
            if (data.generation != null) {
                root.add("generation", data.generation);
            }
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
            addSkyTexture(sky, resources, "sun", "sun.png");
            addSkyTexture(sky, resources, "moon", "moon_phases.png");
            if (sky.entrySet().size() != 0) root.add("sky", sky);
            atlas.motion.write(root, index -> {
                Sprite sprite = atlas.sprites.get(index);
                JsonArray tile = new JsonArray();
                tile.add(sprite.x);
                tile.add(sprite.y);
                tile.add(sprite.w);
                tile.add(sprite.h);
                return tile;
            });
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
                entity.add("box", previews.bounds(snap));
                entity.addProperty("nbt", snap.nbt);
                entities.add(entity);
            }
            root.add("entities", entities);
            previews.writeSprites(root, atlasImage);
            if (data.meta != null) {
                root.add("meta", data.meta);
            }
            if (data.colors != null) {
                root.add("colors", data.colors);
            }
            if (data.terrainMissing) {
                root.addProperty("terrainMissing", true);
            }
            finishWith(new Result(root, atlasImage));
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
    private static void captureLiveBlockEntities(StructureData data, BlockPos origin, StructureAtlas atlas,
                                                 List<Quad> out, java.util.Set<Integer> hidden) {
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
            // 刷怪笼的渲染器只输出内部生物。隐藏整格会连静止的笼体一起丢失。
            int si = data.cell(cell);
            if (si >= 0 && StructureSpawners.handles(data.states.get(si))) continue;
            int x = cell % data.sizeX;
            int z = (cell / data.sizeX) % data.sizeZ;
            int y = cell / (data.sizeX * data.sizeZ);
            try {
                var blockEntity = level.getBlockEntity(origin.offset(x, y, z));
                List<BlockEntityModelCapture.Quad> quads = BlockEntityModelCapture.capture(blockEntity);
                if (StructureMesh.appendCaptured(out, quads, atlas, x, y, z, List.of())) {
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

    /** 附录：把任意一组四边形写成前端图集 UV 数据。 */
    private static void appendQuadList(List<Quad> quads, JsonArray opaque, JsonArray alpha,
                                       BufferedImage atlasImage, StructureAtlas atlas) {
        for (Quad quad : quads) {
            Sprite sprite = atlas.sprites.get(quad.sprite);
            if (sprite == null) {
                continue;
            }
            JsonArray target = sprite.blended && StructureAtlas.quadBlended(sprite, quad.uv)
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

    private static void appendQuadJson(JsonArray out, Quad quad, Sprite sprite, BufferedImage atlasImage) {
        for (int v = 0; v < 4; v++) {
            out.add(round(quad.xyz[v * 3]));
            out.add(round(quad.xyz[v * 3 + 1]));
            out.add(round(quad.xyz[v * 3 + 2]));
            // UV 保留浮点精度。四位小数只用于 HTML 压缩，避免 JSON 读到相邻贴图。
            out.add((sprite.x + quad.uv[v * 2] * sprite.w) / atlasImage.getWidth());
            out.add((sprite.y + quad.uv[v * 2 + 1] * sprite.h) / atlasImage.getHeight());
        }
        out.add(round(quad.r));
        out.add(round(quad.g));
        out.add(round(quad.b));
    }

    private static void addAll(List<BakedQuad> out, List<BakedQuad> quads) {
        if (quads != null && !quads.isEmpty()) {
            out.addAll(quads);
        }
    }

    /**
     * 选区导出：按格子重新取一遍方块模型，带上真实世界坐标的模型数据。
     *
     * <p>连接纹理、覆盖率这类外观由 {@code BakedModel#getQuads(state, side, rand, modelData, renderType)}
     * 按邻居算出来，和「按状态共享」的旧几何不同。这里先抽几个样本格子比较，
     * 只有确实和状态几何不一致的状态才展开成绝对坐标几何，普通方块仍然按状态共享，
     * 免得把预览文件撑大。
     */
    private static void captureWorldModels(StructureData data, BlockPos origin, StructureAtlas atlas,
                                           BlockColors blockColors, List<List<Quad>> stateQuads,
                                           List<Quad> out, java.util.Set<Integer> hidden) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) {
            return;
        }
        BlockRenderDispatcher dispatcher = mc.getBlockRenderer();
        List<List<Integer>> cellsByState = new ArrayList<>();
        for (int i = 0; i < data.states.size(); i++) {
            cellsByState.add(new ArrayList<>());
        }
        for (int cell = 0; cell < data.cellCount(); cell++) {
            int state = data.cell(cell);
            if (state >= 0 && !hidden.contains(cell)) {
                cellsByState.get(state).add(cell);
            }
        }
        int expanded = 0;
        for (int si = 0; si < data.states.size(); si++) {
            List<Integer> cells = cellsByState.get(si);
            if (cells.isEmpty()) {
                continue;
            }
            BlockState state = data.states.get(si);
            boolean contextual = false;
            for (int i = 0; i < Math.min(3, cells.size()); i++) {
                List<Quad> sample = captureCell(mc, dispatcher, blockColors, data, mc.level, origin, state,
                        cells.get(i), atlas);
                if (sample != null && !sameGeometry(stateQuads.get(si), sample)) {
                    contextual = true;
                    break;
                }
            }
            if (!contextual) {
                continue;
            }
            boolean all = true;
            for (int cell : cells) {
                List<Quad> quads = captureCell(mc, dispatcher, blockColors, data, mc.level, origin, state, cell, atlas);
                if (quads == null) {
                    all = false;
                    continue;
                }
                int cx = cell % data.sizeX;
                int cz = (cell / data.sizeX) % data.sizeZ;
                int cy = cell / (data.sizeX * data.sizeZ);
                for (Quad quad : quads) {
                    for (int v = 0; v < 4; v++) {
                        quad.xyz[v * 3] += cx;
                        quad.xyz[v * 3 + 1] += cy;
                        quad.xyz[v * 3 + 2] += cz;
                    }
                }
                out.addAll(quads);
                hidden.add(cell);
            }
            if (all) {
                // 全部格子都录到了才丢掉状态几何，否则没录到的格子会整个消失
                stateQuads.get(si).clear();
            }
            expanded++;
        }
        if (expanded > 0) {
            ExporterLog.LOG.info("选区连接纹理：{} 个状态按格烘焙，追加 {} 条面片", expanded, out.size());
        }
    }

    /** @return 这一格的局部坐标四边形；取不到模型时返回 null */
    private static List<Quad> captureCell(Minecraft mc, BlockRenderDispatcher dispatcher,
                                          BlockColors blockColors, StructureData data,
                                          net.minecraft.world.level.BlockAndTintGetter view, BlockPos origin,
                                          BlockState state, int cell, StructureAtlas atlas) {
        int x = cell % data.sizeX;
        int z = (cell / data.sizeX) % data.sizeZ;
        int y = cell / (data.sizeX * data.sizeZ);
        BlockPos pos = origin.offset(x, y, z);
        List<Quad> quads = new ArrayList<>();
        try {
            BlockStateModel model = dispatcher.getBlockModel(state);
            List<BakedQuad> all = ModelContextQuads.capture(model, view, state, pos);
            if (all == null) {
                // 这个加载器没有邻居上下文入口，交给调用方按状态共享
                return null;
            }
            for (BakedQuad quad : all) {
                appendQuad(quads, quad, state, blockColors, mc, pos, atlas);
            }
        } catch (Throwable t) {
            ExporterLog.LOG.debug("选区方块模型烘焙失败 {}: {}", pos, t.toString());
            return null;
        }
        return quads;
    }

    /**
     * 结构导出路径（没有实时世界）：用快照视图按邻居烘焙，再按几何去重。
     * 一个状态可能既有填满的拐角，亦有缺角。变体只用于导出，不改变快照。
     * 含流体的状态不参与变体：流体网格按状态绘制，变体会让水体失去归属。
     *
     * @return cell → 调色板变体索引；导出时 blocks 数组用它替代原状态
     */
    private static Map<Integer, Integer> contextualModels(Minecraft mc, BlockRenderDispatcher dispatcher,
                                                          BlockColors blockColors, StructureData data,
                                                          StructureAtlas atlas, List<List<Quad>> stateQuads,
                                                          JsonArray statesJson, List<BlockState> palette,
                                                          java.util.Set<Integer> hidden) {
        if (mc == null || dispatcher == null) {
            return Map.of();
        }
        var view = new StructureTintView(data);
        var origin = data.tintOrigin;
        var variants = new HashMap<Integer, List<Integer>>();
        var result = new HashMap<Integer, Integer>();
        int expanded = 0;
        for (int cell : data.nonAirCells()) {
            int base = data.cell(cell);
            if (base < 0 || hidden.contains(cell)) {
                continue;
            }
            var state = data.states.get(base);
            if (StructureFluids.fluidOnly(state) || !state.getFluidState().isEmpty()) {
                continue;
            }
            List<Quad> quads = captureCell(mc, dispatcher, blockColors, data, view, origin, state, cell, atlas);
            if (quads == null || quads.isEmpty() || sameGeometry(stateQuads.get(base), quads)) {
                continue;
            }
            var indices = variants.computeIfAbsent(base, k -> new ArrayList<>());
            int index = -1;
            for (int variant : indices) {
                if (sameGeometry(stateQuads.get(variant), quads)) {
                    index = variant;
                    break;
                }
            }
            if (index < 0) {
                index = stateQuads.size();
                palette.add(state);
                indices.add(index);
                stateQuads.add(quads);
                // 变体的 statesJson 条目与主循环保持同一套规则
                JsonObject stateJson = new JsonObject();
                stateJson.addProperty("id", state.toString());
                StructureNames.apply(stateJson, state);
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
                expanded++;
                atlas.motion.alias(base, index);
            }
            result.put(cell, index);
        }
        if (!result.isEmpty()) {
            ExporterLog.LOG.info("结构连接纹理：按邻居烘焙 {} 格，新增 {} 种几何", result.size(), expanded);
        }
        return result;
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

    private static List<BakedQuad> allQuads(BlockStateModel model) {
        List<BakedQuad> all = new ArrayList<>();
        RandomSource random = RandomSource.create(42L);
        for (BlockModelPart part : model.collectParts(random)) {
            addAll(all, part.getQuads(null));
            for (Direction direction : Direction.values()) {
                addAll(all, part.getQuads(direction));
            }
        }
        return all;
    }

    private static void appendQuad(List<Quad> out, BakedQuad quad, BlockState state, BlockColors blockColors,
                                   Minecraft mc, BlockPos tintPos, StructureAtlas atlas) {
        TextureAtlasSprite sprite = quad.sprite();
        if (sprite == null) {
            return;
        }
        int[] vertices = quad.vertices();
        if (vertices == null || vertices.length < 32) {
            return;
        }
        int tint = 0xFFFFFF;
        if (quad.tintIndex() >= 0 && blockColors != null && mc != null) {
            try {
                int color = blockColors.getColor(state, mc.level, tintPos, quad.tintIndex());
                if (color != -1) {
                    tint = color & 0xFFFFFF;
                }
            } catch (Throwable ignored) {
                // 取不到染色就按白色
            }
        }
        // 炼药锅等模型也会直接使用灰度水贴图，资源包可能没有提供 tintIndex。
        Quad target = new Quad();
        if (StructureFluids.waterTexture(sprite.contents().name())) {
            target.whiteFallback = StructureFluids.tint(Fluids.WATER, Services.PLATFORM.fluidTint(Fluids.WATER)) & 0xffffff;
            if (tint == 0xFFFFFF) tint = target.whiteFallback;
        }
        float shade = shadeOf(quad.direction());
        target.tintIndex = quad.tintIndex();
        target.shade = shade;
        target.r = ((tint >> 16) & 0xFF) / 255.0F * shade;
        target.g = ((tint >> 8) & 0xFF) / 255.0F * shade;
        target.b = (tint & 0xFF) / 255.0F * shade;
        target.sprite = atlas.indexOf(sprite);
        for (int i = 0; i < 4; i++) {
            int base = i * 8;
            target.xyz[i * 3] = Float.intBitsToFloat(vertices[base]);
            target.xyz[i * 3 + 1] = Float.intBitsToFloat(vertices[base + 1]);
            target.xyz[i * 3 + 2] = Float.intBitsToFloat(vertices[base + 2]);
            target.uv[i * 2] = Float.intBitsToFloat(vertices[base + 4]);
            target.uv[i * 2 + 1] = Float.intBitsToFloat(vertices[base + 5]);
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
     * @return 仅当方块明确不为该部件创建实体时返回 false，禁止后续补画。
     */
    private static boolean appendBlockEntityGeometry(List<Quad> out, BlockState state, CompoundTag tag,
                                                     StructureAtlas atlas) {
        List<BlockEntityModelCapture.Quad> captured;
        try {
            var part = BlockEntityModelCapture.capturePart(state, tag);
            if (part.isEmpty()) return false;
            captured = part.get();
        } catch (Throwable t) {
            ExporterLog.LOG.debug("结构方块实体录制失败 {}: {}", state, t.toString());
            return true;
        }
        StructureMesh.appendCaptured(out, captured, atlas, 0, 0, 0, List.of());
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
    private static boolean appendBlockEntityCubeFromImages(List<Quad> out, BufferedImage[] images,
                                                           StructureAtlas atlas) {
        if (images == null) {
            return false;
        }
        int faces = CUBE_DIRECTIONS.length;
        BufferedImage[] valid = new BufferedImage[faces];
        float[][] regions = new float[faces][];
        boolean any = false;
        for (int f = 0; f < faces; f++) {
            BufferedImage image = f < images.length ? images[f] : null;
            if (image == null) {
                continue;
            }
            int[] pixels = opaqueBounds(image);
            if (pixels == null) {
                continue;
            }
            valid[f] = image;
            regions[f] = new float[]{pixels[0] / (float) FACE_SIZE, pixels[1] / (float) FACE_SIZE,
                    (pixels[2] + 1) / (float) FACE_SIZE, (pixels[3] + 1) / (float) FACE_SIZE};
            any = true;
        }
        if (!any) {
            return false;
        }
        float[] box = boxOfFaces(regions);
        for (int f = 0; f < faces; f++) {
            if (valid[f] == null) {
                continue;
            }
            appendBoxFace(out, f, atlas.add(valid[f]), regions[f], box);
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
    private static boolean appendBillboardFromImages(List<Quad> out, BufferedImage front,
                                                     BufferedImage side, StructureAtlas atlas) {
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

    /** 模型没有面片时的兜底立方体：用粒子图标把六个面贴上。 */
    // 只拦截用粒子造外壳的最后一步：缺失精灵、游戏缺失纹理和水都不能当方块外壳。
    static boolean usableParticle(ResourceLocation id) {
        return !ResourceLocation.withDefaultNamespace("missingno").equals(id) && !StructureFluids.waterTexture(id);
    }

    private static void appendFallbackCube(List<Quad> out, TextureAtlasSprite sprite, StructureAtlas atlas) {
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

    private static float round(float value) {
        return Math.round(value * 10000.0F) / 10000.0F;
    }

    // 每种状态在结构快照中的首个实际位置采样一次，染色副本沿用该形状。
    private static void addStateProperties(JsonObject json, BlockState state, FluidView view, BlockPos pos) {
        addCameraShape(json, state, view, pos);
        try {
            json.addProperty("emission", state.getLightEmission());
            int opacity = state.getLightBlock();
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
        ResourceLocation file = ResourceLocation.fromNamespaceAndPath("minecraft", "textures/environment/" + name);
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
