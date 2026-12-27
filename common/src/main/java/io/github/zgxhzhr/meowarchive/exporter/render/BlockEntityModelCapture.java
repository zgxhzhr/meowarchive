package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderDispatcher;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.joml.Vector3fc;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 把方块实体渲染器真正画出来的几何录下来，供结构预览当普通面片显示。
 *
 * <p>箱子、头颅、旗帜这些方块在方块模型里是空的，几何由 {@code BlockEntityRenderer}
 * 在运行时提交给 {@link SubmitNodeCollector}。26.x 的渲染管线改成了「提取渲染状态 → 提交节点」，
 * 这里换上一个「只记不画」的提交器：顶点位置按传入的 PoseStack 变换后落在方块局部 0~1 空间，
 * UV 保持 0~1，颜色、贴图按提交时携带的 RenderType 分组还原。
 *
 * <p>贴图不再局限于方块图集：每个 RenderType 的纹理状态里带着完整的
 * {@code textures/entity/...} 路径，交给调用方一起打进图集即可。
 * 任何一个渲染器出错时返回空表，由调用方退回原来的六面离屏渲染，不能让整个结构导出失败。
 */
public final class BlockEntityModelCapture {
    static final int LIGHT = 0xF000F0;

    /** 录制出来的一条四边形（顶点顺序为逆时针，颜色已乘上方向明暗）。 */
    public static final class Quad {
        public final float[] xyz = new float[12];
        public final float[] uv = new float[8];
        public float r = 1.0F;
        public float g = 1.0F;
        public float b = 1.0F;
        public Identifier texture;
    }

    /** RenderType → 纹理路径。RenderType 没有公开取纹理的入口，只能反射进状态对象。 */
    private static final Map<RenderType, Optional<Identifier>> TEXTURES = new IdentityHashMap<>();

    private BlockEntityModelCapture() {
    }

    /**
     * @param state 方块状态，决定方块实体类型与渲染器
     * @param tag   代表这一状态的方块实体 NBT，可为 null
     * @return 录到的四边形；没有渲染器或一条都没录到时返回空表
     */
    public static List<Quad> capture(BlockState state, CompoundTag tag) {
        if (state == null) return List.of();
        return capturePart(state, tag).orElseGet(List::of);
    }

    /**
     * 多格方块的类型注册表只校验方块种类，具体哪一格创建实体由方块自己决定。
     * empty 表示该部件明确没有实体，不应补画外壳。存在但为空的列表表示未录到面片，仍可兜底。
     */
    public static Optional<List<Quad>> capturePart(BlockState state, CompoundTag tag) {
        if (state.getBlock() instanceof EntityBlock factory) {
            BlockEntity entity;
            try {
                entity = factory.newBlockEntity(BlockPos.ZERO, state);
            } catch (RuntimeException | LinkageError failure) {
                ExporterLog.LOG.debug("方块实体创建失败，尝试注册类型 {}", state, failure);
                return Optional.of(capture(BlockIconRenderer.createBlockEntity(state, tag)));
            }
            if (entity == null) {
                // 移动活塞等由专用逻辑创建，模板中存在实体记录时仍尝试恢复。
                if (tag == null || !tag.contains("id")) return Optional.empty();
                return Optional.of(capture(BlockIconRenderer.createBlockEntity(state, tag)));
            }
            return Optional.of(capture(BlockIconRenderer.prepareBlockEntity(entity, tag)));
        }
        // 普通方块不必逐状态扫描整个方块实体注册表。
        return Optional.of(tag == null ? List.of() : capture(BlockIconRenderer.createBlockEntity(state, tag)));
    }

    /**
     * 录制世界里真实存在的方块实体：模组多方块机器（整座神社这类）的几何只有
     * 真正的方块实体实例才画得出来，光靠状态 + NBT 复刻出来的副本往往缺运行态字段。
     *
     * <p>返回的顶点仍在方块局部空间（渲染器不接收世界平移），由调用方按方块坐标偏移。
     *
     * @param blockEntity 客户端世界里的方块实体，可为 null
     * @return 录到的四边形；没有渲染器或一条都没录到时返回空表
     */
    public static List<Quad> capture(BlockEntity blockEntity) {
        List<Quad> out = new ArrayList<>();
        Minecraft mc = Minecraft.getInstance();
        if (blockEntity == null || mc.level == null) {
            return out;
        }
        try {
            BlockEntityRenderDispatcher dispatcher = mc.getBlockEntityRenderDispatcher();
            dispatcher.prepare(Vec3.ZERO);
            BlockEntityRenderer<?, ?> renderer = dispatcher.getRenderer(blockEntity);
            if (renderer == null) {
                return out;
            }
            BlockEntityRenderState state = dispatcher.tryExtractRenderState(blockEntity, 0.0F, null,
                    renderer.shouldRenderOffScreen());
            if (state == null) {
                return out;
            }
            state.lightCoords = LIGHT;
            Recorder recorder = new Recorder();
            dispatcher.submit(state, new PoseStack(), recorder, camera());
            return recorder.build(out);
        } catch (Throwable t) {
            // 模组渲染器可能依赖玩家/世界状态，出错就交给调用方退回静态模型
            if (FAILURES++ < 3) {
                ExporterLog.LOG.info("方块实体录制失败 {}: {}", blockEntity.getType(), t.toString());
            } else {
                ExporterLog.LOG.debug("方块实体录制失败 {}: {}", blockEntity.getType(), t.toString());
            }
            return out;
        }
    }

    /**
     * 录制实体的真实模型几何：直接调用实体渲染器，把模型、姿势、装备层与附带效果
     * 真正画出来的四边形收集下来，坐标以实体脚底为原点（与结构和选区坐标一致）。
     */
    public static List<Quad> captureEntity(Entity entity) {
        List<Quad> out = new ArrayList<>();
        Minecraft mc = Minecraft.getInstance();
        if (entity == null || mc.level == null) {
            return out;
        }
        try {
            EntityRenderDispatcher dispatcher = mc.getEntityRenderDispatcher();
            EntityRenderState state = dispatcher.extractEntity(entity, 0.0F);
            state.shadowPieces.clear();
            state.outlineColor = 0;
            state.lightCoords = LIGHT;
            Recorder recorder = new Recorder();
            dispatcher.submit(state, camera(), 0.0, 0.0, 0.0, new PoseStack(), recorder);
            return recorder.build(out);
        } catch (Throwable t) {
            if (ENTITY_FAILURES++ < 3) {
                ExporterLog.LOG.info("实体模型录制失败 {}: {}", entity.getType(), t.toString());
            } else {
                ExporterLog.LOG.debug("实体模型录制失败 {}: {}", entity.getType(), t.toString());
            }
            return out;
        }
    }

    private static int ENTITY_FAILURES;

    @FunctionalInterface
    interface ModelDraw {
        void draw(VertexConsumer vertices) throws ReflectiveOperationException;
    }

    /**
     * 只录制给定贴图的模型本体，不经过 RenderType、提交节点或全局缓冲。
     *
     * <p>常规生物主模型与 GeckoLib 兜底都自己知道主贴图，直接让模型往本类的顶点桶写几何即可；
     * 最后一个待提交顶点在这里补发，避免模型少写一次颜色/UV 而丢掉最后一面。
     */
    static List<Quad> recordModel(Identifier texture, ModelDraw draw) throws ReflectiveOperationException {
        if (texture == null) {
            return List.of();
        }
        Buffer buffer = new Buffer(texture, PrimitiveTopology.QUADS);
        draw.draw(buffer);
        buffer.flushVertex();
        List<Quad> out = new ArrayList<>();
        buffer.emit(out);
        return out;
    }

    /** 录制异常的计数，只把前几次提到 info，避免整片方块实体刷屏。 */
    private static int FAILURES;

    private static CameraRenderState camera() {
        CameraRenderState camera = new CameraRenderState();
        camera.pos = Vec3.ZERO;
        camera.orientation = new Quaternionf();
        camera.initialized = true;
        return camera;
    }

    /** 渲染类型用的贴图；没有纹理状态（纯色/整块着色器）时为空。 */
    private static Optional<Identifier> textureOf(RenderType type) {
        if (type == null) {
            return Optional.empty();
        }
        Optional<Identifier> cached = TEXTURES.get(type);
        if (cached != null) {
            return cached;
        }
        Optional<Identifier> result = Optional.empty();
        try {
            // RenderType -> state(RenderSetup) -> textures 里才是真正绑定的贴图；
            // 直接递归 RenderType 会先撞到 pipeline 里的标识符，导致实体全部丢面片。
            result = directTexture(type);
        } catch (Throwable ignored) {
            // 继续走递归兜底
        }
        if (result.isEmpty()) {
            try {
                // RenderType 没有公开取纹理的入口，纹理状态保存在私有字段里，
                // 不受映射名影响地递归找 Identifier。
                result = findTexture(type, 0, new IdentityHashMap<>());
            } catch (Throwable t) {
                result = Optional.empty();
            }
        }
        TEXTURES.put(type, result);
        return result;
    }

    private static Optional<Identifier> directTexture(Object renderType) {
        try {

            Object setup = null;
            for (Class<?> c = renderType.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field field : c.getDeclaredFields()) {
                    if ("state".equals(field.getName())) {
                        field.setAccessible(true);
                        setup = field.get(renderType);
                        break;
                    }
                }
                if (setup != null) {
                    break;
                }
            }
            if (setup == null) {
                return Optional.empty();
            }
            Object map = null;
            for (Field field : setup.getClass().getDeclaredFields()) {
                if ("textures".equals(field.getName())) {
                    field.setAccessible(true);
                    map = field.get(setup);
                    break;
                }
            }
            if (map instanceof Map<?, ?> textures) {
                for (Object binding : textures.values()) {
                    if (binding == null) {
                        continue;
                    }
                    for (Field field : binding.getClass().getDeclaredFields()) {
                        field.setAccessible(true);
                        Object value = field.get(binding);
                        if (value instanceof Identifier id) {
                            return Optional.of(id);
                        }
                    }
                }
            }
            return Optional.empty();
        } catch (Throwable ignored) {
            return Optional.empty();
        }
    }

    private static Optional<Identifier> findTexture(Object owner, int depth,
                                                    IdentityHashMap<Object, Boolean> seen) {
        if (owner == null || depth > 8 || seen.put(owner, Boolean.TRUE) != null) {
            return Optional.empty();
        }
        if (owner instanceof Identifier location) {
            return Optional.of(location);
        }
        if (owner instanceof Optional<?> optional) {
            return optional.isPresent() ? findTexture(optional.get(), depth + 1, seen)
                    : Optional.empty();
        }
        if (owner instanceof Map<?, ?> map) {
            for (Object value : map.values()) {
                Optional<Identifier> found = findTexture(value, depth + 1, seen);
                if (found.isPresent()) {
                    return found;
                }
            }
            return Optional.empty();
        }
        if (owner instanceof Iterable<?> iterable) {
            for (Object value : iterable) {
                Optional<Identifier> found = findTexture(value, depth + 1, seen);
                if (found.isPresent()) {
                    return found;
                }
            }
            return Optional.empty();
        }
        Class<?> type = owner.getClass();
        if (type.isPrimitive() || type.isEnum() || type == String.class
                || type.getName().startsWith("java.")) {
            return Optional.empty();
        }
        for (Class<?> current = type; current != null && current != Object.class;
             current = current.getSuperclass()) {
            for (Field field : current.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers())
                        || field.getType().isPrimitive()) {
                    continue;
                }
                try {
                    field.setAccessible(true);
                    Optional<Identifier> found = findTexture(field.get(owner), depth + 1, seen);
                    if (found.isPresent()) {
                        return found;
                    }
                } catch (Throwable ignored) {
                    // 单个字段读不了就跳过
                }
            }
        }
        return Optional.empty();
    }

    /** 一个顶点桶的键：贴图 + 图元模式；同一渲染器常会换贴图，不能混在一组。 */
    private record Key(Identifier texture, PrimitiveTopology mode) {
    }

    /** 只记不画的提交器：渲染器提交模型、方块模型、自定义几何时直接录成顶点。 */
    @SuppressWarnings({"rawtypes", "unchecked"})
    private static final class Recorder implements SubmitNodeCollector {
        private final Map<Key, Buffer> buffers = new LinkedHashMap<>();

        /** 附魔光效在原版是特殊着色器叠层，录成普通四边形会变成不透明紫块，必须跳过。 */
        private static boolean isGlint(RenderType type) {
            if (type == null) {
                return false;
            }
            try {
                Class<?> types = Class.forName("net.minecraft.client.renderer.rendertype.RenderTypes");
                for (String name : new String[]{"armorEntityGlint", "entityGlint", "glint", "glintTranslucent"}) {
                    try {
                        if (types.getMethod(name).invoke(null) == type) {
                            return true;
                        }
                    } catch (Throwable ignored) {
                        // 不同版本方法名可能不同
                    }
                }
            } catch (Throwable ignored) {
                // 取不到注册表时继续走贴图判断
            }
            Identifier texture = textureOf(type).orElse(null);
            if (texture != null && texture.getPath().contains("glint")) {
                return true;
            }
            try {
                String text = String.valueOf(type).toLowerCase();
                return text.contains("glint");
            } catch (Throwable ignored) {
                return false;
            }
        }

        private Buffer bufferFor(RenderType type) {
            Identifier texture = textureOf(type).orElse(TextureAtlas.LOCATION_BLOCKS);
            PrimitiveTopology mode = type != null ? type.primitiveTopology() : PrimitiveTopology.QUADS;
            return buffer(texture, mode);
        }

        private Buffer buffer(Identifier texture, PrimitiveTopology mode) {
            return buffers.computeIfAbsent(new Key(texture, mode), key -> new Buffer(key.texture(), key.mode()));
        }

        private Buffer bufferForSprite(RenderType type, TextureAtlasSprite sprite) {
            if (sprite != null) {
                Identifier source = null;
                try {
                    source = sprite.contents().name();
                } catch (Throwable ignored) {
                    // 取不到源贴图就退回 RenderType 的纹理
                }
                if (source != null && !source.getPath().startsWith("textures/atlas/")) {
                    PrimitiveTopology mode = type != null ? type.primitiveTopology() : PrimitiveTopology.QUADS;
                    return buffer(source, mode);
                }
            }
            return bufferFor(type);
        }

        @Override
        public SubmitNodeCollector order(int order) {
            return this;
        }

        @Override
        public <S> void submitModel(Model<? super S> model, S state, PoseStack poseStack,
                                    RenderType renderType, int lightCoords, int overlayCoords,
                                    int tintedColor, net.minecraft.client.renderer.texture.UvMapping uvMapping,
                                    int outlineColor) {
            if (model == null || renderType == null || isGlint(renderType)) {
                return;
            }
            try {
                VertexConsumer consumer = bufferFor(renderType);
                if (uvMapping instanceof TextureAtlasSprite sprite) {
                    consumer = bufferForSprite(renderType, sprite);
                } else if (uvMapping != null) {
                    consumer = uvMapping.wrap(bufferFor(renderType));
                }
                poseStack.pushPose();
                model.setupAnim(state);
                model.renderToBuffer(poseStack, consumer, lightCoords, overlayCoords, tintedColor);
                poseStack.popPose();
            } catch (Throwable t) {
                ExporterLog.LOG.debug("方块实体模型录制失败: {}", t.toString());
            }
        }

        @Override
        public <S> void submitCrumblingOverlay(Model<? super S> model, S state, PoseStack poseStack,
                                               RenderType renderType, int lightCoords, int overlayCoords,
                                               int tintedColor,
                                               net.minecraft.client.renderer.feature.ModelFeatureRenderer
                                                       .CrumblingOverlay crumblingOverlay) {
        }

        @Override
        public void submitBlockModel(PoseStack poseStack, RenderType renderType,
                                     List<BlockStateModelPart> parts, int[] tintLayers,
                                     int lightCoords, int overlayCoords, int outlineColor) {
            if (parts == null || renderType == null) {
                return;
            }
            try {
                Buffer buffer = bufferFor(renderType);
                for (BlockStateModelPart part : parts) {
                    if (part == null) {
                        continue;
                    }
                    recordQuads(buffer, poseStack.last(), part.getQuads(null), tintLayers);
                    for (net.minecraft.core.Direction direction : net.minecraft.core.Direction.values()) {
                        recordQuads(buffer, poseStack.last(), part.getQuads(direction), tintLayers);
                    }
                }
            } catch (Throwable t) {
                ExporterLog.LOG.debug("方块实体方块模型录制失败: {}", t.toString());
            }
        }

        @Override
        public void submitItem(PoseStack poseStack, ItemDisplayContext displayContext,
                               int lightCoords, int overlayCoords, int outlineColor,
                               int[] tintLayers,
                               net.minecraft.client.resources.model.geometry.ItemQuads itemQuads,
                               ItemStackRenderState.FoilType foilType) {
            if (itemQuads == null) {
                return;
            }
            try {
                java.util.List<BakedQuad> list = itemQuads.all();
                if (list == null) {
                    return;
                }
                PoseStack.Pose pose = poseStack.last();
                for (BakedQuad quad : list) {
                    if (quad == null) {
                        continue;
                    }
                    TextureAtlasSprite sprite = quad.materialInfo() != null
                            ? quad.materialInfo().sprite() : null;
                    Identifier texture = null;
                    if (sprite != null) {
                        try {
                            texture = sprite.contents().name();
                        } catch (Throwable ignored) {
                            // 取不到源贴图时退回物品图集
                        }
                    }
                    if (texture != null && !texture.getPath().startsWith("textures/atlas/")) {
                        // 物品模型里的方块等可能来自方块图集或其它源贴图，
                        // 统一按四边形自己的精灵把 UV 还原成源贴图局部 0~1。
                        Buffer buffer = buffer(texture, PrimitiveTopology.QUADS);
                        recordItemQuad(buffer, pose, quad, tintLayers, sprite);
                    } else {
                        Identifier atlas = texture != null ? texture : TextureAtlas.LOCATION_ITEMS;
                        Buffer buffer = buffer(atlas, PrimitiveTopology.QUADS);
                        recordQuads(buffer, pose, java.util.List.of(quad), tintLayers);
                    }
                }
            } catch (Throwable t) {
                ExporterLog.LOG.debug("方块实体物品模型录制失败: {}", t.toString());
            }
        }

        /** 物品四边形：UV 是所属精灵的图集坐标，按精灵矩形还原到源贴图局部 0~1。 */
        private static void recordItemQuad(Buffer buffer, PoseStack.Pose pose, BakedQuad quad,
                                           int[] tintLayers, TextureAtlasSprite sprite) {
            BakedQuad.MaterialInfo info = quad.materialInfo();
            int color = 0xFFFFFF;
            if (tintLayers != null && info != null) {
                int layer = info.tintIndex();
                if (layer >= 0 && layer < tintLayers.length) {
                    color = tintLayers[layer] & 0xFFFFFF;
                }
            }
            int red = (color >> 16) & 0xFF;
            int green = (color >> 8) & 0xFF;
            int blue = color & 0xFF;
            float u0 = 0.0F;
            float v0 = 0.0F;
            float du = 0.0F;
            float dv = 0.0F;
            if (sprite != null) {
                try {
                    u0 = sprite.getU0();
                    v0 = sprite.getV0();
                    du = sprite.getU1() - u0;
                    dv = sprite.getV1() - v0;
                } catch (Throwable ignored) {
                    // 精灵坐标取不到时保留原始 UV
                }
            }
            for (int i = 0; i < 4; i++) {
                Vector3fc position = quad.position(i);
                Vector3f transformed = pose.pose().transformPosition(position.x(), position.y(),
                        position.z(), new Vector3f());
                long packedUv = quad.packedUV(i);
                float u = UVPair.unpackU(packedUv);
                float v = UVPair.unpackV(packedUv);
                if (du > 1.0E-6F && dv > 1.0E-6F) {
                    u = (u - u0) / du;
                    v = (v - v0) / dv;
                }
                buffer.addVertex(transformed.x(), transformed.y(), transformed.z());
                buffer.setColor(red, green, blue, 255);
                buffer.setUv(u, v);
            }
        }

        @Override
        public void submitCustomGeometry(PoseStack poseStack, RenderType renderType,
                                         SubmitNodeCollector.CustomGeometryRenderer customGeometryRenderer) {
            if (renderType == null || customGeometryRenderer == null) {
                return;
            }
            try {
                Buffer buffer = bufferFor(renderType);
                customGeometryRenderer.render(poseStack.last().copy(), buffer);
            } catch (Throwable t) {
                ExporterLog.LOG.debug("方块实体自定义几何录制失败: {}", t.toString());
            }
        }

        /** 方块模型四边形：位置 0~1 局部坐标经 PoseStack 变换，UV 是图集坐标。 */
        private static void recordQuads(Buffer buffer, PoseStack.Pose pose, List<BakedQuad> quads,
                                        int[] tintLayers) {
            if (quads == null || quads.isEmpty()) {
                return;
            }
            for (BakedQuad quad : quads) {
                if (quad == null) {
                    continue;
                }
                BakedQuad.MaterialInfo info = quad.materialInfo();
                int color = 0xFFFFFF;
                if (tintLayers != null && info != null) {
                    int layer = info.tintIndex();
                    if (layer >= 0 && layer < tintLayers.length) {
                        color = tintLayers[layer] & 0xFFFFFF;
                    }
                }
                int red = (color >> 16) & 0xFF;
                int green = (color >> 8) & 0xFF;
                int blue = color & 0xFF;
                for (int i = 0; i < 4; i++) {
                    Vector3fc position = quad.position(i);
                    Vector3f transformed = pose.pose().transformPosition(position.x(), position.y(),
                            position.z(), new Vector3f());
                    long packedUv = quad.packedUV(i);
                    buffer.addVertex(transformed.x(), transformed.y(), transformed.z());
                    buffer.setColor(red, green, blue, 255);
                    buffer.setUv(UVPair.unpackU(packedUv), UVPair.unpackV(packedUv));
                }
            }
        }

        @Override
        public void submitMovingBlock(PoseStack poseStack, MovingBlockRenderState movingBlockRenderState,
                                      int outlineColor) {
        }

        @Override
        public void submitBreakingBlockModel(PoseStack poseStack,
                                             List<BlockStateModelPart> parts, int progress,
                                             boolean translucent) {
        }

        @Override
        public void submitShadow(PoseStack poseStack, float radius,
                                 List<EntityRenderState.ShadowPiece> pieces) {
        }

        @Override
        public void submitNameTag(PoseStack poseStack, Vec3 nameTagAttachment, int offset,
                                  Component name, boolean seeThrough, int lightCoords,
                                  CameraRenderState camera) {
        }

        @Override
        public void submitText(PoseStack poseStack, float x, float y, FormattedCharSequence string,
                               boolean dropShadow, net.minecraft.client.gui.Font.DisplayMode displayMode,
                               int lightCoords, int color, int backgroundColor, int outlineColor) {
        }

        @Override
        public void submitFlame(PoseStack poseStack, EntityRenderState renderState, Quaternionf rotation) {
        }

        @Override
        public void submitLeash(PoseStack poseStack, EntityRenderState.LeashState leashState) {
        }

        @Override
        public void submitTextBackground(PoseStack poseStack, float x, float y, float width,
                                         float height, int backgroundColor,
                                         net.minecraft.client.gui.Font.DisplayMode displayMode,
                                         int lightCoords) {
        }

        @Override
        public void submitQuadParticleGroup(
                net.minecraft.client.renderer.state.level.QuadParticleRenderState particleGroupRenderer) {
        }

        @Override
        public void submitShapeOutline(PoseStack poseStack,
                                       net.minecraft.world.phys.shapes.VoxelShape shape,
                                       RenderType renderType, int color, float lineWidth,
                                       boolean colored) {
        }

        @Override
        public void submitGizmoPrimitives(
                net.minecraft.client.renderer.gizmos.DrawableGizmoPrimitives.Group group,
                CameraRenderState camera, boolean outlined) {
        }

        List<Quad> build(List<Quad> out) {
            for (Buffer buffer : buffers.values()) {
                buffer.flushVertex();
                buffer.emit(out);
            }
            return out;
        }
    }

    /** 单个纹理桶的顶点收集器。渲染器按 addVertex → setColor/setUv → 下一个 addVertex 调用。 */
    private static final class Buffer implements VertexConsumer {
        private final Identifier texture;
        private final PrimitiveTopology mode;
        private final List<float[]> vertices = new ArrayList<>();
        private float x;
        private float y;
        private float z;
        private float u;
        private float v;
        private float r = 1.0F;
        private float g = 1.0F;
        private float b = 1.0F;
        private boolean pending;

        Buffer(Identifier texture, PrimitiveTopology mode) {
            this.texture = texture;
            this.mode = mode;
        }

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            flushVertex();
            this.x = x;
            this.y = y;
            this.z = z;
            this.u = 0.0F;
            this.v = 0.0F;
            this.r = 1.0F;
            this.g = 1.0F;
            this.b = 1.0F;
            this.pending = true;
            return this;
        }

        @Override
        public VertexConsumer setColor(int red, int green, int blue, int alpha) {
            this.r = red / 255.0F;
            this.g = green / 255.0F;
            this.b = blue / 255.0F;
            return this;
        }

        @Override
        public VertexConsumer setColor(int color) {
            return setColor((color >> 16) & 0xFF, (color >> 8) & 0xFF, color & 0xFF,
                    (color >>> 24) & 0xFF);
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            this.u = u;
            this.v = v;
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer setUv3(float u, float v) {
            return this;
        }

        @Override
        public VertexConsumer setNormal(float x, float y, float z) {
            return this;
        }

        @Override
        public VertexConsumer setLineWidth(float width) {
            return this;
        }

        void flushVertex() {
            if (!pending) {
                return;
            }
            vertices.add(new float[]{x, y, z, u, v, r, g, b});
            pending = false;
        }

        void emit(List<Quad> out) {
            int stride;
            if (mode == PrimitiveTopology.QUADS) {
                stride = 4;
            } else if (mode == PrimitiveTopology.TRIANGLES) {
                stride = 3;
            } else {
                // 线段、调试面片之类不是实体几何，跳过
                return;
            }
            if (vertices.size() < stride) {
                return;
            }
            for (int start = 0; start + stride <= vertices.size(); start += stride) {
                Quad quad = new Quad();
                quad.texture = texture;
                float[] first = vertices.get(start);
                for (int i = 0; i < 4; i++) {
                    // 三角形用第三个顶点补齐成退化四边形，前端索引固定按四顶点走
                    float[] source = vertices.get(start + Math.min(i, stride - 1));
                    quad.xyz[i * 3] = source[0];
                    quad.xyz[i * 3 + 1] = source[1];
                    quad.xyz[i * 3 + 2] = source[2];
                    quad.uv[i * 2] = source[3];
                    quad.uv[i * 2 + 1] = source[4];
                }
                float shade = shadeOf(quad);
                quad.r = first[5] * shade;
                quad.g = first[6] * shade;
                quad.b = first[7] * shade;
                if (degenerate(quad)) {
                    continue;
                }
                out.add(quad);
            }
        }

        private static boolean degenerate(Quad quad) {
            for (int i = 0; i < 12; i++) {
                if (!Float.isFinite(quad.xyz[i])) {
                    return true;
                }
            }
            // 三角形补齐的那个顶点会让面积为零，这里只要求前三点不共线
            float ax = quad.xyz[3] - quad.xyz[0];
            float ay = quad.xyz[4] - quad.xyz[1];
            float az = quad.xyz[5] - quad.xyz[2];
            float bx = quad.xyz[6] - quad.xyz[0];
            float by = quad.xyz[7] - quad.xyz[1];
            float bz = quad.xyz[8] - quad.xyz[2];
            float cx = ay * bz - az * by;
            float cy = az * bx - ax * bz;
            float cz = ax * by - ay * bx;
            return Math.abs(cx) + Math.abs(cy) + Math.abs(cz) < 1.0E-9F;
        }
    }

    /** 按面朝向压暗，和方块模型的方向明暗一致；实体渲染器自己不打方向光。 */
    private static float shadeOf(Quad quad) {
        float ax = quad.xyz[3] - quad.xyz[0];
        float ay = quad.xyz[4] - quad.xyz[1];
        float az = quad.xyz[5] - quad.xyz[2];
        float bx = quad.xyz[6] - quad.xyz[0];
        float by = quad.xyz[7] - quad.xyz[1];
        float bz = quad.xyz[8] - quad.xyz[2];
        float nx = ay * bz - az * by;
        float ny = az * bx - ax * bz;
        float nz = ax * by - ay * bx;
        float ax2 = Math.abs(nx);
        float ay2 = Math.abs(ny);
        float az2 = Math.abs(nz);
        if (ay2 >= ax2 && ay2 >= az2) {
            return ny >= 0.0F ? 1.0F : 0.5F;
        }
        if (ax2 >= az2) {
            return 0.6F;
        }
        return 0.8F;
    }
}
