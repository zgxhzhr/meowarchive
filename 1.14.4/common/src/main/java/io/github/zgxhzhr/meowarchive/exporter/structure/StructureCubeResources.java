package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/** 游戏模型不可用时，沿资源包的方块状态、模型父链和纹理引用找回标准立方体。
 * 不推测文件名，也不把楼梯、植物和自定义几何替换成实心方块。
 */
final class StructureCubeResources {
    private static final ResourceLocation CUBE = new ResourceLocation("minecraft", "block/cube");

    private StructureCubeResources() {
    }

    static ResourceLocation[] faces(ResourceManager resources, BlockState state, Direction[] directions) throws IOException {
        ResourceLocation id = Registry.BLOCK.getKey(state.getBlock());
        if (id == null) {
            return null;
        }
        JsonObject root = json(resources, file(id, "blockstates/" + id.getPath() + ".json"));
        JsonElement variants = root.get("variants");
        if (variants == null || !variants.isJsonObject()) {
            return null;
        }
        for (Map.Entry<String, JsonElement> entry : variants.getAsJsonObject().entrySet()) {
            if (!matches(state, entry.getKey())) {
                continue;
            }
            JsonElement variant = entry.getValue();
            if (!variant.isJsonArray()) {
                return resolve(resources, variant.getAsJsonObject(), directions);
            }
            for (JsonElement candidate : variant.getAsJsonArray()) {
                ResourceLocation[] textures = resolve(resources, candidate.getAsJsonObject(), directions);
                if (textures != null && textures.length > 0) {
                    return textures;
                }
            }
        }
        return null;
    }

    private static boolean matches(BlockState state, String condition) {
        if (condition.isEmpty()) {
            return true;
        }
        for (String pair : condition.split(",")) {
            int equals = pair.indexOf('=');
            if (equals <= 0) {
                return false;
            }
            Property<?> property = state.getBlock().getStateDefinition().getProperty(pair.substring(0, equals));
            if (property == null || !matches(state, property, pair.substring(equals + 1))) {
                return false;
            }
        }
        return true;
    }

    private static <T extends Comparable<T>> boolean matches(BlockState state, Property<T> property, String value) {
        return property.getName(state.getValue(property)).equals(value);
    }

    // null 表示无法还原，零面表示资源明确指定了空模型，不能再补粒子方块。
    static ResourceLocation[] resolve(ResourceManager resources, JsonObject variant,
                                              Direction[] directions) throws IOException {
        if (!variant.has("model") || variant.has("x") && variant.get("x").getAsInt() != 0
                || variant.has("y") && variant.get("y").getAsInt() != 0) {
            return null;
        }
        ResourceLocation model = ResourceLocation.tryParse(variant.get("model").getAsString());
        if (model == null) {
            return null;
        }
        Set<ResourceLocation> visited = new HashSet<>();
        Map<String, String> slots = new HashMap<>();
        while (!model.equals(CUBE)) {
            if (!visited.add(model)) {
                return null;
            }
            JsonObject obj = json(resources, file(model, "models/" + model.getPath() + ".json"));
            if (obj.size() == 0 && visited.size() == 1) return new ResourceLocation[0];
            if (obj.has("elements") || !obj.has("parent") || obj.has("loader")) {
                return null;
            }
            if (obj.has("textures")) {
                for (Map.Entry<String, JsonElement> e : obj.getAsJsonObject("textures").entrySet()) {
                    if (!slots.containsKey(e.getKey())) {
                        slots.put(e.getKey(), e.getValue().getAsString());
                    }
                }
            }
            ResourceLocation parent = ResourceLocation.tryParse(obj.get("parent").getAsString());
            if (parent == null) {
                return null;
            }
            model = parent;
        }
        ResourceLocation[] result = new ResourceLocation[directions.length];
        for (int i = 0; i < directions.length; i++) {
            String name = "#" + directions[i].getSerializedName();
            for (int remaining = slots.size(); name.startsWith("#"); remaining--) {
                if (remaining == 0) {
                    return null;
                }
                name = slots.get(name.substring(1));
                if (name == null) {
                    return null;
                }
            }
            ResourceLocation texture = ResourceLocation.tryParse(name);
            if (texture == null) {
                return null;
            }
            result[i] = file(texture, "textures/" + texture.getPath() + ".png");
        }
        return result;
    }

    private static ResourceLocation file(ResourceLocation base, String path) {
        return new ResourceLocation(base.getNamespace(), path);
    }

    private static JsonObject json(ResourceManager resources, ResourceLocation location) throws IOException {
        try (Reader reader = new InputStreamReader(resources.getResource(location).getInputStream(),
                StandardCharsets.UTF_8)) {
            return new JsonParser().parse(reader).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IOException("无法解析资源 " + location, e);
        }
    }
}
