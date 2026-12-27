package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonPrimitive;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityIconRenderer;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityRenderOptions;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityList;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.nbt.JsonToNBT;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.World;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 旧版结构导出的实体预览贴片。
 *
 * <p>1.7.10 固定管线没有可替换的顶点缓冲，无法像 1.14.4 / 1.21.1 那样读取模型部件录制三维网格。
 * 这里用 {@link EntityIconRenderer} 离屏渲染 64 像素透明图，裁掉透明边后放进结构图集，
 * 以脚底中心生成公告板贴片；贴片失败时仍保留实体类型、坐标和 NBT，拾取框留空。
 * 亮度沿用旧版实体图标的原亮度，不套用 1.14.4 的亮度补偿。
 */
final class StructureEntityPreview {
    /** 贴片数量上限，与 1.14.4 / 1.21.1 一致；超限实体按失败计数并保留元数据。 */
    static final int MAX_SPRITES = 96;
    /** 离屏渲染尺寸（像素）。 */
    static final int ICON_SIZE = 64;
    /** alpha 低于该值的像素视为透明（与 1.21.1 的贴片裁剪阈值一致）。 */
    static final int ALPHA_THRESHOLD = 13;
    /** 实体显示尺寸的最小边长（格）。 */
    private static final float MIN_SIZE = 0.2F;
    /** 现场实体匹配的距离平方阈值（3 格）。 */
    private static final double LIVE_RADIUS_SQ = 9.0D;

    private StructureEntityPreview() {
    }

    /** 一张已加入图集的实体贴片。 */
    static final class Sprite {
        final StructureData.EntitySnap snap;
        final int tile;
        final float x;
        final float y;
        final float z;
        final float width;
        final float height;
        final boolean decoration;

        Sprite(StructureData.EntitySnap snap, int tile, float x, float y, float z,
               float width, float height, boolean decoration) {
            this.snap = snap;
            this.tile = tile;
            this.x = x;
            this.y = y;
            this.z = z;
            this.width = width;
            this.height = height;
            this.decoration = decoration;
        }
    }

    /** 一次导出的实体贴片结果：贴片列表与每个快照的拾取框（失败为空数组）。 */
    static final class Capture {
        final Map<StructureData.EntitySnap, JsonArray> boxes = new IdentityHashMap<>();
        final List<Sprite> sprites = new ArrayList<>();

        JsonArray boxOf(StructureData.EntitySnap snap) {
            JsonArray box = boxes.get(snap);
            return box != null ? box : new JsonArray();
        }

        /** 按图集最终排版写出 entitySprites；UV 向内收半个像素。 */
        JsonArray spritesJson(StructureModelBuilder.Atlas atlas, int atlasWidth, int atlasHeight) {
            JsonArray result = new JsonArray();
            for (Sprite sprite : sprites) {
                if (sprite.tile < 0 || sprite.tile >= atlas.sprites.size()) {
                    continue;
                }
                StructureModelBuilder.Sprite tile = atlas.sprites.get(sprite.tile);
                if (tile == null) {
                    continue;
                }
                result.add(spriteJson(sprite, tile.x, tile.y, tile.w, tile.h, atlasWidth, atlasHeight));
            }
            return result;
        }
    }

    // ===== 纯逻辑（可单测，不依赖 GL / 世界） =====

    /** 按 alpha 阈值找可见像素范围：返回 {left, top, right, bottom}（含边界）；全透明返回 null。 */
    static int[] alphaBounds(BufferedImage image) {
        if (image == null) {
            return null;
        }
        int left = image.getWidth();
        int right = -1;
        int top = image.getHeight();
        int bottom = -1;
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                if ((image.getRGB(x, y) >>> 24) < ALPHA_THRESHOLD) {
                    continue;
                }
                if (x < left) {
                    left = x;
                }
                if (x > right) {
                    right = x;
                }
                if (y < top) {
                    top = y;
                }
                if (y > bottom) {
                    bottom = y;
                }
            }
        }
        return right < left ? null : new int[]{left, top, right, bottom};
    }

    /** 裁掉透明边；全透明返回 null。 */
    static BufferedImage cropAlpha(BufferedImage image) {
        int[] bounds = alphaBounds(image);
        if (bounds == null) {
            return null;
        }
        return image.getSubimage(bounds[0], bounds[1],
                bounds[2] - bounds[0] + 1, bounds[3] - bounds[1] + 1);
    }

    /**
     * 显示尺寸：取实体碰撞箱较长边（至少 0.2 格）与裁剪图较长边的比值作为缩放，
     * 宽高按原图比例还原，底边对齐脚底（由 {@link #spriteBox} 完成）。
     */
    static float[] displaySize(int cropWidth, int cropHeight, float bbWidth, float bbHeight) {
        float longest = Math.max(Math.max(bbWidth, bbHeight), MIN_SIZE);
        int pixels = Math.max(1, Math.max(cropWidth, cropHeight));
        float scale = longest / pixels;
        return new float[]{cropWidth * scale, cropHeight * scale};
    }

    /** 贴片拾取框：最小 X、Y、Z 接最大 X、Y、Z；脚底中心定位，宽深相同。 */
    static float[] spriteBox(float x, float y, float z, float width, float height) {
        return new float[]{
                x - width / 2.0F, y, z - width / 2.0F,
                x + width / 2.0F, y + height, z + width / 2.0F
        };
    }

    /** 图集 UV：四周向内收半个像素，避免 NEAREST 采样吃到相邻贴图。 */
    static float[] spriteUv(int tileX, int tileY, int tileW, int tileH, int atlasWidth, int atlasHeight) {
        return new float[]{
                (tileX + 0.5F) / atlasWidth,
                (tileY + 0.5F) / atlasHeight,
                (tileX + tileW - 0.5F) / atlasWidth,
                (tileY + tileH - 0.5F) / atlasHeight
        };
    }

    /** 画作是常显装饰：关闭生物开关时仍然显示。旧版实体类型已在采集时归一为 minecraft:painting。 */
    static boolean isDecorationType(ResourceLocation type) {
        return type != null && "painting".equals(type.getResourcePath());
    }

    /** 贴片数量是否已达上限（超限实体按失败计数，保留元数据与空拾取框）。 */
    static boolean reachedLimit(int spriteCount) {
        return spriteCount >= MAX_SPRITES;
    }

    /** 贴片拾取框 JSON（3 位小数，与旧版几何输出一致）。 */
    static JsonArray boxJson(float x, float y, float z, float width, float height) {
        JsonArray json = new JsonArray();
        for (float value : spriteBox(x, y, z, width, height)) {
            json.add(new JsonPrimitive(round(value)));
        }
        return json;
    }

    /**
     * 贴片记录：[x, y, z, width, height, u0, v0, u1, v1]；
     * 画作（常显装饰）在末尾追加 true。位置保留 3 位小数，UV 保留原始精度。
     */
    static JsonArray spriteJson(Sprite sprite, int tileX, int tileY, int tileW, int tileH,
                                int atlasWidth, int atlasHeight) {
        JsonArray item = new JsonArray();
        item.add(new JsonPrimitive(round(sprite.x)));
        item.add(new JsonPrimitive(round(sprite.y)));
        item.add(new JsonPrimitive(round(sprite.z)));
        item.add(new JsonPrimitive(round(sprite.width)));
        item.add(new JsonPrimitive(round(sprite.height)));
        for (float value : spriteUv(tileX, tileY, tileW, tileH, atlasWidth, atlasHeight)) {
            item.add(new JsonPrimitive(value));
        }
        if (sprite.decoration) {
            item.add(new JsonPrimitive(Boolean.TRUE));
        }
        return item;
    }

    // ===== 采集（需要客户端世界与 GL 上下文） =====

    /**
     * 为每个实体快照生成贴片与拾取框，必须在图集打包（packAtlas）之前调用。
     * 实例优先按快照 NBT 复原；NBT 复原失败、渲染失败或贴片全透明时，退回现场匹配的实体重试。
     * 现场实体只在真正用于出图（或重试）时认领，避免一个快照占用其他快照可用的实例。
     */
    static Capture capture(StructureData data, int originX, int originY, int originZ,
                           boolean hasWorldOrigin, StructureModelBuilder.Atlas atlas) {
        Capture capture = new Capture();
        if (data.entities.isEmpty()) {
            return capture;
        }
        Minecraft mc = null;
        World world = null;
        try {
            mc = Minecraft.getMinecraft();
            world = mc == null ? null : mc.theWorld;
        } catch (Throwable ignored) {
            // 取不到客户端世界时按无可用实例处理，不能影响方块模型导出
        }
        int failed = 0;
        int overLimit = 0;
        Set<Entity> claimed = Collections.newSetFromMap(new IdentityHashMap<Entity, Boolean>());
        for (StructureData.EntitySnap snap : data.entities) {
            try {
                Entity live = null;
                if (hasWorldOrigin && world != null && snap.type != null) {
                    live = nearestLive(world, snap, originX, originY, originZ, claimed);
                }
                Entity restored = restoreFromNbt(world, snap);
                Entity renderedEntity = restored != null ? restored : live;
                if (renderedEntity == null) {
                    failed++;
                    continue;
                }
                if (reachedLimit(capture.sprites.size())) {
                    overLimit++;
                    failed++;
                    continue;
                }
                if (renderedEntity == live) {
                    claimed.add(live);
                }
                BufferedImage cropped = cropAlpha(render(renderedEntity));
                if (cropped == null && live != null && live != renderedEntity) {
                    // NBT 复原实例可能缺贴图或渲染为空白，退回现场实体再试一次
                    claimed.add(live);
                    renderedEntity = live;
                    cropped = cropAlpha(render(renderedEntity));
                }
                if (cropped == null) {
                    failed++;
                    continue;
                }
                float[] size = displaySize(cropped.getWidth(), cropped.getHeight(),
                        renderedEntity.width, renderedEntity.height);
                int tile = atlas.add(cropped);
                if (tile < 0) {
                    failed++;
                    continue;
                }
                float x = (float) snap.x;
                float y = (float) snap.y;
                float z = (float) snap.z;
                capture.sprites.add(new Sprite(snap, tile, x, y, z, size[0], size[1],
                        isDecorationType(snap.type)));
                capture.boxes.put(snap, boxJson(x, y, z, size[0], size[1]));
            } catch (Throwable t) {
                failed++;
                ExporterLog.LOG.debug("结构实体预览失败 {}: {}", snap.type, t.toString());
            }
        }
        ExporterLog.LOG.info("结构实体预览：贴片 {}，失败 {}（旧版仅贴片路径，无三维主模型）",
                capture.sprites.size(), failed);
        if (overLimit > 0) {
            ExporterLog.LOG.info("结构实体预览：贴片达到上限 {} 张，其余 {} 个实体未生成贴片",
                    MAX_SPRITES, overLimit);
        }
        return capture;
    }

    /** 有世界原点时找同类型、最近、未认领的非玩家现场实体；是否认领由调用方在真正使用时决定。 */
    private static Entity nearestLive(World world, StructureData.EntitySnap snap,
                                      int originX, int originY, int originZ, Set<Entity> claimed) {
        double tx = originX + snap.x;
        double ty = originY + snap.y;
        double tz = originZ + snap.z;
        Entity best = null;
        double bestDist = LIVE_RADIUS_SQ;
        for (Entity entity : loadedEntities(world)) {
            if (entity == null || entity.isDead || entity instanceof EntityPlayer || claimed.contains(entity)) {
                continue;
            }
            try {
                ResourceLocation type = entityType(entity);
                if (type == null || !type.equals(snap.type)) {
                    continue;
                }
            } catch (Throwable t) {
                continue;
            }
            double dx = entity.posX - tx;
            double dy = entity.posY - ty;
            double dz = entity.posZ - tz;
            double dist = dx * dx + dy * dy + dz * dz;
            if (dist <= bestDist) {
                bestDist = dist;
                best = entity;
            }
        }
        return best;
    }

    @SuppressWarnings("unchecked")
    private static List<Entity> loadedEntities(World world) {
        try {
            Object list = world.loadedEntityList;
            if (list instanceof List) {
                return (List<Entity>) list;
            }
        } catch (Throwable ignored) {
            // 取不到实体列表时按无现场实体处理
        }
        return Collections.emptyList();
    }

    /** 与 StructureCapture 的实体类型归一规则保持一致（无命名空间按 minecraft，路径小写）。 */
    private static ResourceLocation entityType(Entity entity) {
        String name = EntityList.getEntityString(entity);
        if (name == null || name.isEmpty()) {
            return null;
        }
        int colon = name.indexOf(':');
        if (colon > 0) {
            return new ResourceLocation(name.substring(0, colon),
                    name.substring(colon + 1).toLowerCase(Locale.ROOT));
        }
        return new ResourceLocation("minecraft", name.toLowerCase(Locale.ROOT));
    }

    /** 按快照 NBT 复原实体；1.7.10 的 NBT 文本由 JsonToNBT 解析后交给 EntityList。 */
    private static Entity restoreFromNbt(World world, StructureData.EntitySnap snap) {
        if (world == null || snap.nbt == null || snap.nbt.isEmpty()) {
            return null;
        }
        try {
            NBTTagCompound tag = (NBTTagCompound) JsonToNBT.func_150315_a(snap.nbt);
            if (tag == null) {
                return null;
            }
            return EntityList.createEntityFromNBT(tag, world);
        } catch (Throwable t) {
            ExporterLog.LOG.debug("结构实体 NBT 复原失败 {}: {}", snap.type, t.toString());
            return null;
        }
    }

    /** 离屏渲染 64 像素透明图；沿用批量实体图标的默认参数，不改亮度。 */
    private static BufferedImage render(Entity entity) {
        try {
            EntityIconRenderer.clearLastError();
            return EntityIconRenderer.render(entity, ICON_SIZE, new EntityRenderOptions());
        } catch (Throwable t) {
            ExporterLog.LOG.debug("结构实体贴片渲染异常 {}: {}", entity.getClass().getName(), t.toString());
            return null;
        }
    }

    private static float round(float v) {
        return Math.round(v * 1000.0F) / 1000.0F;
    }
}
