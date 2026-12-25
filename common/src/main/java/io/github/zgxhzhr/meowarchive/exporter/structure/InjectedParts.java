package io.github.zgxhzhr.meowarchive.exporter.structure;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;

import java.util.ArrayList;
import java.util.List;

/**
 * 找出「被追加进现有模板池的部件」。
 *
 * <p>1.15.2 没有模板池注册表，也没有把运行中的池子导回 JSON 的入口，
 * 因此无法比对磁盘与内存中的池子：保留入口并返回空列表，调用方退化回普通结构导出。
 */
public final class InjectedParts {

    /** 一条追加记录：哪个池被加了哪个模板、加了几个。 */
    public static final class Injection {
        private final ResourceLocation pool;
        private final ResourceLocation template;
        private final int count;

        public Injection(ResourceLocation pool, ResourceLocation template, int count) {
            this.pool = pool;
            this.template = template;
            this.count = count;
        }

        public ResourceLocation pool() {
            return pool;
        }

        public ResourceLocation template() {
            return template;
        }

        public int count() {
            return count;
        }
    }

    private InjectedParts() {
    }

    /**
     * 扫描所有模板池，返回与命名空间相关的追加件（池在原命名空间，或模板属于该命名空间）。
     */
    public static List<Injection> scan(MinecraftServer server, String namespace) {
        ExporterLog.LOG.info("追加部件扫描：1.14.4 没有可枚举的模板池注册表，跳过");
        return new ArrayList<>();
    }
}
