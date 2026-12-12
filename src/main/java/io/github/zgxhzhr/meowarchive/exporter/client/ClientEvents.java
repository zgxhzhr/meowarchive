package io.github.zgxhzhr.meowarchive.exporter.client;

import io.github.zgxhzhr.meowarchive.exporter.SingleEntityPicker;
import io.github.zgxhzhr.meowarchive.exporter.core.AutoExport;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportService;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityCapture;
import io.github.zgxhzhr.meowarchive.exporter.render.VoidEntityCapture;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;

/**
 * 客户端事件入口：每帧导出推进、自动导出。
 */
public final class ClientEvents {

    private ClientEvents() {
    }

    public static void register() {
        EntityCapture.install(VoidEntityCapture.INSTANCE);
        installModCheck();
        MinecraftForge.EVENT_BUS.register(new ClientEvents());
    }

    /** 只检查「导出界面能列出的模组」：放行本体/MC/加载器、目标命名空间与联动模组。 */
    private static void installModCheck() {
        io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi.setModCheck(
                (namespace, linked, candidates) -> {
                    java.util.Set<String> allowed = new java.util.HashSet<>();
                    // 导出器自身与 MC/加载器永远放行，不能被要求移除
                    allowed.add("meowarchive");
                    allowed.add("minecraft");
                    allowed.add("forge");
                    allowed.add("fml");
                    allowed.add("mcp");
                    if (namespace != null) {
                        allowed.add(namespace.toLowerCase(java.util.Locale.ROOT));
                    }
                    for (String mod : linked) {
                        allowed.add(mod.toLowerCase(java.util.Locale.ROOT));
                    }
                    java.util.Set<String> loaded = new java.util.HashSet<>();
                    for (String id : ClientPlatform.loadedModIds()) {
                        loaded.add(id.toLowerCase(java.util.Locale.ROOT));
                    }
                    java.util.List<String> extra = new java.util.ArrayList<>();
                    for (String candidate : candidates) {
                        String id = candidate.toLowerCase(java.util.Locale.ROOT);
                        if (loaded.contains(id) && !allowed.contains(id)) {
                            extra.add(candidate);
                        }
                    }
                    java.util.Collections.sort(extra);
                    return extra;
                });
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase == TickEvent.Phase.START) {
            // 必须在原版处理按键前读取中键，才能拦住创造模式的选取方块
            SingleEntityPicker.tick();
            return;
        }
        if (event.phase != TickEvent.Phase.END) {
            return;
        }
        AutoExport.tick();
        VoidEntityCapture.INSTANCE.onClientTick();
    }

    /** 世界渲染最后阶段：此时帧缓冲里已有天空/雾，需要清屏后重绘目标实体再读回。 */
    @SubscribeEvent
    public void onRenderWorldLast(RenderWorldLastEvent event) {
        VoidEntityCapture.INSTANCE.onRenderWorldLast(event.getPartialTicks());
    }

    /**
     * HUD 阶段绘制：此时是 2D 正交投影，适合做离屏渲染。
     * 每帧只处理一个目标，避免卡顿。
     */
    @SubscribeEvent
    public void onRenderOverlay(RenderGameOverlayEvent.Post event) {
        if (event.getType() != RenderGameOverlayEvent.ElementType.ALL) {
            return;
        }
        ExportService.get().onHudRender();
    }
}
