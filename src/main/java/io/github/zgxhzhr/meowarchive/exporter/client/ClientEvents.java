package io.github.zgxhzhr.meowarchive.exporter.client;

import io.github.zgxhzhr.meowarchive.exporter.SelectionMode;
import io.github.zgxhzhr.meowarchive.exporter.SingleEntityPicker;
import io.github.zgxhzhr.meowarchive.exporter.core.AutoExport;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportService;
import io.github.zgxhzhr.meowarchive.exporter.gui.ExportHud;
import io.github.zgxhzhr.meowarchive.exporter.render.VoidEntityCapture;
import io.github.zgxhzhr.meowarchive.exporter.structure.SelectionExportService;
import io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.client.Minecraft;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import net.minecraftforge.common.MinecraftForge;

/**
 * 客户端事件入口：每帧导出推进、自动导出。
 */
@SideOnly(Side.CLIENT)
public final class ClientEvents {

    private ClientEvents() {
    }

    public static void register() {
        ClientEvents handler = new ClientEvents();
        MinecraftForge.EVENT_BUS.register(handler);
        FMLCommonHandler.instance().bus().register(handler);
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase == TickEvent.Phase.START) {
            // 选区模式优先接管中键/右键，避免同时打开单方块预览或换掉手持物品
            if (SelectionMode.tick(Minecraft.getMinecraft())) {
                return;
            }
            // 必须在原版处理鼠标点击（含中键选取方块）之前执行
            SingleEntityPicker.tick();
            VoidEntityCapture.INSTANCE.onClientTick();
            return;
        }
        AutoExport.tick();
        ExportService.get().tick();
        StructureExportService.get().tick();
        SelectionExportService.get().tick();
    }

    /** 虚空拍照需要服务端生成/清理实体，老版本没有统一调度 API，用 tick 队列执行。 */
    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase == TickEvent.Phase.END) {
            VoidEntityCapture.drainServerTasks();
        }
    }

    /** 世界渲染结束：读回主帧缓冲，完成一次虚空拍照。 */
    @SubscribeEvent
    public void onRenderWorldLast(RenderWorldLastEvent event) {
        VoidEntityCapture.INSTANCE.onRenderWorldLast(event.partialTicks);
        SelectionMode.renderWorld(Minecraft.getMinecraft(), event.partialTicks);
    }

    /**
     * HUD 阶段绘制：此时是 2D 正交投影，适合做离屏渲染。
     * 每帧只处理一个目标，避免卡顿。
     */
    @SubscribeEvent
    public void onRenderOverlay(RenderGameOverlayEvent.Post event) {
        if (event.type != RenderGameOverlayEvent.ElementType.ALL) {
            return;
        }
        ExportService.get().onHudRender();
        Minecraft mc = Minecraft.getMinecraft();
        int scaledW = event.resolution.getScaledWidth();
        int scaledH = event.resolution.getScaledHeight();
        SelectionMode.render(mc, scaledW, scaledH);
        if (mc.currentScreen == null) {
            if (StructureExportService.get().isRunning()) {
                StructureExportService structure = StructureExportService.get();
                double fraction = structure.progressFraction();
                ExportHud.draw(mc.fontRenderer, 4, 4, 260,
                        "导出中：" + structure.currentLabel(), fraction,
                        ExportHud.detail(structure.done(), structure.total(), fraction,
                                structure.phaseText()));
            } else if (SelectionExportService.get().isRunning()) {
                SelectionExportService selection = SelectionExportService.get();
                ExportHud.draw(mc.fontRenderer, 4, 4, 260, "选区导出中",
                        selection.progressFraction(), selection.message());
            }
        }
    }
}
