package io.github.zgxhzhr.meowarchive.exporter.structure;

import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.data.BuiltinRegistries;
import net.minecraft.server.Bootstrap;

/** 1.19.2 的世界生成注册表随 BuiltinRegistries 一起引导，无需读取原版数据包。 */
final class TestRegistries {
    private static RegistryAccess access;

    private TestRegistries() {}

    static synchronized RegistryAccess vanilla() {
        if (access != null) return access;
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        access = BuiltinRegistries.ACCESS;
        return access;
    }
}
