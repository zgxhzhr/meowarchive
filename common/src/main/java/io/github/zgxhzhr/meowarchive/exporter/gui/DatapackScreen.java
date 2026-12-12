package io.github.zgxhzhr.meowarchive.exporter.gui;

import io.github.zgxhzhr.meowarchive.exporter.core.DatapackItemExport;
import io.github.zgxhzhr.meowarchive.exporter.platform.Services;
import io.github.zgxhzhr.meowarchive.exporter.scan.NamespaceIndex;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.List;

/**
 * 数据包物品导出界面。
 *
 * <p>纯数据包（不注册物品/方块，机器是"原版物品 + 组件"）无法走常规导出，
 * 这里单独列出从配方里发现的命名空间，点一下就按该命名空间导出虚拟物品。
 */
public final class DatapackScreen extends Screen {

    private static final int ROW_H = 22;

    private final Screen parent;
    private String message = "";

    public DatapackScreen(Screen parent) {
        super(Component.translatable("screen.meowarchive.datapack"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        // 按可导出物品数排序：数量多的数据包排前面，最可能被点的优先出现
        List<String> namespaces = new java.util.ArrayList<>(DatapackItemExport.namespaces());
        java.util.Map<String, Integer> counts = new java.util.HashMap<>();
        for (String ns : namespaces) {
            counts.put(ns, DatapackItemExport.collect(ns).size());
        }
        namespaces.sort((a, b) -> Integer.compare(counts.get(b), counts.get(a)));
        int panelW = Math.min(width - 40, 380);
        int x = (width - panelW) / 2;
        int y = 56;
        int shown = 0;
        for (String ns : namespaces) {
            if (shown >= 10) {
                break;
            }
            String label = label(ns);
            int count = counts.getOrDefault(ns, 0);
            String text = count > 0 ? label + "  (" + count + " 个物品)" : label;
            addRenderableWidget(new WoodButton(x, y, panelW, 20,
                    Component.literal(text), () -> start(ns)));
            y += ROW_H;
            shown++;
        }
        if (shown == 0) {
            message = "没有发现数据包（需要数据包已加载，且其配方有带组件的产出）";
        }
        addRenderableWidget(new WoodButton(x, y + 10, panelW, 20,
                Component.literal("返回"), this::onClose));
    }

    /** 显示名：模组名 → 数据包归属名 → 命名空间。 */
    private static String label(String ns) {
        NamespaceIndex.Owner owner = NamespaceIndex.owner(ns);
        if (owner != null && owner.name != null && !owner.name.isBlank()) {
            return owner.name + " (" + ns + ")";
        }
        try {
            String modName = Services.PLATFORM.modName(ns);
            if (modName != null && !modName.isBlank()) {
                return modName + " (" + ns + ")";
            }
        } catch (Throwable ignored) {
            // 取不到就用命名空间
        }
        return ns;
    }

    private void start(String namespace) {
        String err = DatapackItemExport.start(namespace);
        message = err == null ? ("已开始导出：" + namespace) : err;
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY,
            float partialTick) {
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
        String t = title.getString();
        graphics.text(font, t, (width - font.width(t)) / 2, 24, 0xFFFFFFFF, false);
        String tip = "选择要导出的数据包（按配方里的物品/组件导出）";
        graphics.text(font, tip, (width - font.width(tip)) / 2, 38, 0xFFAAAAAA, false);
        if (!message.isBlank()) {
            graphics.text(font, message, (width - font.width(message)) / 2,
                    height - 34, 0xFFFFAA55, false);
        }
    }

    @Override
    public void onClose() {
        if (minecraft != null) {
            minecraft.setScreen(parent);
        }
    }
}
