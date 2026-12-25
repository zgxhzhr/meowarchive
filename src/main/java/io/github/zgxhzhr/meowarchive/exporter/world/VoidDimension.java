package io.github.zgxhzhr.meowarchive.exporter.world;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.DimensionManager;

/**
 * 老版本 Forge 没有数据包维度，只能用 DimensionManager 注册一个整型 id 的虚空维度。
 * 维度在各端 preInit 注册；实际 WorldServer 由 worldServerForDimension 按需创建。
 */
public final class VoidDimension {
    public static final int UNREGISTERED = -1;

    private static int dimensionId = UNREGISTERED;

    private VoidDimension() {
    }

    public static int id() {
        return dimensionId;
    }

    public static synchronized void register() {
        if (dimensionId != UNREGISTERED) {
            return;
        }
        try {
            int id = DimensionManager.getNextFreeDimId();
            if (!DimensionManager.registerProviderType(id, VoidWorldProvider.class, false)) {
                ExporterLog.LOG.warn("[VoidDim] provider type {} already registered", id);
                return;
            }
            DimensionManager.registerDimension(id, id);
            dimensionId = id;
            ExporterLog.LOG.info("[VoidDim] registered void dimension {}", id);
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidDim] registration failed: {}", t.toString());
        }
    }

    public static WorldServer world(MinecraftServer server) {
        if (server == null || dimensionId < 0) {
            return null;
        }
        try {
            return server.worldServerForDimension(dimensionId);
        } catch (Throwable t) {
            ExporterLog.LOG.warn("[VoidDim] world unavailable: {}", t.toString());
            return null;
        }
    }
}
