package io.github.zgxhzhr.meowarchive.exporter.client;

import io.github.zgxhzhr.meowarchive.exporter.MeowArchive;
import io.github.zgxhzhr.meowarchive.exporter.ModItems;
import io.github.zgxhzhr.meowarchive.exporter.SelectionMode;
import io.github.zgxhzhr.meowarchive.exporter.SingleEntityPicker;
import io.github.zgxhzhr.meowarchive.exporter.core.AutoExport;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportService;
import io.github.zgxhzhr.meowarchive.exporter.gui.ExportHud;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityCapture;
import io.github.zgxhzhr.meowarchive.exporter.render.VoidEntityCapture;
import io.github.zgxhzhr.meowarchive.exporter.structure.SelectionExportService;
import io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.model.ModelResourceLocation;
import net.minecraftforge.client.event.ModelRegistryEvent;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import net.minecraftforge.client.event.RenderWorldLastEvent;
import net.minecraftforge.client.model.ModelLoader;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

/**
 * 客户端事件入口：物品模型、每帧导出推进、自动导出。
 */
@SideOnly(Side.CLIENT)
public final class ClientEvents {

    private ClientEvents() {
    }

    public static void register() {
        EntityCapture.install(VoidEntityCapture.INSTANCE);
        MinecraftForge.EVENT_BUS.register(new ClientEvents());
    }

    @SubscribeEvent
    public void onModelRegistry(ModelRegistryEvent event) {
        ModelLoader.setCustomModelResourceLocation(ModItems.MIAO_WU_JI, 0,
                new ModelResourceLocation(MeowArchive.MOD_ID + ":miao_wu_ji", "inventory"));
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase == TickEvent.Phase.START) {
            // 选区模式优先接管中键/右键，避免同时打开单方块预览或换掉手持物品
            if (SelectionMode.tick(Minecraft.getMinecraft())) {
                return;
            }
            // 必须在原版处理中键选取方块之前，才能拦住创造模式的刷怪蛋
            SingleEntityPicker.tick();
            return;
        }
        AutoExport.tick();
        ExportService.get().tick();
        StructureExportService.get().tick();
        SelectionExportService.get().tick();
        VoidEntityCapture.INSTANCE.onClientTick();
    }

    /** 世界渲染最后阶段：此时帧缓冲里已有天空/雾，需要清屏后重绘目标实体再读回。 */
    @SubscribeEvent
    public void onRenderWorldLast(RenderWorldLastEvent event) {
        VoidEntityCapture.INSTANCE.onRenderWorldLast(event.getPartialTicks());
        SelectionMode.renderWorld(Minecraft.getMinecraft(), event.getPartialTicks());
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
        Minecraft mc = Minecraft.getMinecraft();
        int scaledW = event.getResolution().getScaledWidth();
        int scaledH = event.getResolution().getScaledHeight();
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
