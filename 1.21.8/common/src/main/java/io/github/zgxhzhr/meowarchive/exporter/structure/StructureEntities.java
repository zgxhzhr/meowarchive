package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockEntityModelCapture;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityIconRenderer;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityModelFallback;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityRenderOptions;
import io.github.zgxhzhr.meowarchive.exporter.structure.StructureData.EntitySnap;
import io.github.zgxhzhr.meowarchive.exporter.structure.StructureMesh.Quad;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.Painting;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * 一次结构导出的实体数据。画作进入常显装饰层，其余实体由生物开关控制。
 *
 * <p>1.21.5 起离屏实体图标是异步回读的（{@link EntityIconRenderer#renderAsync} 在后续帧回调），
 * 所以三维录制仍在 {@link #capture} 里同步做完，贴片只登记异步请求；回调里再裁剪入图集、
 * 写入拾取框和计数。全部请求结束后通过 {@code onIdle} 通知构建会话继续，
 * 图集打包与 {@link #writeSprites} 必须等这次通知之后才进行。
 *
 * <p>{@link EntityIconRenderer#renderAsync} 会原地改写传入实体（移到原点、改写 id、朝向、
 * 速度、重力与计时），且不会还原。贴片回退可能复用选区里的现场实体，因此发起前先做状态快照，
 * 调用返回后立即还原，避免污染世界中的实体。渲染的 scene 绘制是同步完成的，之后只是 GPU 回读。
 * 遇到 OOM 等 {@link Error} 时，先结清待处理计数并通知等待方，再把错误抛给上层。
 */
final class StructureEntities {
    private final StructureAtlas atlas;
    /** 所有贴片回调结束后通知构建会话继续；不关心异步完成时可传 null（目前只有单元测试）。 */
    private final Runnable onIdle;
    private final Map<EntitySnap, JsonArray> boxes = new IdentityHashMap<>();
    private final List<Billboard> sprites = new ArrayList<>();
    private int pendingIcons;
    private int recorded, rebuilt, failed;
    private boolean capturing;

    private record Billboard(EntitySnap snap, int tile, float width, float height) {}

    /**
     * 现场实体状态快照。1.21.5 起 {@link EntityIconRenderer#renderAsync} 会把传入实体挪到原点，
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

    StructureEntities(StructureAtlas atlas, Runnable onIdle) {
        this.atlas = atlas;
        this.onIdle = onIdle;
    }

    JsonArray bounds(EntitySnap snap) {
        return boxes.getOrDefault(snap, new JsonArray());
    }

    /** 仍在等待异步回读的贴片数；构建会话在打包图集前必须等它归零。 */
    int pendingIcons() {
        return pendingIcons;
    }

    /**
     * 按快照逐个尝试：完整录制（优先快照实例，失败换现场实例再试）→ 主模型兜底 → 贴片。
     * 进入贴片回退的实体只登记异步请求，结果由回调补写。
     */
    void capture(StructureData data, BlockPos origin, List<Quad> decorations, List<Quad> entities) {
        if (data.entities.isEmpty()) {
            return;
        }
        var level = Minecraft.getInstance().level;
        if (level == null) {
            return;
        }
        List<Entity> live = new ArrayList<>();
        if (origin != null) {
            AABB area = new AABB(origin.getX(), origin.getY(), origin.getZ(),
                    origin.getX() + data.sizeX, origin.getY() + data.sizeY, origin.getZ() + data.sizeZ);
            live = level.getEntities((Entity) null, area,
                    e -> !(e instanceof Player));
        }
        boolean[] claimed = new boolean[live.size()];
        capturing = true;
        try {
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
                    ResourceLocation type = BuiltInRegistries.ENTITY_TYPE.getKey(candidate.getType());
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
                try {
                    CompoundTag tag = net.minecraft.nbt.TagParser.parseCompoundFully(snap.nbt);
                    // 1.21.8 的 EntityType.create 走 ValueInput，先包一层带注册表上下文的输入
                    net.minecraft.world.level.storage.ValueInput input =
                            net.minecraft.world.level.storage.TagValueInput.create(
                                    net.minecraft.util.ProblemReporter.DISCARDING, level.registryAccess(), tag);
                    entity = net.minecraft.world.entity.EntityType.create(input, level,
                            EntitySpawnReason.COMMAND).orElse(null);
                    // 模板 NBT 里的 Pos 是放置前坐标，不是预览位置。渲染在局部原点进行；
                    // 若保留旧坐标，用 query.position() 驱动的动画（如女仆模型的跟随光环）
                    // 会按该坐标偏移，光环被甩到离本体很高的地方。与实体图标渲染一致，归零。
                    if (entity != null) {
                        entity.setPos(0.0, 0.0, 0.0);
                    }
                    // 动画控制器首次渲染才开始从默认姿势过渡。只推进离线副本的渲染时钟，
                    // 不运行实体逻辑，不改现场实体，也不把副本加入世界。
                    if (entity instanceof net.minecraft.world.entity.TamableAnimal pet && pet.isInSittingPose()) {
                        BlockEntityModelCapture.captureEntity(pet);
                        pet.tickCount += 12;
                    }
                } catch (Exception | LinkageError ignored) {
                    // NBT 复原失败时退回现场的客户端实体
                }
                Entity actual = best < 0 ? null : live.get(best);
                // NBT 优先还原快照；失败后用匹配到的现场实体，保留仅在客户端同步的状态。
                Entity preferred = actual != null ? actual : entity;
                if (preferred == null) {
                    failed++;
                    continue;
                }
                List<Quad> out = preferred instanceof Painting ? decorations : entities;
                if ((entity != null && append(snap, entity, out, false))
                        || (actual != null && actual != entity && append(snap, actual, out, false))) {
                    recorded++;
                } else if (append(snap, preferred, out, true)) {
                    rebuilt++;
                } else {
                    scheduleBillboard(snap, preferred);
                }
            }
        } finally {
            capturing = false;
        }
        if (pendingIcons == 0) logSummary();
    }

    private void logSummary() {
        ExporterLog.LOG.info("结构实体预览：完整录制 {}，主模型 {}，贴片 {}，失败 {}",
                recorded, rebuilt, sprites.size(), failed);
    }

    private boolean append(EntitySnap snap, Entity entity, List<Quad> out, boolean modelOnly) {
        int before = out.size();
        try {
            var quads = modelOnly ? EntityModelFallback.capture(entity) : BlockEntityModelCapture.captureEntity(entity);
            // 部分模型将隐藏骨骼移到数千格外。避免这些面把定位中心拉出结构。
            float limit = Math.max(64f, Math.max(entity.getBbWidth(), entity.getBbHeight()) * 16f);
            List<BlockEntityModelCapture.Quad> kept = new ArrayList<>();
            for (BlockEntityModelCapture.Quad face : quads) {
                if (withinRenderRange(face.xyz, limit)) kept.add(face);
            }
            quads = kept;
            if (quads.isEmpty()) return false;
            List<TextureAtlasSprite> preferred = entity instanceof Painting painting
                    ? StructureSprites.paintingSprites(painting) : List.of();
            StructureMesh.appendCaptured(out, quads, atlas, (float) snap.x, (float) snap.y, (float) snap.z, preferred);
            if (out.size() - before == quads.size()) {
                boxes.put(snap, meshBounds(out, before));
                return true;
            }
        } catch (RuntimeException | LinkageError ex) {
            ExporterLog.LOG.debug("结构实体录制异常 {}", snap.type, ex);
        }
        // 贴图缺失时不能把残缺图层叠到下一次尝试的结果上。
        out.subList(before, out.size()).clear();
        return false;
    }

    static boolean withinRenderRange(float[] xyz, float limit) {
        for (float coordinate : xyz) {
            if (!Float.isFinite(coordinate) || Math.abs(coordinate) > limit) return false;
        }
        return true;
    }

    private static JsonArray meshBounds(List<Quad> out, int before) {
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
        return numbers(box);
    }

    /**
     * 发起一次异步贴片；回调只处理一次（即使渲染器内部因异常重入也只能生效一份）。
     * 空图或全透明图不建图集格子，计入失败。实体在调用前后快照/还原，避免 renderAsync
     * 原地改写世界实体；OOM 等致命错误先结清 pending 再抛出，避免构建会话永久等待。
     */
    private void scheduleBillboard(EntitySnap snap, Entity entity) {
        float width = entity.getBbWidth();
        float height = entity.getBbHeight();
        EntityState saved = EntityState.of(entity);
        AtomicBoolean once = new AtomicBoolean();
        Consumer<BufferedImage> done = image -> {
            if (!once.compareAndSet(false, true)) {
                return;
            }
            try {
                // 回调运行在渲染线程；全透明图不分配图集格子，按失败计入日志
                if (image == null || !addSprite(snap, image, width, height)) {
                    failed++;
                }
            } catch (RuntimeException | LinkageError ex) {
                ExporterLog.LOG.debug("结构实体贴片渲染异常 {}", snap.type, ex);
                failed++;
            } catch (Error err) {
                // 致命错误同样计入失败；finally 会结清 pending 并唤醒等待方，再把错误抛给上层。
                failed++;
                throw err;
            } finally {
                iconDone();
            }
        };
        pendingIcons++;
        try {
            EntityIconRenderer.renderAsync(entity, 64, new EntityRenderOptions(), done);
        } catch (RuntimeException | LinkageError ex) {
            ExporterLog.LOG.debug("结构实体贴片渲染异常 {}", snap.type, ex);
            if (once.compareAndSet(false, true)) {
                failed++;
                iconDone();
            }
        } catch (Error fatal) {
            // OOM 等致命错误不会回调 done；先结清待处理计数并通知等待方，再把错误抛给上层。
            if (once.compareAndSet(false, true)) {
                failed++;
                iconDone();
            }
            throw fatal;
        } finally {
            saved.restore(entity);
        }
    }

    private void iconDone() {
        pendingIcons--;
        if (pendingIcons > 0) return;
        // capture() 还在登记剩余实体时不提前通知，由 capture() 收尾统一记日志
        if (capturing) return;
        logSummary();
        if (onIdle != null) onIdle.run();
    }

    boolean addSprite(EntitySnap snap, BufferedImage image, float width, float height) {
        int left = image.getWidth(), right = -1, top = image.getHeight(), bottom = -1;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                if ((image.getRGB(x, y) >>> 24) < 13) continue;
                left = Math.min(left, x);
                right = Math.max(right, x);
                top = Math.min(top, y);
                bottom = Math.max(bottom, y);
            }
        }
        if (right < left) return false;
        BufferedImage cropped = image.getSubimage(left, top, right - left + 1, bottom - top + 1);
        float scale = Math.max(0.2F, Math.max(width, height)) / Math.max(cropped.getWidth(), cropped.getHeight());
        float w = cropped.getWidth() * scale, h = cropped.getHeight() * scale;
        sprites.add(new Billboard(snap, atlas.add(cropped), w, h));
        float x = (float) snap.x, y = (float) snap.y, z = (float) snap.z;
        boxes.put(snap, numbers(x - w / 2, y, z - w / 2, x + w / 2, y + h, z + w / 2));
        return true;
    }

    void writeSprites(JsonObject root, BufferedImage image) {
        if (sprites.isEmpty()) return;
        JsonArray items = new JsonArray();
        for (Billboard sprite : sprites) {
            var tile = atlas.sprites.get(sprite.tile);
            EntitySnap snap = sprite.snap;
            JsonArray item = numbers((float) snap.x, (float) snap.y, (float) snap.z, sprite.width, sprite.height,
                    (tile.x + 0.5F) / image.getWidth(), (tile.y + 0.5F) / image.getHeight(),
                    (tile.x + tile.w - 0.5F) / image.getWidth(), (tile.y + tile.h - 0.5F) / image.getHeight());
            if (snap.type.toString().equals("minecraft:painting")) item.add(true);
            items.add(item);
        }
        root.add("entitySprites", items);
    }

    private static JsonArray numbers(float... values) {
        JsonArray result = new JsonArray();
        for (float value : values) result.add(value);
        return result;
    }
}
