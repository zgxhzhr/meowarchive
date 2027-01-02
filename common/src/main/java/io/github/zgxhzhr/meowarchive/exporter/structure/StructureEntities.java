package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockEntityModelCapture;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityIconRenderer;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityModelFallback;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityRenderOptions;
import io.github.zgxhzhr.meowarchive.exporter.structure.StructureData.EntitySnap;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntitySpawnRequest;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.painting.Painting;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.phys.AABB;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/**
 * 一次结构导出的实体数据。画作进入常显装饰层，其余实体由生物开关控制。
 *
 * <p>每个快照先走完整录制（真实渲染器，保留装备、姿势、材质和附加层）：优先用 NBT 复原的实体，
 * 失败再用选区内匹配到的现场实体重试；都不行时退回主模型（常规生物主模型或 GeckoLib 适配）；
 * 主模型也失败时用 {@link EntityIconRenderer} 生成 64 像素透明贴片，按可见像素裁剪、底边对齐脚底。
 *
 * <p>26.x 的实体图标是 GPU 异步回读：失败实体的贴片任务在构造阶段启动，由 {@code Build.tick()}
 * 每帧调用 {@link #pollIcons(int)} 等待；全部到齐（或超时）后才继续构建图集。贴片图必须在
 * {@code packAtlas} 之前 {@link StructureModelBuilder.Atlas#add} 进图集，因此这里不提前打包。
 *
 * <p>每次尝试只写一份完整结果：追加前记录目标网格长度，缺贴图、面数不符或异常时撤回本次追加的
 * 全部面片，不影响其它已成功的实体；成功后的拾取框只按本次实际写入的世界坐标顶点计算。
 *
 * <p>{@link EntityIconRenderer#renderAsync} 会原地改写传入实体（移到原点、改写 id、朝向、
 * 速度、重力与计时）且不还原。贴片回退可能复用选区里的现场实体，因此发起前先做状态快照，
 * 调用返回后立即还原；渲染的 scene 绘制同步完成，之后只是 GPU 回读。遇到 OOM 等
 * {@link Error} 时，先把任务标记结束/结清计数，再把错误抛给上层，避免 {@code Build.tick()} 永久等待。
 */
final class StructureEntities {
    private final StructureModelBuilder.Atlas atlas;
    private final Map<EntitySnap, JsonArray> boxes = new IdentityHashMap<>();
    private final List<Billboard> sprites = new ArrayList<>();
    private final List<IconJob> jobs = new ArrayList<>();
    private boolean iconsFinished;
    private int iconFrames;
    private int recorded;
    private int rebuilt;
    private int failed;

    private record Billboard(EntitySnap snap, int tile, float width, float height) {}

    /**
     * 现场实体状态快照。26.x 的 {@link EntityIconRenderer#renderAsync} 会把传入实体挪到原点，
     * 并改写 id、姿态、旧位置/旧旋转、速度、重力与计时字段；贴片回退可能复用选区里的现场实体，
     * 渲染返回后必须原样还原，否则世界实体被留在原点，后续导出也匹配不到它。
     */
    private record EntityState(int id, double x, double y, double z, double xo, double yo, double zo,
                               float yRot, float xRot, float yRotO, float xRotO,
                               float headRot, float headRotO, float bodyRot, float bodyRotO,
                               double dx, double dy, double dz, boolean noGravity, int tickCount) {
        static EntityState of(Entity entity) {
            var movement = entity.getDeltaMovement();
            boolean living = entity instanceof LivingEntity;
            return new EntityState(entity.getId(), entity.getX(), entity.getY(), entity.getZ(),
                    entity.xo, entity.yo, entity.zo, entity.getYRot(), entity.getXRot(), entity.yRotO,
                    entity.xRotO, entity.getYHeadRot(), living ? ((LivingEntity) entity).yHeadRotO : 0.0F,
                    living ? ((LivingEntity) entity).yBodyRot : 0.0F,
                    living ? ((LivingEntity) entity).yBodyRotO : 0.0F,
                    movement.x, movement.y, movement.z, entity.isNoGravity(), entity.tickCount);
        }

        void restore(Entity entity) {
            entity.setId(id);
            entity.setPos(x, y, z);
            entity.setYRot(yRot);
            entity.setXRot(xRot);
            entity.setYHeadRot(headRot);
            entity.setDeltaMovement(dx, dy, dz);
            entity.setNoGravity(noGravity);
            entity.tickCount = tickCount;
            entity.xo = xo;
            entity.yo = yo;
            entity.zo = zo;
            entity.yRotO = yRotO;
            entity.xRotO = xRotO;
            if (entity instanceof LivingEntity living) {
                living.yHeadRotO = headRotO;
                living.yBodyRot = bodyRot;
                living.yBodyRotO = bodyRotO;
            }
        }
    }

    /** 一个等待异步回读的实体贴片任务；回调可能来自后续帧。 */
    private static final class IconJob {
        final EntitySnap snap;
        float width;
        float height;
        private BufferedImage image;
        private boolean received;
        boolean processed;

        IconJob(EntitySnap snap) {
            this.snap = snap;
        }

        synchronized void set(BufferedImage image) {
            if (received) {
                return;
            }
            this.image = image;
            this.received = true;
        }

        synchronized boolean isDone() {
            return received;
        }

        synchronized void forceFinish() {
            if (!received) {
                image = null;
                received = true;
            }
        }

        synchronized BufferedImage image() {
            return image;
        }
    }

    StructureEntities(StructureModelBuilder.Atlas atlas) {
        this.atlas = atlas;
    }

    JsonArray bounds(EntitySnap snap) {
        return boxes.getOrDefault(snap, new JsonArray());
    }

    /**
     * 同步完成所有三维录制，并为失败的实体启动异步贴片渲染。
     *
     * @param decorations 常显装饰层（画作）
     * @param entities    受生物开关控制的实体层
     */
    void capture(StructureData data, BlockPos origin, List<StructureModelBuilder.Quad> decorations,
                 List<StructureModelBuilder.Quad> entities) {
        if (data.entities.isEmpty()) {
            iconsFinished = true;
            return;
        }
        var level = Minecraft.getInstance().level;
        if (level == null) {
            iconsFinished = true;
            return;
        }
        List<Entity> live = new ArrayList<>();
        if (origin != null) {
            AABB area = new AABB(origin.getX(), origin.getY(), origin.getZ(),
                    origin.getX() + data.sizeX, origin.getY() + data.sizeY, origin.getZ() + data.sizeZ);
            live = level.getEntities((Entity) null, area, e -> !(e instanceof Player));
        }
        boolean[] claimed = new boolean[live.size()];
        for (EntitySnap snap : data.entities) {
            double wx = (origin == null ? 0.0 : origin.getX()) + snap.x;
            double wy = (origin == null ? 0.0 : origin.getY()) + snap.y;
            double wz = (origin == null ? 0.0 : origin.getZ()) + snap.z;
            int best = -1;
            double bestDist = 9.0;
            for (int i = 0; origin != null && i < live.size(); i++) {
                if (claimed[i]) {
                    continue;
                }
                Entity candidate = live.get(i);
                Identifier type = BuiltInRegistries.ENTITY_TYPE.getKey(candidate.getType());
                if (!snap.type.equals(type)) {
                    continue;
                }
                double dx = candidate.getX() - wx;
                double dy = candidate.getY() - wy;
                double dz = candidate.getZ() - wz;
                double dist = dx * dx + dy * dy + dz * dz;
                if (dist < bestDist) {
                    bestDist = dist;
                    best = i;
                }
            }
            if (best >= 0) {
                claimed[best] = true;
            }
            Entity entity = null;
            boolean fromNbt = false;
            try {
                CompoundTag tag = TagParser.parseCompoundFully(snap.nbt);
                ValueInput input = TagValueInput.create(ProblemReporter.DISCARDING,
                        level.registryAccess(), tag);
                entity = EntityType.create(input, level,
                        new EntitySpawnRequest(EntitySpawnReason.COMMAND, true)).orElse(null);
                fromNbt = entity != null;
            } catch (Throwable ignored) {
                // NBT 复原失败时退回现场的客户端实体。
            }
            Entity actual = best < 0 ? null : live.get(best);
            if (entity != null && fromNbt) {
                // 26.x 的活体渲染会读取实体 id 做物品模型随机种子，未加入世界时 id 为 -1 会抛异常。
                entity.setPos(0.0, 0.0, 0.0);
                entity.setId(1);
                // 动画控制器首次渲染才开始从默认姿势过渡。只推进离线副本的渲染时钟，
                // 不运行实体逻辑，不改现场实体，也不把副本加入世界。
                if (entity instanceof net.minecraft.world.entity.TamableAnimal pet && pet.isInSittingPose()) {
                    BlockEntityModelCapture.captureEntity(pet);
                    pet.tickCount += 12;
                }
            }
            Entity preferred = actual != null ? actual : entity;
            if (preferred == null) {
                failed++;
                continue;
            }
            List<StructureModelBuilder.Quad> out = preferred instanceof Painting ? decorations : entities;
            // 快照 NBT 优先；失败后换现场实体重试完整录制。两次都不行才走主模型，然后才是贴片。
            if ((entity != null && append(snap, entity, out, false))
                    || (actual != null && actual != entity && append(snap, actual, out, false))) {
                recorded++;
            } else if (append(snap, preferred, out, true)) {
                rebuilt++;
            } else {
                startBillboard(snap, preferred);
            }
        }
        if (jobs.isEmpty()) {
            logCounts();
            iconsFinished = true;
        }
    }

    /**
     * 等待异步贴片回读。全部到齐（或超过等待上限）时把贴片图加进图集并返回 true；
     * 仍有任务未完成时返回 false，由 {@code Build.tick()} 继续等下一帧。
     */
    boolean pollIcons(int waitFrames) {
        if (iconsFinished) {
            return true;
        }
        boolean all = true;
        for (IconJob job : jobs) {
            if (!job.isDone()) {
                all = false;
                break;
            }
        }
        if (!all) {
            iconFrames++;
            if (iconFrames < waitFrames) {
                return false;
            }
            // 超时：没回读到的贴片按失败处理，不能让构建永远卡住。
            for (IconJob job : jobs) {
                job.forceFinish();
            }
        }
        finishIcons();
        return true;
    }

    /** 处理已回读的贴片：裁剪、按实体宽高确定显示尺寸、加入图集并记录拾取框。幂等。 */
    void finishIcons() {
        if (iconsFinished) {
            return;
        }
        iconsFinished = true;
        Error fatal = null;
        for (IconJob job : jobs) {
            if (job.processed) {
                continue;
            }
            job.processed = true;
            BufferedImage image = job.image();
            try {
                if (image == null || !addSprite(job.snap, image, job.width, job.height)) {
                    failed++;
                }
            } catch (RuntimeException | LinkageError ex) {
                ExporterLog.LOG.debug("结构实体贴片处理异常 {}", job.snap.type, ex);
                failed++;
            } catch (Error err) {
                // 先继续结清其余贴片并计数，循环结束再抛致命错误，避免未处理任务半途挂起。
                failed++;
                if (fatal == null) {
                    fatal = err;
                }
            }
        }
        logCounts();
        if (fatal != null) {
            throw fatal;
        }
    }

    private void logCounts() {
        ExporterLog.LOG.info("结构实体预览：完整录制 {}，主模型 {}，贴片 {}，失败 {}",
                recorded, rebuilt, sprites.size(), failed);
    }

    private void startBillboard(EntitySnap snap, Entity entity) {
        EntityState saved = EntityState.of(entity);
        IconJob job = new IconJob(snap);
        jobs.add(job);
        try {
            EntityIconRenderer.renderAsync(entity, 64, new EntityRenderOptions(), job::set);
            // 取渲染器归一化之后的包围盒尺寸，贴片高度与拾取框都与完整渲染保持一致。
            job.width = entity.getBbWidth();
            job.height = entity.getBbHeight();
        } catch (RuntimeException | LinkageError ex) {
            ExporterLog.LOG.debug("结构实体贴片渲染异常 {}", snap.type, ex);
            job.set(null);
        } catch (Error fatal) {
            // OOM 等致命错误不会回调；先把本次任务标记结束（按失败计），避免 Build.tick 一直等待。
            job.set(null);
            throw fatal;
        } finally {
            saved.restore(entity);
        }
    }

    private boolean append(EntitySnap snap, Entity entity, List<StructureModelBuilder.Quad> out,
                           boolean modelOnly) {
        int before = out.size();
        try {
            List<BlockEntityModelCapture.Quad> quads = modelOnly
                    ? EntityModelFallback.capture(entity)
                    : BlockEntityModelCapture.captureEntity(entity);
            // 部分模型将隐藏骨骼移到数千格外。避免这些面把定位中心拉出结构。
            float limit = Math.max(64f, Math.max(entity.getBbWidth(), entity.getBbHeight()) * 16f);
            List<BlockEntityModelCapture.Quad> kept = new ArrayList<>();
            for (BlockEntityModelCapture.Quad face : quads) {
                if (withinRenderRange(face.xyz, limit)) kept.add(face);
            }
            quads = kept;
            if (quads.isEmpty()) {
                return false;
            }
            float ox = (float) snap.x;
            float oy = (float) snap.y;
            float oz = (float) snap.z;
            for (BlockEntityModelCapture.Quad source : quads) {
                StructureModelBuilder.Quad quad = new StructureModelBuilder.Quad();
                for (int v = 0; v < 4; v++) {
                    quad.xyz[v * 3] = source.xyz[v * 3] + ox;
                    quad.xyz[v * 3 + 1] = source.xyz[v * 3 + 1] + oy;
                    quad.xyz[v * 3 + 2] = source.xyz[v * 3 + 2] + oz;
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
            }
            // 缺贴图时不能把残缺图层叠到下一次尝试的结果上；面数必须与采集结果一致。
            if (out.size() - before != quads.size()) {
                out.subList(before, out.size()).clear();
                return false;
            }
            float[] box = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE,
                    -Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
            for (int q = before; q < out.size(); q++) {
                float[] xyz = out.get(q).xyz;
                for (int i = 0; i < xyz.length; i++) {
                    int axis = i % 3;
                    box[axis] = Math.min(box[axis], xyz[i]);
                    box[axis + 3] = Math.max(box[axis + 3], xyz[i]);
                }
            }
            JsonArray limits = new JsonArray();
            for (float value : box) {
                limits.add(round(value));
            }
            boxes.put(snap, limits);
            return true;
        } catch (RuntimeException | LinkageError ex) {
            ExporterLog.LOG.debug("结构实体录制异常 {}", snap.type, ex);
            // 异常时本次追加可能已写了一半，整段撤回，保持「一次尝试只留一份完整结果」。
            out.subList(before, out.size()).clear();
            return false;
        }
    }

    boolean addSprite(EntitySnap snap, BufferedImage image, float width, float height) {
        int left = image.getWidth(), right = -1, top = image.getHeight(), bottom = -1;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                if ((image.getRGB(x, y) >>> 24) < 13) {
                    continue;
                }
                left = Math.min(left, x);
                right = Math.max(right, x);
                top = Math.min(top, y);
                bottom = Math.max(bottom, y);
            }
        }
        if (right < left) {
            return false;
        }
        BufferedImage cropped = image.getSubimage(left, top, right - left + 1, bottom - top + 1);
        float scale = Math.max(0.2F, Math.max(width, height))
                / Math.max(cropped.getWidth(), cropped.getHeight());
        float w = cropped.getWidth() * scale;
        float h = cropped.getHeight() * scale;
        sprites.add(new Billboard(snap, atlas.add(cropped), w, h));
        float x = (float) snap.x, y = (float) snap.y, z = (float) snap.z;
        boxes.put(snap, numbers(x - w / 2, y, z - w / 2, x + w / 2, y + h, z + w / 2));
        return true;
    }

    void writeSprites(JsonObject root, BufferedImage image) {
        if (sprites.isEmpty()) {
            return;
        }
        JsonArray items = new JsonArray();
        for (Billboard sprite : sprites) {
            StructureModelBuilder.Sprite tile = atlas.sprites.get(sprite.tile);
            EntitySnap snap = sprite.snap;
            JsonArray item = numbers((float) snap.x, (float) snap.y, (float) snap.z,
                    sprite.width, sprite.height,
                    (tile.x + 0.5F) / image.getWidth(), (tile.y + 0.5F) / image.getHeight(),
                    (tile.x + tile.w - 0.5F) / image.getWidth(),
                    (tile.y + tile.h - 0.5F) / image.getHeight());
            // 画作贴片随建筑常显，不受生物开关控制。
            if (snap.type.toString().equals("minecraft:painting")) {
                item.add(true);
            }
            items.add(item);
        }
        root.add("entitySprites", items);
    }

    private static JsonArray numbers(float... values) {
        JsonArray result = new JsonArray();
        for (float value : values) {
            result.add(value);
        }
        return result;
    }

    static boolean withinRenderRange(float[] xyz, float limit) {
        for (float coordinate : xyz) {
            if (!Float.isFinite(coordinate) || Math.abs(coordinate) > limit) return false;
        }
        return true;
    }

    private static float round(float value) {
        return Math.round(value * 10000.0F) / 10000.0F;
    }
}
