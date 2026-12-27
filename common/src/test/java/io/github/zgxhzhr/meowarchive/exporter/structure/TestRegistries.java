package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.RegistryLayer;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import net.minecraft.resources.RegistryDataLoader;

import java.net.URI;
import java.net.URL;
import java.nio.file.FileSystems;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 测试用：从运行类路径里的原版数据 jar 加载原版世界生成与维度注册表。 */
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
            var info = new PackLocationInfo("vanilla", net.minecraft.network.chat.Component.literal("vanilla"),
                    PackSource.BUILT_IN, Optional.empty());
            var pack = new PathPackResources(info, root);
            try (var manager = new MultiPackResourceManager(PackType.SERVER_DATA, List.of(pack))) {
                var layers = RegistryLayer.createRegistryAccess();
                List<net.minecraft.core.Registry.PendingTags<?>> staticTags = net.minecraft.tags.TagLoader
                        .loadTagsForExistingRegistries(manager, layers.getLayer(RegistryLayer.STATIC));
                var context = net.minecraft.tags.TagLoader.buildUpdatedLookups(
                        layers.getAccessForLoading(RegistryLayer.WORLDGEN), staticTags);
                var worldgen = RegistryDataLoader.load(manager, context,
                        RegistryDataLoader.WORLDGEN_REGISTRIES, Runnable::run).join();
                layers = layers.replaceFrom(RegistryLayer.WORLDGEN, worldgen);
                var dimContext = java.util.stream.Stream.concat(context.stream(),
                        worldgen.listRegistries()).toList();
                var dimensions = RegistryDataLoader.load(manager, dimContext,
                        RegistryDataLoader.DIMENSION_REGISTRIES, Runnable::run).join();
                layers = layers.replaceFrom(RegistryLayer.DIMENSIONS, dimensions);
                access = layers.compositeAccess();
            }
        } catch (Exception e) {
            throw new IllegalStateException("加载原版数据注册表失败", e);
        }
        return access;
    }
}
