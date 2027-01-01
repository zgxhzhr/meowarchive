package io.github.zgxhzhr.meowarchive.exporter.platform.services;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.Fluid;

import java.nio.file.Path;
import java.util.List;

/**
 * 各加载器的差异点。common 只依赖这个接口，具体实现由各平台模块通过 ServiceLoader 提供。
 */
public interface IPlatformHelper {

    /** 游戏根目录（客户端为 .minecraft 或开发环境的 run 目录）。 */
    Path gameDir();

    /** 配置目录。 */
    Path configDir();

    /** 已加载的模组 id 列表。 */
    /** 可选的客户端极光群系白名单。未声明时不推测。 */
    default boolean auroraEnabled(String namespace, String biome) { return false; }

    List<String> loadedModIds();

    /** 模组显示名；取不到时返回 id。 */
    String modName(String modId);

    /**
     * 已加载模组的源文件（modId → jar 或目录根路径），用于按
     * assets/&lt;ns&gt;、data/&lt;ns&gt; 反查命名空间归属；实现方拿不到时返回空表。
     */
    default java.util.Map<String, java.util.List<Path>> modSourcePaths() {
        return java.util.Collections.emptyMap();
    }

    /** 是否开发环境。 */
    default boolean isDevelopmentEnvironment() {
        return false;
    }

    /** 当前加载器名称：fabric / forge；未知返回 unknown。 */
    default String loaderName() {
        return "unknown";
    }

    /** 流体的本地化键；取不到返回空串。 */
    default String fluidTranslationKey(Fluid fluid) {
        return "";
    }

    /** 流体静止贴图；取不到返回 null。 */
    default ResourceLocation fluidStillTexture(Fluid fluid) {
        return null;
    }

    /** 流体流动贴图（主图标用）；取不到返回 null。 */
    default ResourceLocation fluidFlowingTexture(Fluid fluid) {
        return null;
    }

    /** 流体着色（ARGB）；未知返回 -1。 */
    default int fluidTint(Fluid fluid) {
        return -1;
    }

    /** 虚空拍照维度；平台没有自建维度能力时返回 null（捕获会失败并回退离屏）。 */
    default ServerLevel voidLevel(MinecraftServer server) {
        return null;
    }

    /** 给定世界是否虚空拍照维度。 */
    default boolean isVoidLevel(Level level) {
        return false;
    }

    /** 是否支持导出维度（Fabric 旧版没有可枚举的模组维度注册体系，隐藏维度入口）。 */
    default boolean supportsDimensionExport() {
        return true;
    }

    /** 默认主世界地形采样维度（不受存档超平坦/单一群系影响）；平台不支持时返回 null。 */
    default ServerLevel terrainLevel(MinecraftServer server) {
        return null;
    }
}
