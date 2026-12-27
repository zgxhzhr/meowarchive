package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.RegistryDataLoader;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;

import java.net.URI;
import java.net.URL;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 1.21.1 的世界生成注册表来自原版数据包，测试从运行类路径里的原版数据 jar 加载。 */
final class TestRegistries {
    private static RegistryAccess access;

    private TestRegistries() {}

    static synchronized RegistryAccess vanilla() {
        if (access != null) return access;
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        try {
            URL url = TestRegistries.class.getResource("/data/minecraft/worldgen/biome/plains.json");
            if (url == null) throw new IllegalStateException("找不到原版数据包资源");
            String text = url.toString();
            if (!text.startsWith("jar:")) throw new IllegalStateException("原版数据不在 jar 中：" + text);
            Path jar = Path.of(URI.create(text.substring(4, text.indexOf("!/"))));
            Path root = FileSystems.newFileSystem(jar, Map.of()).getPath("/");
            var info = new PackLocationInfo("vanilla", Component.literal("vanilla"), PackSource.BUILT_IN, Optional.empty());
            var pack = new PathPackResources(info, root);
            try (var manager = new MultiPackResourceManager(PackType.SERVER_DATA, List.of(pack))) {
                access = RegistryDataLoader.load(manager, RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY),
                        RegistryDataLoader.WORLDGEN_REGISTRIES);
            }
        } catch (Exception e) {
            throw new IllegalStateException("加载原版数据注册表失败", e);
        }
        return access;
    }
}
