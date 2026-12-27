package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.CameraRenderState;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.EntityBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.lang.reflect.Field;
import java.lang.reflect.Proxy;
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
 * 在运行时往提交节点里塞顶点。1.21.10 起方块实体渲染改成「先抽状态、再提交」，
 * 几何通过 {@code SubmitNodeCollector#submitCustomGeometry} 交给渲染管线；这里用一个
 * 只记不画的代理收集器接住自定义几何，把顶点按传入的 PoseStack 变换后落在方块局部
 * 0~1 空间，UV 保持 0~1，颜色、贴图按 RenderType 分组还原。
 *
 * <p>贴图不再局限于方块图集：每个 RenderType 的纹理状态里带着完整的
 * {@code textures/entity/...} 路径，交给调用方一起打进图集即可。
 * 任何一个渲染器出错、或者只用了模型提交（无法拦截自定义顶点）时返回空表，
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
        BlockEntityRenderer<BlockEntity, ?> renderer = dispatcherRenderer(blockEntity);
        if (renderer == null) {
            return out;
        }
        Recorder recorder = new Recorder();
        try {
            submit(renderer, blockEntity, recorder);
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

    @FunctionalInterface
    interface ModelDraw {
        void draw(VertexConsumer vertices) throws ReflectiveOperationException;
    }

    /** 只录制给定贴图的模型本体，不再触发可能失败的渲染层或全局缓冲。 */
    static List<Quad> recordModel(Identifier texture, ModelDraw draw) throws ReflectiveOperationException {
        if (texture == null) return List.of();
        Buffer buffer = new Buffer(null, texture);
        draw.draw(buffer);
        buffer.flushVertex();
        List<Quad> out = new ArrayList<>();
        buffer.emit(out);
        return out;
    }

    /** 录制异常的计数，只把前几次提到 info，避免整片方块实体刷屏。 */
    private static int FAILURES;

    @SuppressWarnings("unchecked")
    private static BlockEntityRenderer<BlockEntity, ?> dispatcherRenderer(BlockEntity blockEntity) {
        try {
            return (BlockEntityRenderer<BlockEntity, ?>) Minecraft.getInstance()
                    .getBlockEntityRenderDispatcher().getRenderer(blockEntity);
        } catch (Throwable t) {
            return null;
        }
    }

    /**
     * 1.21.10 的方块实体渲染器只接受 {@code SubmitNodeCollector}，而它继承的接口在
     * Fabric 与 Forge/NeoForge 上并不一致，没法在 common 里直接实现。这里用动态代理接住
     * {@code submitCustomGeometry} 回调；其他提交方法直接忽略，让调用方走离屏回退。
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void submit(BlockEntityRenderer renderer, BlockEntity blockEntity, Recorder recorder) {
        BlockEntityRenderState state = renderer.createRenderState();
        renderer.extractRenderState(blockEntity, state, 0.0F, Vec3.ZERO, null);
        state.lightCoords = LIGHT;
        SubmitNodeCollector collector = (SubmitNodeCollector) Proxy.newProxyInstance(
                SubmitNodeCollector.class.getClassLoader(),
                new Class<?>[]{SubmitNodeCollector.class},
                (proxy, method, args) -> {
                    switch (method.getName()) {
                        case "submitCustomGeometry":
                            if (args != null && args.length >= 3
                                    && args[0] instanceof PoseStack pose
                                    && args[1] instanceof RenderType type
                                    && args[2] instanceof SubmitNodeCollector.CustomGeometryRenderer geometry) {
                                geometry.render(pose.last(), recorder.getBuffer(type));
                            }
                            return null;
                        case "order":
                            return proxy;
                        case "toString":
                            return "MeowArchiveBlockEntityCapture";
                        case "hashCode":
                            return System.identityHashCode(proxy);
                        case "equals":
                            return args != null && args.length == 1 && proxy == args[0];
                        default:
                            return defaultValue(method.getReturnType());
                    }
                });
        renderer.submit(state, new PoseStack(), collector, new CameraRenderState());
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) {
            return null;
        }
        if (type == boolean.class) {
            return Boolean.FALSE;
        }
        if (type == char.class) {
            return (char) 0;
        }
        if (type == byte.class) {
            return (byte) 0;
        }
        if (type == short.class) {
            return (short) 0;
        }
        if (type == int.class) {
            return 0;
        }
        if (type == long.class) {
            return 0L;
        }
        if (type == float.class) {
            return 0.0F;
        }
        if (type == double.class) {
            return 0.0D;
        }
        return null;
    }

    /**
     * 录制实体渲染器真正提交出来的模型几何：1.21.10 起实体渲染器同样走
     * {@code SubmitNodeCollector}，这里用动态代理接住模型 / 部件 / 自定义几何提交，
     * 把顶点录进离屏四边形，供结构预览里的「包含实体」使用。
     */
    @SuppressWarnings({"unchecked", "rawtypes"})
    public static List<Quad> captureEntity(Entity entity) {
        List<Quad> out = new ArrayList<>();
        Minecraft mc = Minecraft.getInstance();
        if (entity == null || mc.level == null) {
            return out;
        }
        EntityRenderer renderer;
        try {
            renderer = mc.getEntityRenderDispatcher().getRenderer(entity);
            if (renderer == null) {
                return out;
            }
        } catch (Throwable t) {
            return out;
        }
        Recorder recorder = new Recorder();
        try {
            EntityRenderState state = renderer.createRenderState(entity, 1.0F);
            SubmitNodeCollector collector = (SubmitNodeCollector) Proxy.newProxyInstance(
                    SubmitNodeCollector.class.getClassLoader(),
                    new Class<?>[]{SubmitNodeCollector.class},
                    (proxy, method, args) -> {
                        switch (method.getName()) {
                            case "submitModel": {
                                if (args != null && args.length >= 6 && args[0] instanceof Model model) {
                                    PoseStack pose = (PoseStack) args[2];
                                    RenderType type = (RenderType) args[3];
                                    int light = (Integer) args[4];
                                    int overlay = (Integer) args[5];
                                    int color = args.length >= 7 && args[6] instanceof Integer c ? c : -1;
                                    model.renderToBuffer(pose, recorder.getBuffer(type), light, overlay, color);
                                }
                                return null;
                            }
                            case "submitModelPart": {
                                if (args != null && args.length >= 5 && args[0] instanceof ModelPart part) {
                                    PoseStack pose = (PoseStack) args[1];
                                    RenderType type = (RenderType) args[2];
                                    int light = (Integer) args[3];
                                    int overlay = (Integer) args[4];
                                    part.render(pose, recorder.getBuffer(type), light, overlay);
                                }
                                return null;
                            }
                            case "submitCustomGeometry": {
                                if (args != null && args.length >= 3 && args[0] instanceof PoseStack pose
                                        && args[1] instanceof RenderType type
                                        && args[2] instanceof SubmitNodeCollector.CustomGeometryRenderer geometry) {
                                    geometry.render(pose.last(), recorder.getBuffer(type));
                                }
                                return null;
                            }
                            case "order":
                                return proxy;
                            case "toString":
                                return "MeowArchiveEntityCapture";
                            case "hashCode":
                                return System.identityHashCode(proxy);
                            case "equals":
                                return args != null && args.length == 1 && proxy == args[0];
                            default:
                                return defaultValue(method.getReturnType());
                        }
                    });
            renderer.submit(state, new PoseStack(), collector, new CameraRenderState());
        } catch (Throwable t) {
            if (FAILURES++ < 3) {
                ExporterLog.LOG.debug("实体模型录制失败 {}: {}", entity.getType(), t.toString());
            }
        }
        return recorder.build(out);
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

    /** 附魔光效在原版是特殊着色器叠层，录成普通四边形会变成不透明紫块，必须跳过。 */
    private static boolean isGlint(RenderType type) {
        if (type == null) {
            return false;
        }
        for (String className : new String[]{
                "net.minecraft.client.renderer.rendertype.RenderTypes",
                "net.minecraft.client.renderer.RenderType"}) {
            try {
                Class<?> types = Class.forName(className);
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
                // 取不到类时继续尝试下一个/贴图判断
            }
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

    /** 按 RenderType 分组的顶点桶；同一渲染器常会换贴图，不能混在一组。 */
    private static final class Recorder {
        private final Map<RenderType, Buffer> buffers = new LinkedHashMap<>();

        VertexConsumer getBuffer(RenderType type) {
            return buffers.computeIfAbsent(type, Buffer::new);
        }

        List<Quad> build(List<Quad> out) {
            for (Buffer buffer : buffers.values()) {
                if (isGlint(buffer.type)) {
                    continue;
                }
                buffer.flushVertex();
                buffer.emit(out);
            }
            return out;
        }
    }

    /** 单个 RenderType 的顶点收集器。渲染器按 addVertex → setColor/setUv → 下一个 addVertex 调用。 */
    private static final class Buffer implements VertexConsumer {
        private final RenderType type;
        private final Identifier fallbackTexture;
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

        Buffer(RenderType type) {
            this(type, TextureAtlas.LOCATION_BLOCKS);
        }

        Buffer(RenderType type, Identifier fallbackTexture) {
            this.type = type;
            this.fallbackTexture = fallbackTexture;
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
        public VertexConsumer setColor(int packedColor) {
            this.r = ((packedColor >> 16) & 0xFF) / 255.0F;
            this.g = ((packedColor >> 8) & 0xFF) / 255.0F;
            this.b = (packedColor & 0xFF) / 255.0F;
            return this;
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
            Identifier texture = type == null ? fallbackTexture : textureOf(type).orElse(fallbackTexture);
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
