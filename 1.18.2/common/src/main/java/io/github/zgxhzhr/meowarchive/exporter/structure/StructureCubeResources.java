package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.ResourceProvider;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Property;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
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

    private StructureCubeResources() {}

    static ResourceLocation[] faces(ResourceProvider resources, BlockState state, Direction[] directions) throws IOException {
        ResourceLocation id = Registry.BLOCK.getKey(state.getBlock());
        var variants = json(resources, withPath(id, "blockstates/" + id.getPath() + ".json")).getAsJsonObject("variants");
        if (variants == null) return null;
        for (var entry : variants.entrySet()) {
            if (!matches(state, entry.getKey())) continue;
            JsonElement variant = entry.getValue();
            if (!variant.isJsonArray()) return resolve(resources, variant.getAsJsonObject(), directions);
            for (var candidate : variant.getAsJsonArray()) {
                var textures = resolve(resources, candidate.getAsJsonObject(), directions);
                if (textures != null && textures.length > 0) return textures;
            }
        }
        return null;
    }

    private static boolean matches(BlockState state, String condition) {
        if (condition.isEmpty()) return true;
        for (String pair : condition.split(",")) {
            int equals = pair.indexOf('=');
            if (equals <= 0) return false;
            var property = state.getBlock().getStateDefinition().getProperty(pair.substring(0, equals));
            if (property == null || !matches(state, property, pair.substring(equals + 1))) return false;
        }
        return true;
    }

    private static <T extends Comparable<T>> boolean matches(BlockState state, Property<T> property, String value) {
        return property.getName(state.getValue(property)).equals(value);
    }

    // null 表示无法还原，零面表示资源明确指定了空模型，不能再补粒子方块。
    static ResourceLocation[] resolve(ResourceProvider resources, JsonObject variant, Direction[] directions) throws IOException {
        if (!variant.has("model") || variant.has("x") && variant.get("x").getAsInt() != 0
                || variant.has("y") && variant.get("y").getAsInt() != 0) return null;
        ResourceLocation model = new ResourceLocation(variant.get("model").getAsString());
        Set<ResourceLocation> visited = new HashSet<>();
        Map<String, String> slots = new HashMap<>();
        while (!model.equals(CUBE)) {
            if (!visited.add(model)) return null;
            JsonObject obj = json(resources, withPath(model, "models/" + model.getPath() + ".json"));
            if (obj.size() == 0 && visited.size() == 1) return new ResourceLocation[0];
            if (obj.has("elements") || !obj.has("parent") || obj.has("loader")) return null;
            if (obj.has("textures")) {
                for (var e : obj.getAsJsonObject("textures").entrySet()) {
                    slots.putIfAbsent(e.getKey(), e.getValue().getAsString());
                }
            }
            model = new ResourceLocation(obj.get("parent").getAsString());
        }
        ResourceLocation[] result = new ResourceLocation[directions.length];
        for (int i = 0; i < directions.length; i++) {
            String name = "#" + directions[i].getSerializedName();
            for (int remaining = slots.size(); name.startsWith("#"); remaining--) {
                if (remaining == 0) return null;
                name = slots.get(name.substring(1));
                if (name == null) return null;
            }
            ResourceLocation texture = new ResourceLocation(name);
            result[i] = withPath(texture, "textures/" + texture.getPath() + ".png");
        }
        return result;
    }

    private static ResourceLocation withPath(ResourceLocation id, String path) {
        return new ResourceLocation(id.getNamespace(), path);
    }

    private static JsonObject json(ResourceProvider resources, ResourceLocation location) throws IOException {
        try (var resource = resources.getResource(location);
             var reader = new BufferedReader(new InputStreamReader(resource.getInputStream(), StandardCharsets.UTF_8))) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        }
    }
}
