package io.github.zgxhzhr.meowarchive.exporter.structure;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;

import java.util.ArrayList;
import java.util.List;

/**
 * 找出「被追加进现有模板池的部件」。
 *
 * <p><b>1.14.4 为受限实现（占位，始终返回空列表）</b>：本版无法可靠区分原版与运行时追加的
 * 模板池部件，具体接口缺口如下：
 * <ol>
 *   <li><b>没有可枚举的模板池注册表</b>：1.14.4 的模板池由代码静态注册，运行时只有
 *       {@code JigsawPlacement.POOLS}（{@code StructureTemplatePools}），它仅公开
 *       {@code getPool(ResourceLocation)}；内部 {@code Map} 与字段私有，没有遍历接口，
 *       无法拿到运行中的池列表。</li>
 *   <li><b>没有数据包基准池</b>：本版没有 {@code data/minecraft/worldgen/template_pool}
 *       资源，无法读取「资源栈最低优先级的池定义」作为基准与运行时池做差异比较。</li>
 *   <li><b>结论</b>：缺少可靠基准与枚举入口，就无法区分原版池与追加项，也无法证明某个
 *       模板确实由运行时追加。空列表只表示本版不支持追加件扫描，<b>不代表验证通过</b>；
 *       因此保留原有整体结构导出、裸模板导出与模板兜底，不改变既有行为。</li>
 * </ol>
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
     *
     * <p>1.14.4 受限：模板池由代码静态注册，只有 {@code JigsawPlacement.POOLS.getPool(id)}
     * 可按 ID 查询，没有可枚举注册表，也没有 {@code data/minecraft/worldgen/template_pool}
     * 数据包基准池可用于差异比较，因此无法可靠识别运行时追加件，跳过并返回空列表。
     */
    public static List<Injection> scan(MinecraftServer server, String namespace) {
        ExporterLog.LOG.info("追加部件扫描：1.14.4 没有可枚举的模板池注册表（仅 JigsawPlacement.POOLS.getPool 可查），"
                + "也没有数据包 template_pool 基准池，无法区分原版与追加；跳过，保留整体结构与模板导出");
        return new ArrayList<>();
    }
}
