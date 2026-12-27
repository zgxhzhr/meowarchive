package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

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
 * 在运行时往 {@code MultiBufferSource} 里塞顶点。这里换上一个「只记不画」的缓冲：
 * 顶点位置按传入的 PoseStack 变换后落在方块局部 0~1 空间，UV 保持 0~1，
 * 颜色、贴图按 RenderType 分组还原。
 *
 * <p>贴图不再局限于方块图集：每个 RenderType 的纹理状态里带着完整的
 * {@code textures/entity/...} 路径，交给调用方一起打进图集即可。
 * 任何一个渲染器出错、或者只用了全局缓冲（GeckoLib 一类）时返回空表，
 * 由调用方退回原来的六面离屏渲染，不能让整个结构导出失败。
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
        public ResourceLocation texture;
    }

    /** RenderType → 纹理路径。RenderType 没有公开取纹理的入口，只能反射进状态对象。 */
    private static final Map<RenderType, Optional<ResourceLocation>> TEXTURES = new IdentityHashMap<>();

    private BlockEntityModelCapture() {
    }

    /**
     * @param state 方块状态，决定方块实体类型与渲染器
     * @param tag   代表这一状态的方块实体 NBT，可为 null
     * @return 录到的四边形；没有渲染器或一条都没录到时返回空表
     */
    public static List<Quad> capture(BlockState state, CompoundTag tag) {
        if (state == null) {
            return new ArrayList<>();
        }
        return capturePart(state, tag).orElseGet(ArrayList::new);
    }

    /**
     * 多格方块的类型注册表只校验方块种类，具体哪一格创建实体由方块自己决定。
     * empty 表示该部件明确没有实体，不应补画外壳。存在但为空的列表表示未录到面片，仍可兜底。
     */
    public static Optional<List<Quad>> capturePart(BlockState state, CompoundTag tag) {
        if (state == null) {
            return Optional.of(new ArrayList<>());
        }
        if (state.getBlock() instanceof EntityBlock) {
            EntityBlock factory = (EntityBlock) state.getBlock();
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
        return Optional.of(tag == null ? new ArrayList<>() : capture(BlockIconRenderer.createBlockEntity(state, tag)));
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
        BlockEntityRenderer<BlockEntity> renderer = dispatcherRenderer(blockEntity);
        if (renderer == null) {
            return out;
        }
        Recorder recorder = new Recorder();
        try {
            renderer.render(blockEntity, 0.0F, new PoseStack(), recorder, LIGHT,
                    OverlayTexture.NO_OVERLAY);
        } catch (Throwable t) {
            // 模组渲染器可能依赖玩家/世界状态，出错就交给调用方退回静态模型
            if (FAILURES++ < 3) {
                ExporterLog.LOG.info("方块实体录制失败 {}: {}", blockEntity.getType(), t.toString());
            } else {
                ExporterLog.LOG.debug("方块实体录制失败 {}: {}", blockEntity.getType(), t.toString());
            }
            return out;
        }
        return recorder.build(out);
    }

    /**
     * 录制实体的真实模型几何：直接调用实体渲染器，把模型、姿势、装备层与附带效果
     * 真正画出来的四边形收集下来，坐标以实体脚底为原点（与结构和选区坐标一致）。
     */
    @SuppressWarnings("unchecked")
    public static List<Quad> captureEntity(Entity entity) {
        List<Quad> out = new ArrayList<>();
        Minecraft mc = Minecraft.getInstance();
        if (entity == null || mc.level == null) {
            return out;
        }
        EntityRenderer<Entity> renderer;
        ResourceLocation fallback;
        try {
            renderer = (EntityRenderer<Entity>) (EntityRenderer<?>) mc.getEntityRenderDispatcher()
                    .getRenderer(entity);
            if (renderer == null) {
                return out;
            }
            fallback = renderer.getTextureLocation(entity);
        } catch (Throwable t) {
            return out;
        }
        Recorder recorder = new Recorder(fallback == null ? TextureAtlas.LOCATION_BLOCKS : fallback);
        try {
            PoseStack pose = new PoseStack();
            renderer.render(entity, entity.getYRot(), 1.0F, pose, recorder, LIGHT);
        } catch (Throwable t) {
            if (ENTITY_FAILURES++ < 3) {
                ExporterLog.LOG.info("实体模型录制失败 {}: {}", entity.getType(), t.toString());
            } else {
                ExporterLog.LOG.debug("实体模型录制失败 {}: {}", entity.getType(), t.toString());
            }
            return out;
        }
        return recorder.build(out);
    }

    @FunctionalInterface
    interface ModelDraw {
        void draw(VertexConsumer vertices) throws ReflectiveOperationException;
    }

    /** 只录制给定贴图的模型本体，不再触发可能失败的渲染层或全局缓冲。 */
    static List<Quad> recordModel(ResourceLocation texture, ModelDraw draw) throws ReflectiveOperationException {
        if (texture == null) return List.of();
        Buffer buffer = new Buffer(null, texture);
        draw.draw(buffer);
        buffer.flushVertex();
        List<Quad> out = new ArrayList<>();
        buffer.emit(out);
        return out;
    }

    private static int ENTITY_FAILURES;

    /** 录制异常的计数，只把前几次提到 info，避免整片方块实体刷屏。 */
    private static int FAILURES;

    @SuppressWarnings("unchecked")
    private static BlockEntityRenderer<BlockEntity> dispatcherRenderer(BlockEntity blockEntity) {
        try {
            return (BlockEntityRenderer<BlockEntity>) (BlockEntityRenderer<?>) Minecraft.getInstance()
                    .getBlockEntityRenderDispatcher().getRenderer(blockEntity);
        } catch (Throwable t) {
            return null;
        }
    }

    /** 渲染类型用的贴图；没有纹理状态（纯色/整块着色器）时为空。 */
    private static Optional<ResourceLocation> textureOf(RenderType type) {
        Optional<ResourceLocation> cached = TEXTURES.get(type);
        if (cached != null) {
            return cached;
        }
        Optional<ResourceLocation> result = Optional.empty();
        try {
            // 旧式 RenderType 的 state -> textureState 里才是真正绑定的贴图；
            // 直接递归会先撞到别处的标识符，导致实体全部丢面片。
            result = directTexture(type);
        } catch (Throwable ignored) {
            // 继续走递归兜底
        }
        if (result.isEmpty()) {
            try {
                // RenderType 没有公开取纹理的入口。这里不受映射名影响地在状态对象里找
                // Optional<ResourceLocation>：纹理状态就是靠它保存 {@code textures/entity/...}。
                result = findTexture(type, 0, new IdentityHashMap<>());
            } catch (Throwable t) {
                result = Optional.empty();
            }
        }
        TEXTURES.put(type, result);
        return result;
    }

    private static Optional<ResourceLocation> directTexture(Object renderType) {
        try {
            Object state = null;
            for (Class<?> c = renderType.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field field : c.getDeclaredFields()) {
                    if ("state".equals(field.getName())) {
                        field.setAccessible(true);
                        state = field.get(renderType);
                        break;
                    }
                }
                if (state != null) {
                    break;
                }
            }
            if (state == null) {
                return Optional.empty();
            }
            for (Class<?> sc = state.getClass(); sc != null && sc != Object.class; sc = sc.getSuperclass()) {
                for (Field field : sc.getDeclaredFields()) {
                    if (!"textureState".equals(field.getName())) {
                        continue;
                    }
                    field.setAccessible(true);
                    Object textureState = field.get(state);
                    if (textureState == null) {
                        continue;
                    }
                    for (Class<?> tc = textureState.getClass(); tc != null && tc != Object.class;
                         tc = tc.getSuperclass()) {
                        for (Field tf : tc.getDeclaredFields()) {
                            if (!"texture".equals(tf.getName())) {
                                continue;
                            }
                            tf.setAccessible(true);
                            Object value = tf.get(textureState);
                            if (value instanceof ResourceLocation id) {
                                return Optional.of(id);
                            }
                            if (value instanceof Optional<?> opt
                                    && opt.isPresent() && opt.get() instanceof ResourceLocation id) {
                                return Optional.of(id);
                            }
                        }
                    }
                }
            }
            return Optional.empty();
        } catch (Throwable ignored) {
            return Optional.empty();
        }
    }

    private static Optional<ResourceLocation> findTexture(Object owner, int depth,
                                                          IdentityHashMap<Object, Boolean> seen) {
        if (owner == null || depth > 4 || seen.put(owner, Boolean.TRUE) != null) {
            return Optional.empty();
        }
        if (owner instanceof ResourceLocation location) {
            return Optional.of(location);
        }
        if (owner instanceof Optional<?> optional) {
            return optional.isPresent() && optional.get() instanceof ResourceLocation location
                    ? Optional.of(location) : Optional.empty();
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
                    Optional<ResourceLocation> found = findTexture(field.get(owner), depth + 1, seen);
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

    /** 按 RenderType 分组的顶点桶；同一渲染器常会换贴图，不能混在一组。 */
    private static final class Recorder implements MultiBufferSource {
        private final Map<RenderType, Buffer> buffers = new LinkedHashMap<>();
        private final ResourceLocation fallbackTexture;

        /** 附魔光效在原版是特殊着色器叠层，录成普通四边形会变成不透明紫块，必须跳过。 */
        private static boolean isGlint(RenderType type) {
            if (type == null) {
                return false;
            }
            try {
                if (type == RenderType.armorEntityGlint() || type == RenderType.entityGlint()
                        || type == RenderType.glint() || type == RenderType.glintTranslucent()) {
                    return true;
                }
            } catch (Throwable ignored) {
                // 不同版本方法名可能不同
            }
            Optional<ResourceLocation> texture = textureOf(type);
            if (texture.isPresent() && texture.get().getPath().contains("glint")) {
                return true;
            }
            try {
                return String.valueOf(type).toLowerCase(java.util.Locale.ROOT).contains("glint");
            } catch (Throwable ignored) {
                return false;
            }
        }

        Recorder() {
            this(TextureAtlas.LOCATION_BLOCKS);
        }

        Recorder(ResourceLocation fallbackTexture) {
            this.fallbackTexture = fallbackTexture;
        }

        @Override
        public VertexConsumer getBuffer(RenderType type) {
            if (isGlint(type)) {
                return new Buffer(type, fallbackTexture, true);
            }
            return buffers.computeIfAbsent(type, t -> new Buffer(t, fallbackTexture));
        }

        List<Quad> build(List<Quad> out) {
            for (Buffer buffer : buffers.values()) {
                buffer.flushVertex();
                buffer.emit(out);
            }
            return out;
        }
    }

    /** 单个 RenderType 的顶点收集器。渲染器按 vertex → color/uv → endVertex 的固定节奏写入。 */
    private static final class Buffer implements VertexConsumer {
        private final RenderType type;
        private final ResourceLocation fallbackTexture;
        private final boolean skip;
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

        Buffer(RenderType type, ResourceLocation fallbackTexture) {
            this(type, fallbackTexture, false);
        }

        Buffer(RenderType type, ResourceLocation fallbackTexture, boolean skip) {
            this.type = type;
            this.fallbackTexture = fallbackTexture;
            this.skip = skip;
        }

        @Override
        public VertexConsumer vertex(double x, double y, double z) {
            flushVertex();
            this.x = (float) x;
            this.y = (float) y;
            this.z = (float) z;
            this.u = 0.0F;
            this.v = 0.0F;
            this.r = 1.0F;
            this.g = 1.0F;
            this.b = 1.0F;
            this.pending = true;
            return this;
        }

        @Override
        public VertexConsumer color(int red, int green, int blue, int alpha) {
            this.r = red / 255.0F;
            this.g = green / 255.0F;
            this.b = blue / 255.0F;
            return this;
        }

        @Override
        public VertexConsumer uv(float u, float v) {
            this.u = u;
            this.v = v;
            return this;
        }

        @Override
        public VertexConsumer overlayCoords(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer uv2(int u, int v) {
            return this;
        }

        @Override
        public VertexConsumer normal(float x, float y, float z) {
            return this;
        }

        @Override
        public void endVertex() {
        }

        @Override
        public void defaultColor(int red, int green, int blue, int alpha) {
        }

        @Override
        public void unsetDefaultColor() {
        }

        void flushVertex() {
            if (!pending) {
                return;
            }
            vertices.add(new float[]{x, y, z, u, v, r, g, b});
            pending = false;
        }

        void emit(List<Quad> out) {
            if (skip) {
                return;
            }
            VertexFormat.Mode mode = type == null ? VertexFormat.Mode.QUADS : type.mode();
            int stride;
            if (mode == VertexFormat.Mode.QUADS) {
                stride = 4;
            } else if (mode == VertexFormat.Mode.TRIANGLES) {
                stride = 3;
            } else {
                // 线段、调试面片之类不是实体几何，跳过
                return;
            }
            if (vertices.size() < stride) {
                return;
            }
            // 格雷科技这类模组的机器外观用 cutout/translucent 这种「不带贴图状态」的渲染类型绘制，
            // 真正采样的是方块图集；取不到贴图就退回方块图集，靠 UV 反查精灵
            ResourceLocation texture = type == null ? fallbackTexture : textureOf(type).orElse(fallbackTexture);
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
