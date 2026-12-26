package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockEntityModelCapture;
import io.github.zgxhzhr.meowarchive.exporter.structure.StructureMesh.Quad;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.block.AbstractSkullBlock;
import net.minecraft.world.level.block.SkullBlock;
import net.minecraft.world.level.block.state.BlockState;

import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import javax.imageio.ImageIO;

import static io.github.zgxhzhr.meowarchive.exporter.structure.StructureMesh.CUBE_FACES;
import static io.github.zgxhzhr.meowarchive.exporter.structure.StructureMesh.CUBE_SHADES;

/** 按各自 NBT 录制头颅，同一次导出中相同的皮肤只请求并入图集一次。 */
final class StructureHeads {
    private final StructureAtlas atlas;
    private final Map<String, Integer> skins = new HashMap<>();

    StructureHeads(StructureAtlas atlas) {
        this.atlas = atlas;
    }

    int skinIndex(String hash, Function<String, BufferedImage> loader) {
        return skins.computeIfAbsent(hash, key -> {
            BufferedImage image = loader.apply(key);
            return image == null ? -1 : atlas.add(image);
        });
    }

    static String skinHashFromValue(String value) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        try {
            String json = new String(Base64.getDecoder().decode(value), java.nio.charset.StandardCharsets.UTF_8);
            JsonObject root = JsonParser.parseReader(new java.io.StringReader(json)).getAsJsonObject();
            JsonObject skin = root.getAsJsonObject("textures");
            if (skin == null || !skin.has("SKIN")) {
                return null;
            }
            String url = skin.getAsJsonObject("SKIN").get("url").getAsString();
            int slash = url.lastIndexOf('/');
            String hash = url.substring(slash + 1);
            // NBT 来自外部结构，只允许纹理标识符参与本地缓存路径拼接。
            return hash.matches("[0-9a-fA-F]{32,64}") ? hash : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 从旧式 SkullOwner/Owner 的 Properties 以及新式 profile.properties 里解出皮肤 hash。 */
    private static String playerSkinHash(CompoundTag tag) {
        try {
            CompoundTag empty = new CompoundTag();
            CompoundTag profile = tag.getCompound("profile").orElse(empty);
            if (profile.isEmpty()) {
                profile = tag.getCompound("Owner").orElse(empty);
            }
            if (profile.isEmpty()) {
                profile = tag.getCompound("SkullOwner").orElse(empty);
            }
            if (profile.isEmpty()) {
                return null;
            }
            var propsOpt = profile.getList("properties");
            if (propsOpt.isPresent()) {
                net.minecraft.nbt.ListTag props = propsOpt.get();
                for (int i = 0; i < props.size(); i++) {
                    CompoundTag prop = props.getCompound(i).orElse(empty);
                    if (!"textures".equals(prop.getString("name").orElse(""))) {
                        continue;
                    }
                    String hash = skinHashFromValue(prop.getString("value").orElse(""));
                    if (hash != null) {
                        return hash;
                    }
                }
            }
            CompoundTag oldProps = profile.getCompound("Properties").orElse(empty);
            if (!oldProps.isEmpty()) {
                var texturesOpt = oldProps.getList("textures");
                if (texturesOpt.isPresent()) {
                    net.minecraft.nbt.ListTag textures = texturesOpt.get();
                    for (int i = 0; i < textures.size(); i++) {
                        String hash = skinHashFromValue(
                                textures.getCompound(i).orElse(empty).getString("Value").orElse(""));
                        if (hash != null) {
                            return hash;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
            // 解析失败就当没有自定义皮肤
        }
        return null;
    }

    /** 下载并缓存 Mojang 皮肤；离线/失败返回 null。 */
    private static BufferedImage loadPlayerSkin(String hash) {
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
                        "https://textures.minecraft.net/texture/" + hash).toURL().openConnection();
                conn.setConnectTimeout(4000);
                conn.setReadTimeout(8000);
                try (java.io.InputStream in = conn.getInputStream()) {
                    image = ImageIO.read(in);
                }
                if (image != null) {
                    ImageIO.write(image, "png", file.toFile());
                }
            }
            return image;
        } catch (Throwable t) {
            ExporterLog.LOG.debug("头颅皮肤下载失败 {}: {}", hash, t.toString());
            return null;
        }
    }

    /** 自定义 player_head 的 8×8×8 头颅立方体（含帽子层）；按方块状态旋转并放到格子坐标。 */
    private boolean appendCustomPlayerHead(BlockState state, CompoundTag tag,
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
        int sprite = skinIndex(hash, StructureHeads::loadPlayerSkin);
        if (sprite < 0) return false;
        BufferedImage skin = atlas.sprites.get(sprite).image;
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

    void capture(StructureData data, List<Quad> out, java.util.Set<Integer> hidden) {
        int captured = 0;
        for (Map.Entry<Integer, CompoundTag> entry : data.blockEntities.entrySet()) {
            int cell = entry.getKey();
            if (cell < 0 || cell >= data.cells.length) {
                continue;
            }
            int stateIndex = data.cells[cell];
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
                if (appendCustomPlayerHead(state, entry.getValue(), out, x, y, z)) {
                    hidden.add(cell);
                    captured++;
                    continue;
                }
                List<BlockEntityModelCapture.Quad> quads = BlockEntityModelCapture.capture(state, entry.getValue());
                if (StructureMesh.appendCaptured(out, quads, atlas, x, y, z, List.of())) {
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
}
