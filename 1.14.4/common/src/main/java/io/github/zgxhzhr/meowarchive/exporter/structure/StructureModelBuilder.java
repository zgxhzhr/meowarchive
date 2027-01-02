package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.platform.Services;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockEntityModelCapture;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityIconRenderer;
import io.github.zgxhzhr.meowarchive.exporter.render.ModelContextQuads;
import io.github.zgxhzhr.meowarchive.exporter.structure.StructureAtlas.Sprite;
import io.github.zgxhzhr.meowarchive.exporter.structure.StructureMesh.Quad;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import java.util.Random;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.Painting;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.AABB;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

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
    private static final String PAINTING_TYPE = "minecraft:painting";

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

    public static Result build(StructureData data) {
        return build(data, null);
    }

    /**
     * @param worldOrigin 选区在真实世界里的原点；非 null 时逐个读取客户端世界里真实的
     *                    方块实体来录制几何（多方块机器整机渲染只有真实例画得出来），
     *                    并把这些四边形作为「结构绝对坐标」写进 {@code extra}。
     *                    结构导出（虚空放置）传 null，保持按状态共享几何。
     */
    public static Result build(StructureData data, BlockPos worldOrigin) {
        Minecraft mc = Minecraft.getInstance();
        return build(data, worldOrigin, mc.getResourceManager(), false);
    }

    /** 不访问客户端模型、世界或离屏渲染器。无法还原的状态保留坐标和 NBT，并列入缺失清单。 */
    public static Result fromResources(StructureData data,
                                       net.minecraft.server.packs.resources.ResourceManager resources) {
        return build(data, null, resources, true);
    }

    private static Result build(StructureData data, BlockPos worldOrigin,
                                net.minecraft.server.packs.resources.ResourceManager resources,
                                boolean resourcesOnly) {
        Minecraft mc = resourcesOnly ? null : Minecraft.getInstance();
        BlockRenderDispatcher dispatcher = mc == null ? null : mc.getBlockRenderer();
        BlockColors blockColors = mc == null ? null : mc.getBlockColors();
        BlockPos tintPos = worldOrigin;
        if (tintPos == null) {
            tintPos = mc == null || mc.player == null ? BlockPos.ZERO : new BlockPos(mc.player.position());
        }
        StructureAtlas atlas = new StructureAtlas();
        JsonArray missingModels = new JsonArray();
        int[] resourceModels = {0};
        // 每种状态挑一份方块实体 NBT 当代表：模型几何按状态共享，做不到逐块贴不同内容
        Map<Integer, CompoundTag> stateTags = new HashMap<>();
        for (Map.Entry<Integer, CompoundTag> entry : data.blockEntities.entrySet()) {
            int cell = entry.getKey();
            if (cell >= 0 && cell < data.cellCount()) {
                stateTags.putIfAbsent(data.cell(cell), entry.getValue());
            }
        }

        List<List<Quad>> stateQuads = new ArrayList<>();
        // 与 stateQuads / statesJson 逐项对齐的状态表：contextualModels 追加几何变体时同步扩容，
        // 不能直接用 data.states.get(i)，否则变体索引会越过原始状态表。
        List<BlockState> palette = new ArrayList<>(data.states);
        // 真实方块实体录到的几何：坐标已经是结构绝对坐标，不能再按状态实例化
        List<Quad> extraQuads = new ArrayList<>();
        List<Quad> entityQuads = new ArrayList<>();
        java.util.Set<Integer> hiddenCells = new java.util.HashSet<>();
        FluidState[] fluids = new FluidState[data.states.size()];
        if (!resourcesOnly) {
            new StructureHeads(atlas).capture(data, extraQuads, hiddenCells);
            if (worldOrigin != null) {
                captureLiveBlockEntities(data, worldOrigin, atlas, extraQuads, hiddenCells);
            }
        }
        java.util.Map<StructureData.EntitySnap, JsonArray> entityBounds = new java.util.IdentityHashMap<>();
        List<EntitySprite> entitySprites = new ArrayList<>();
        if (!resourcesOnly) {
            appendLiveEntityModels(data, worldOrigin, atlas, extraQuads, entityQuads, entityBounds, entitySprites);
        }
        JsonArray statesJson = new JsonArray();
        for (int si = 0; si < data.states.size(); si++) {
            BlockState state = data.states.get(si);
            List<Quad> quads = new ArrayList<>();
            FluidState fluid = state.getFluidState();
            if (!fluid.isEmpty()) {
                fluids[si] = fluid;
            }
            // 气泡柱也由流体渲染器负责。给空模型补粒子贴图会把灰色水立方体叠到水面上。
            boolean fluidOnly = StructureFluids.fluidOnly(state);
            if (resourcesOnly) {
                if (!appendResourceCube(quads, state, atlas, resources, resourceModels)) missingModels.add(si);
            } else {
                BakedModel model = null;
                boolean skipRest = false;
                // 烘焙模型本身一个面片都没有（且不是缺失模型）：游戏用空模型表达「这格不画方块」，
                // 例如隐形光源、结构空位这类只有粒子贴图的方块。
                boolean blankModel = false;
                try {
                    model = fluidOnly ? null : dispatcher.getBlockModel(state);
                    boolean missing = model == mc.getModelManager().getMissingModel();
                    if (model != null && missing
                            && appendResourceCube(quads, state, atlas, resources, resourceModels)) {
                        skipRest = true;
                    }
                    if (!skipRest && model != null) {
                        Random random = new Random(42L);
                        List<BakedQuad> all = new ArrayList<>();
                        addAll(all, model.getQuads(state, null, random));
                        for (Direction direction : Direction.values()) {
                            addAll(all, model.getQuads(state, direction, random));
                        }
                        blankModel = !missing && all.isEmpty();
                        for (BakedQuad quad : all) {
                            appendQuad(quads, quad, state, blockColors, mc, tintPos, atlas);
                        }
                        // 方块实体渲染器画出来的几何（箱子、头颅、旗帜、告示牌、附魔台的书等）：
                        // 方块模型里没有这些面片，靠现场录制补进来；录制不到时下面再兜底
                        if (!StructureSpawners.handles(state)) {
                            // 明确没有实体的占位格仍保留自己的普通烘焙面片，只禁止补投影/粒子。
                            skipRest = !appendBlockEntityGeometry(quads, state, stateTags.get(si), atlas);
                        }
                    }
                } catch (Throwable t) {
                    ExporterLog.LOG.warn("结构方块模型烘焙失败 {}: {}", state, t.toString());
                    if (!appendResourceCube(quads, state, atlas, resources, resourceModels) && quads.isEmpty()) {
                        missingModels.add(si);
                    }
                    skipRest = true;
                }
                if (!skipRest) {
                    // 选区的真实方块实体会单独录制，避免重复生成外壳。
                    boolean live = worldOrigin != null && stateTags.containsKey(si);
                    if (quads.isEmpty() && !live) {
                        if (!appendResourceCube(quads, state, atlas, resources, resourceModels)) {
                            if (model == null) {
                                missingModels.add(si);
                            } else {
                                // blankModel：烘焙模型本身为空（隐形光源、结构空位等），
                                // 即使挂了渲染器也只做投影录制，不再用粒子贴图补整块外壳。
                                StructureFallbackMesh.append(quads, state, stateTags.get(si),
                                        model.getParticleIcon(), atlas, blankModel);
                            }
                        }
                    }
                }
            }
            stateQuads.add(quads);
            JsonObject stateJson = new JsonObject();
            stateJson.addProperty("id", state.toString());
            StructureNames.apply(stateJson, state);
            // 纯水面保存在 extraAlpha。状态仍需标明可穿过，避免自由视角撞上空气墙。
            boolean translucent = fluidOnly && fluid.getType().isSame(Fluids.WATER);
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

        // 先初始化形状表，再让 contextualModels 新增的变体按序 alias
        if (!resourcesOnly) {
            StructureFluidMesh.append(data, atlas, fluids, extraQuads);
        }
        // 连接纹理/覆盖率这类外观取决于邻居，按状态共享的几何画不出来，逐格补录
        Map<Integer, Integer> contextual = java.util.Collections.<Integer, Integer>emptyMap();
        if (worldOrigin != null) {
            captureWorldModels(data, worldOrigin, atlas, blockColors, stateQuads, extraQuads, hiddenCells);
        } else if (!resourcesOnly) {
            // 结构导出没有实时世界：用快照视图按邻居烘焙，再按几何去重成调色板变体
            contextual = contextualModels(mc, dispatcher, blockColors, data, atlas, stateQuads, statesJson, palette, hiddenCells);
        }

        Map<StructureSpawners.Key, StructureSpawners.Group> spawners = resourcesOnly
                ? java.util.Collections.<StructureSpawners.Key, StructureSpawners.Group>emptyMap()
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
                data.states.size(), atlas.sprites.size(), atlasImage.getWidth(), atlasImage.getHeight(),
                atlas.failed > 0 ? "，读取失败 " + atlas.failed + " 张" : "");
        // 图集排好之后才知道每张 sprite 的格子位置，这时再把 UV 换算成图集坐标
        StructureTints[] tints = new StructureTints[stateQuads.size()];
        final BlockColors tintColors = blockColors;
        net.minecraft.world.level.BlockAndBiomeGetter tintView = mc == null || tintColors == null ? null
                : data.tintBiomes == null ? mc.level : new StructureTintView(data);
        // 方块注册了 BlockColor 但模型没有 tintIndex 时（自定义加载器、资源兜底立方体），
        // 仍要按真实坐标染色，否则灰度纹理会原样输出成灰块。
        boolean[] stateTinted = new boolean[palette.size()];
        if (tintView != null && tintColors != null) {
            BlockPos tintProbe = data.tintOrigin;
            for (int i = 0; i < stateTinted.length && i < palette.size(); i++) {
                try {
                    stateTinted[i] = tintColors.getColor(palette.get(i), tintView, tintProbe, 0) != -1;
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
                if (tintSlot < 0 && tintView != null && tintColors != null && i < palette.size() && stateTinted[i]) {
                    tintSlot = 0;
                }
                if (tintSlot >= 0 && tintView != null) {
                    if (tints[i] == null) {
                        tints[i] = new StructureTints(palette.get(i), i, statesJson,
                                new StructureTints.Sampler() {
                                    @Override
                                    public int getColor(BlockState state,
                                                        net.minecraft.world.level.BlockAndBiomeGetter view,
                                                        BlockPos pos, int tintIndex) {
                                        return tintColors.getColor(state, view, pos, tintIndex);
                                    }
                                });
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
            if (alphaJson.size() > 0) {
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
        final BlockPos tintOrigin = worldOrigin != null ? worldOrigin : data.tintOrigin;
        final net.minecraft.world.level.BlockAndBiomeGetter finalTintView = tintView;
        BlockPos.MutableBlockPos sample = new BlockPos.MutableBlockPos();
        FluidView snapshotView = new FluidView(data);
        boolean[] sampledProperties = new boolean[statesJson.size()];
        JsonArray blocksJson = new JsonArray();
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
                        int probe = state < data.states.size() ? state : data.cell(cell);
                        addStateProperties(statesJson.get(state).getAsJsonObject(), data.states.get(probe),
                                snapshotView, new BlockPos(x, y, z));
                    }
                    JsonArray block = new JsonArray();
                    block.add(x);
                    block.add(y);
                    block.add(z);
                    if (tints[state] != null) {
                        sample.set(tintOrigin.getX() + x, tintOrigin.getY() + y, tintOrigin.getZ() + z);
                        state = tints[state].at(finalTintView, sample);
                    }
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
        if (resourcesOnly) root.addProperty("resourcesOnly", true);
        if (missingModels.size() > 0) root.add("missingModels", missingModels);
        if (resourceModels[0] > 0) root.addProperty("resourceModels", resourceModels[0]);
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
        root.add("blocks", blocksJson);
        if (extraJson.size() != 0 || extraAlphaJson.size() != 0) {
            root.add("extra", extraJson);
            root.add("extraAlpha", extraAlphaJson);
        }
        if (entityJson.size() > 0 || entityAlphaJson.size() > 0) {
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
            JsonArray pos = new JsonArray();
            pos.add(round((float) snap.x));
            pos.add(round((float) snap.y));
            pos.add(round((float) snap.z));
            entity.add("pos", pos);
            // 空数组表示未录到模型，旧版没有 box 字段。
            entity.add("box", entityBounds.getOrDefault(snap, new JsonArray()));
            entity.addProperty("nbt", snap.nbt);
            entities.add(entity);
        }
        root.add("entities", entities);
        if (!entitySprites.isEmpty()) {
            // 1.14.4 没有可替换的顶点缓冲，实体用离屏真实渲染图做正面朝向相机的公告板兜底
            JsonArray spritesJson = new JsonArray();
            for (EntitySprite sprite : entitySprites) {
                Sprite tile = atlas.sprites.get(sprite.tile);
                if (tile == null) continue;
                spritesJson.add(spriteJson(sprite, tile, atlasImage.getWidth(), atlasImage.getHeight()));
            }
            if (spritesJson.size() > 0) root.add("entitySprites", spritesJson);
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
        return new Result(root, atlasImage);
    }

    /**
     * 从结构或选区快照的 NBT 恢复实体。画是常显装饰，其余实体保留生物开关。
     * 调用实体渲染器把模型、姿势、装备层真正画出的四边形录下来，放进结构坐标系。
     */
    static final class EntitySprite {
        final int tile;
        final float x, y, z, width, height;
        /** 画作等常显装饰贴片：关闭生物开关后仍显示并参与拾取。 */
        final boolean decoration;

        EntitySprite(int tile, float x, float y, float z, float width, float height, boolean decoration) {
            this.tile = tile;
            this.x = x;
            this.y = y;
            this.z = z;
            this.width = width;
            this.height = height;
            this.decoration = decoration;
        }
    }

    /** 贴片裁剪结果：透明边裁掉后的图，以及按实体宽高和裁剪图比例算出的显示尺寸。 */
    static final class SpriteCrop {
        final BufferedImage image;
        final float width;
        final float height;

        SpriteCrop(BufferedImage image, float width, float height) {
            this.image = image;
            this.width = width;
            this.height = height;
        }
    }

    /**
     * 裁掉贴片的透明边（alpha < 13 视为透明），再按实体碰撞箱宽高和裁剪图比例定显示尺寸。
     * 全透明图返回 null，调用方不应为它分配图集格子或写入贴片。
     */
    static SpriteCrop cropSprite(BufferedImage image, float entityWidth, float entityHeight) {
        if (image == null) return null;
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
        if (right < left) return null;
        BufferedImage cropped = image.getSubimage(left, top, right - left + 1, bottom - top + 1);
        float scale = Math.max(0.2F, Math.max(entityWidth, entityHeight))
                / Math.max(cropped.getWidth(), cropped.getHeight());
        return new SpriteCrop(cropped, cropped.getWidth() * scale, cropped.getHeight() * scale);
    }

    /** 贴片拾取框：脚底中心定位，宽高取裁剪后的显示尺寸。 */
    static JsonArray spriteBounds(float x, float y, float z, float width, float height) {
        JsonArray limits = new JsonArray();
        limits.add(round(x - width / 2.0F));
        limits.add(round(y));
        limits.add(round(z - width / 2.0F));
        limits.add(round(x + width / 2.0F));
        limits.add(round(y + height));
        limits.add(round(z + width / 2.0F));
        return limits;
    }

    /** 一条 entitySprites 记录；画作等常显装饰追加第 10 项 true，旧 9 项数据保持兼容。 */
    static JsonArray spriteJson(EntitySprite sprite, Sprite tile, int atlasWidth, int atlasHeight) {
        JsonArray item = new JsonArray();
        item.add(round(sprite.x));
        item.add(round(sprite.y));
        item.add(round(sprite.z));
        item.add(round(sprite.width));
        item.add(round(sprite.height));
        // 与 1.21.1 一致，UV 向内收半个像素，避免采样到图集相邻贴图。
        item.add(round((tile.x + 0.5F) / atlasWidth));
        item.add(round((tile.y + 0.5F) / atlasHeight));
        item.add(round((tile.x + tile.w - 0.5F) / atlasWidth));
        item.add(round((tile.y + tile.h - 0.5F) / atlasHeight));
        if (sprite.decoration) {
            item.add(true);
        }
        return item;
    }

    /** 画作走常显装饰层：NBT 复原出 Painting 或快照类型本身是画作都算。 */
    static boolean isDecoration(StructureData.EntitySnap snap, Entity entity) {
        return entity instanceof Painting
                || (snap != null && snap.type != null && PAINTING_TYPE.equals(snap.type.toString()));
    }

    /** 贴片入图集并登记拾取框；全透明图不占图集格子、不写 sprite，也不登记拾取框。 */
    static EntitySprite addSprite(StructureAtlas atlas, List<EntitySprite> sprites,
                                  java.util.Map<StructureData.EntitySnap, JsonArray> bounds,
                                  StructureData.EntitySnap snap, BufferedImage icon,
                                  float entityWidth, float entityHeight, Entity entity) {
        SpriteCrop crop = cropSprite(icon, entityWidth, entityHeight);
        if (crop == null) return null;
        int tile = atlas.add(crop.image);
        EntitySprite sprite = new EntitySprite(tile, (float) snap.x, (float) snap.y, (float) snap.z,
                crop.width, crop.height, isDecoration(snap, entity));
        sprites.add(sprite);
        bounds.put(snap, spriteBounds(sprite.x, sprite.y, sprite.z, sprite.width, sprite.height));
        return sprite;
    }

    /**
     * 一次模型追加的提交与回滚：返回 false 或抛出异常时撤回本次写入的面片，
     * 之前已成功的实体和同一次尝试里的残片都不受影响。
     */
    static boolean appendRollback(List<Quad> out, int before, java.util.function.BooleanSupplier append) {
        try {
            if (append.getAsBoolean()) return true;
        } catch (RuntimeException | LinkageError ex) {
            ExporterLog.LOG.debug("结构实体模型追加异常", ex);
        }
        out.subList(before, out.size()).clear();
        return false;
    }

    static boolean withinRenderRange(float[] xyz, float limit) {
        for (float coordinate : xyz) {
            if (!Float.isFinite(coordinate) || Math.abs(coordinate) > limit) return false;
        }
        return true;
    }

    /** 录制一个候选实体的模型并拼进目标列表；缺图、面数不符或异常都会整次回滚。 */
    private static boolean appendModel(List<Quad> out, Entity entity, StructureAtlas atlas,
                                       StructureData.EntitySnap snap) {
        int before = out.size();
        try {
            List<BlockEntityModelCapture.Quad> quads = BlockEntityModelCapture.captureEntity(entity);
            // 部分模型将隐藏骨骼移到数千格外。避免这些面把定位中心拉出结构。
            float limit = Math.max(64f, Math.max(entity.getBbWidth(), entity.getBbHeight()) * 16f);
            List<BlockEntityModelCapture.Quad> kept = new ArrayList<>();
            for (BlockEntityModelCapture.Quad face : quads) {
                if (withinRenderRange(face.xyz, limit)) kept.add(face);
            }
            if (kept.isEmpty()) return false;
            List<TextureAtlasSprite> preferred = entity instanceof Painting
                    ? StructureSprites.paintingSprites((Painting) entity)
                    : java.util.Collections.emptyList();
            return appendRollback(out, before, () -> {
                StructureMesh.appendCaptured(out, kept, atlas,
                        (float) snap.x, (float) snap.y, (float) snap.z, preferred);
                return out.size() - before == kept.size();
            });
        } catch (RuntimeException | LinkageError ex) {
            out.subList(before, out.size()).clear();
            ExporterLog.LOG.debug("结构实体模型追加异常 {}: {}", snap.type, ex.toString());
            return false;
        }
    }

    private static void appendLiveEntityModels(StructureData data, BlockPos origin, StructureAtlas atlas,
                                               List<Quad> decorations, List<Quad> entities,
                                               java.util.Map<StructureData.EntitySnap, JsonArray> bounds,
                                               List<EntitySprite> sprites) {
        if (data.entities.isEmpty()) {
            return;
        }
        net.minecraft.client.multiplayer.MultiPlayerLevel level = Minecraft.getInstance().level;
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
        int models = 0;
        int billboards = 0;
        int failed = 0;
        for (StructureData.EntitySnap snap : data.entities) {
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
                ResourceLocation type = Registry.ENTITY_TYPE.getKey(candidate.getType());
                if (!snap.type.equals(type)) {
                    continue;
                }
                double dx = candidate.x - wx;
                double dy = candidate.y - wy;
                double dz = candidate.z - wz;
                double dist = dx * dx + dy * dy + dz * dz;
                if (dist < bestDist) {
                    bestDist = dist;
                    best = i;
                }
            }
            if (best >= 0) {
                claimed[best] = true;
            }
            Entity actual = best < 0 ? null : live.get(best);
            Entity entity = null;
            try {
                CompoundTag tag = net.minecraft.nbt.TagParser.parseTag(snap.nbt);
                entity = net.minecraft.world.entity.EntityType.create(tag, level).orElse(null);
                // 模板 NBT 里的 Pos 是放置前坐标，不是预览位置。渲染在局部原点进行；
                // 若保留旧坐标，用 query.position() 驱动的动画（如女仆模型的跟随光环）
                // 会按该坐标偏移，光环被甩到离本体很高的地方。与实体图标渲染一致，归零。
                if (entity != null) {
                    entity.setPos(0.0, 0.0, 0.0);
                }
                // 动画控制器首次渲染才开始从默认姿势过渡。只推进离线副本的渲染时钟，
                // 不运行实体逻辑，不改现场实体，也不把副本加入世界。
                if (entity instanceof net.minecraft.world.entity.TamableAnimal) {
                    net.minecraft.world.entity.TamableAnimal pet = (net.minecraft.world.entity.TamableAnimal) entity;
                    if (pet.isSitting()) {
                        BlockEntityModelCapture.captureEntity(pet);
                        pet.tickCount += 12;
                    }
                }
            } catch (Throwable ignored) {
                // NBT 复原失败时退回现场的客户端实体
            }
            if (entity == null) {
                entity = actual;
            }
            if (entity == null) {
                failed++;
                continue;
            }
            boolean decoration = isDecoration(snap, entity);
            List<Quad> out = decoration ? decorations : entities;
            int before = out.size();
            // NBT 优先还原快照；录制或拼贴失败后用匹配到的现场实体重试，每次失败都回滚。
            boolean recorded = appendModel(out, entity, atlas, snap);
            if (!recorded && actual != null && actual != entity) {
                entity = actual;
                decoration = isDecoration(snap, entity);
                out = decoration ? decorations : entities;
                before = out.size();
                recorded = appendModel(out, actual, atlas, snap);
            }
            if (recorded) {
                float[] box = {Float.MAX_VALUE, Float.MAX_VALUE, Float.MAX_VALUE,
                        -Float.MAX_VALUE, -Float.MAX_VALUE, -Float.MAX_VALUE};
                for (int q = before; q < out.size(); q++) {
                    Quad added = out.get(q);
                    for (int k = 0; k < 12; k++) {
                        int axis = k % 3;
                        box[axis] = Math.min(box[axis], added.xyz[k]);
                        box[axis + 3] = Math.max(box[axis + 3], added.xyz[k]);
                    }
                }
                JsonArray limits = new JsonArray();
                for (float value : box) limits.add(round(value));
                bounds.put(snap, limits);
                models++;
                continue;
            }
            // 自定义渲染器或运行时贴图无法读取时，保留游戏离屏渲染的结果。
            if (sprites.size() < 96) {
                try {
                    BufferedImage icon = EntityIconRenderer.renderForStructure(entity, 64);
                    if (addSprite(atlas, sprites, bounds, snap, icon,
                            entity.getBbWidth(), entity.getBbHeight(), entity) != null) {
                        billboards++;
                        continue;
                    }
                } catch (RuntimeException | LinkageError ex) {
                    ExporterLog.LOG.debug("结构实体贴片渲染异常 {}: {}", snap.type, ex.toString());
                }
            }
            failed++;
        }
        if (models + billboards + failed > 0) {
            ExporterLog.LOG.info("结构实体预览：三维模型 {}，贴片 {}，失败 {}", models, billboards, failed);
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
            appendQuadJson(target, quad, sprite, atlasImage);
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
        net.minecraft.client.multiplayer.MultiPlayerLevel level = Minecraft.getInstance().level;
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
                net.minecraft.world.level.block.entity.BlockEntity blockEntity = level.getBlockEntity(origin.offset(x, y, z));
                List<BlockEntityModelCapture.Quad> quads = BlockEntityModelCapture.capture(blockEntity);
                if (StructureMesh.appendCaptured(out, quads, atlas, x, y, z, java.util.Collections.emptyList())) {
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
            // 纯流体不交给连接纹理采集，避免选区导出时再次补画。
            cellsByState.add(StructureFluids.fluidOnly(data.states.get(i)) ? null : new ArrayList<>());
        }
        for (int cell = 0; cell < data.cellCount(); cell++) {
            int state = data.cell(cell);
            if (state >= 0 && cellsByState.get(state) != null && !hidden.contains(cell)) {
                cellsByState.get(state).add(cell);
            }
        }
        int expanded = 0;
        for (int si = 0; si < data.states.size(); si++) {
            List<Integer> cells = cellsByState.get(si);
            if (cells == null || cells.isEmpty()) {
                continue;
            }
            BlockState state = data.states.get(si);
            boolean contextual = false;
            for (int i = 0; i < Math.min(3, cells.size()); i++) {
                List<Quad> sample = captureCell(mc, dispatcher, blockColors, data, mc.level, origin, state,
                        cells.get(i), atlas);
                if (sample != null && !sample.isEmpty() && !sameGeometry(stateQuads.get(si), sample)) {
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
                if (quads == null || quads.isEmpty()) {
                    all = false;
                    continue;
                }
                int x = cell % data.sizeX;
                int z = (cell / data.sizeX) % data.sizeZ;
                int y = cell / (data.sizeX * data.sizeZ);
                for (Quad quad : quads) {
                    for (int v = 0; v < 4; v++) {
                        quad.xyz[v * 3] += x;
                        quad.xyz[v * 3 + 1] += y;
                        quad.xyz[v * 3 + 2] += z;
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
                                          net.minecraft.world.level.BlockAndBiomeGetter view, BlockPos origin,
                                          BlockState state, int cell, StructureAtlas atlas) {
        int x = cell % data.sizeX;
        int z = (cell / data.sizeX) % data.sizeZ;
        int y = cell / (data.sizeX * data.sizeZ);
        BlockPos pos = origin.offset(x, y, z);
        List<Quad> quads = new ArrayList<>();
        try {
            BakedModel model = dispatcher.getBlockModel(state);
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
            return java.util.Collections.<Integer, Integer>emptyMap();
        }
        StructureTintView view = new StructureTintView(data);
        net.minecraft.core.BlockPos origin = data.tintOrigin;
        HashMap<Integer, List<Integer>> variants = new HashMap<Integer, List<Integer>>();
        HashMap<Integer, Integer> result = new HashMap<Integer, Integer>();
        int expanded = 0;
        for (int cell : data.nonAirCells()) {
            int base = data.cell(cell);
            if (base < 0 || hidden.contains(cell)) {
                continue;
            }
            BlockState state = data.states.get(base);
            if (StructureFluids.fluidOnly(state) || !state.getFluidState().isEmpty()) {
                continue;
            }
            List<Quad> quads = captureCell(mc, dispatcher, blockColors, data, view, origin, state, cell, atlas);
            if (quads == null || quads.isEmpty() || sameGeometry(stateQuads.get(base), quads)) {
                continue;
            }
            List<Integer> indices = variants.computeIfAbsent(base, k -> new ArrayList<Integer>());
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

    private static void appendQuad(List<Quad> out, BakedQuad quad, BlockState state, BlockColors blockColors,
                                   Minecraft mc, BlockPos tintPos, StructureAtlas atlas) {
        TextureAtlasSprite sprite = quad.getSprite();
        if (sprite == null) {
            return;
        }
        Quad target = new Quad();
        if (!target.readVertices(quad.getVertices())) {
            return;
        }
        int tint = 0xFFFFFF;
        if (quad.getTintIndex() >= 0) {
            try {
                int color = blockColors.getColor(state, mc.level, tintPos, quad.getTintIndex());
                if (color != -1) {
                    tint = color & 0xFFFFFF;
                }
            } catch (Throwable ignored) {
                // 取不到染色就按白色
            }
        }
        // 炼药锅等模型也会直接使用灰度水贴图，资源包可能没有提供 tintIndex。
        target.tintIndex = quad.getTintIndex();
        int whiteFallback = 0xffffff;
        if (StructureFluids.waterTexture(sprite.getName())) {
            whiteFallback = StructureFluids.tint(Fluids.WATER, Services.PLATFORM.fluidTint(Fluids.WATER)) & 0xffffff;
            if (tint == 0xFFFFFF) tint = whiteFallback;
        }
        float shade = shadeOf(quad.getDirection());
        target.shade = shade;
        target.whiteFallback = whiteFallback;
        target.r = ((tint >> 16) & 0xFF) / 255.0F * shade;
        target.g = ((tint >> 8) & 0xFF) / 255.0F * shade;
        target.b = (tint & 0xFF) / 255.0F * shade;
        target.sprite = atlas.indexOf(sprite);
        normalizeUv(sprite, target.uv);
        if (!UV_LOGGED) {
            UV_LOGGED = true;
            ExporterLog.LOG.info("结构 UV 采样：state={} 原始uv=[{},{},{},{}] sprite=({}..{}, {}..{})",
                    state, target.uv[0], target.uv[2], target.uv[4], target.uv[6],
                    sprite.getU0(), sprite.getU1(), sprite.getV0(), sprite.getV1());
        }
        out.add(target);
    }

    private static boolean UV_LOGGED;

    /**
     * 不同版本 / 不同模组的 BakedQuad 有两种 UV：sprite 局部 0~1，或者直接是原版图集 UV。
     * 判断依据是四个顶点是否都落在该 sprite 在图集里的范围内；是的话先归一化回 0~1，
     * 否则按局部 UV 直接用。不做这一步，图集 UV 会被当成 0~1 再压一遍，整张贴图缩成一个像素。
     */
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

    /**
     * 录制方块实体渲染器实际画出的几何：位置已经在方块局部 0~1 空间，UV 是各自贴图的 0~1。
     * 贴图读不到的面片直接丢弃（例如容器里物品用的动态方块图集），不影响其余部分。
     *
     * @return 仅当方块明确不为该状态创建方块实体时返回 false，禁止后续补投影或粒子
     */
    private static boolean appendBlockEntityGeometry(List<Quad> out, BlockState state, CompoundTag tag,
                                                     StructureAtlas atlas) {
        List<BlockEntityModelCapture.Quad> captured;
        try {
            java.util.Optional<List<BlockEntityModelCapture.Quad>> part =
                    BlockEntityModelCapture.capturePart(state, tag);
            if (part != null && !part.isPresent()) {
                return false;
            }
            captured = part == null ? java.util.Collections.<BlockEntityModelCapture.Quad>emptyList()
                    : part.get();
        } catch (Throwable t) {
            ExporterLog.LOG.debug("结构方块实体录制失败 {}: {}", state, t.toString());
            return true;
        }
        StructureMesh.appendCaptured(out, captured, atlas, 0, 0, 0, java.util.Collections.emptyList());
        return true;
    }

    /** 所有面都读到后才替换残缺模型。一次构建内按资源路径共享贴图。 */
    private static boolean appendResourceCube(List<Quad> out, BlockState state, StructureAtlas atlas,
                                              net.minecraft.server.packs.resources.ResourceManager resources,
                                              int[] resourceModels) {
        if (state.getBlock().isEntityBlock() || !state.getFluidState().isEmpty()) {
            return false;
        }
        try {
            ResourceLocation[] files = StructureCubeResources.faces(resources, state, StructureMesh.CUBE_DIRECTIONS);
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
                appendCubeFace(out, i, indices[i], StructureMesh.CUBE_SHADES[i]);
            }
            resourceModels[0]++;
            return true;
        } catch (java.io.IOException | RuntimeException e) {
            ExporterLog.LOG.debug("标准方块资源不可用 {}", state, e);
            return false;
        }
    }

    private static void appendCubeFace(List<Quad> out, int faceIndex, int spriteIndex, float shade) {
        Quad quad = new Quad();
        float[][] face = StructureMesh.CUBE_FACES[faceIndex];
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
        switch (direction) {
            case UP:
                return 1.0F;
            case DOWN:
                return 0.5F;
            case NORTH:
            case SOUTH:
                return 0.8F;
            default:
                return 0.6F;
        }
    }

    private static float round(float value) {
        return Math.round(value * 10000.0F) / 10000.0F;
    }

    // 每种状态在结构快照中的首个实际位置采样一次，染色副本沿用该形状。
    private static void addStateProperties(JsonObject json, BlockState state, FluidView view, BlockPos pos) {
        addCameraShape(json, state, view, pos);
        try {
            json.addProperty("emission", state.getLightEmission());
            int opacity = state.getLightBlock(view, pos);
            json.addProperty("lightBlock", opacity);
            if (opacity < 15 && state.canOcclude() && state.useShapeForLightOcclusion()) {
                net.minecraft.world.phys.shapes.VoxelShape shape = state.getOcclusionShape(view, pos);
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
    private static void addSkyTexture(JsonObject sky, net.minecraft.server.packs.resources.ResourceManager resources,
                                      String key, String name) {
        ResourceLocation file = new ResourceLocation("minecraft", "textures/environment/" + name);
        try (net.minecraft.server.packs.resources.Resource resource = resources.getResource(file);
             java.io.InputStream in = resource.getInputStream()) {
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
