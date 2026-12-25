package io.github.zgxhzhr.meowarchive.exporter.gui;

import io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 导出配方前的确认页：问"这个模组的配方是否必须依赖其它模组"，
 * 勾选的模组会作为"联动模组"放行命名空间过滤（它们的机器/合成逻辑不再被剔除）。
 *
 * <p>每次导出临时选，不写配置。
 */
public class LinkedModScreen extends Screen {

    private static final int ROW_H = 18;

    private final Screen parent;
    private final String namespace;
    private final List<String[]> mods;      // {id, 显示名}
    private final Set<String> picked = new LinkedHashSet<>();

    /** 是否导出动图；默认关闭（采集可能极慢）。 */
    private boolean animatedExport;

    /** 校验失败时的提示文本。 */
    private String errorText = "";

    private int panelX;
    private int panelY;
    private int panelW;
    private int panelH;
    private int listX;
    private int listY;
    private int listW;
    private int listH;
    private int visibleRows;
    private int scroll;
    private int confirmX;
    private int confirmY;
    private int confirmW;
    private int cancelX;
    private int cancelW;

    private final List<String[]> candidates = new ArrayList<>();
    private final boolean guiMode;

    public LinkedModScreen(Screen parent, String namespace, List<String[]> mods) {
        this(parent, namespace, mods, false);
    }

    public LinkedModScreen(Screen parent, String namespace, List<String[]> mods, boolean guiMode) {
        super(Component.literal(guiMode ? "导出 GUI" : "导出配方"));
        this.guiMode = guiMode;
        this.parent = parent;
        this.namespace = namespace;
        // minecraft 与模组自身本来就包含在内，不在列表里出现
        if (mods != null) {
            for (String[] entry : mods) {
                if (entry == null || entry.length < 2) {
                    continue;
                }
                if ("minecraft".equals(entry[0]) || namespace.equals(entry[0])) {
                    continue;
                }
                candidates.add(entry);
            }
        }
        this.mods = candidates;
    }

    @Override
    protected void init() {
        panelW = Math.min(width - 20, Math.max(300, (int) Math.round(width * 0.8)));
        panelH = Math.min(height - 20, Math.max(170, (int) Math.round(height * 0.86)));
        panelX = (width - panelW) / 2;
        panelY = (height - panelH) / 2;

        listX = panelX + 12;
        listW = panelW - 24;
        listY = panelY + 64;   // 上方留出动图开关一行
        int buttonsY = panelY + panelH - 26;
        listH = Math.max(ROW_H, buttonsY - 10 - listY);
        visibleRows = Math.max(1, listH / ROW_H);

        cancelW = 90;
        confirmW = 110;
        int gap = 8;
        confirmX = panelX + panelW - 12 - confirmW;
        cancelX = confirmX - gap - cancelW;
        confirmY = buttonsY;
    }

    private void confirm() {
        // 环境检查：只允许「目标模组 + 勾选的依赖」，以及 MC/加载器本身
        java.util.List<String> linked = new java.util.ArrayList<>(picked);
        java.util.List<String> candidates = new java.util.ArrayList<>();
        for (String[] mod : mods) {
            candidates.add(mod[0]);
        }
        java.util.List<String> extra = RecipeExportApi.extraMods(namespace, linked, candidates);
        if (!extra.isEmpty()) {
            errorText = "存在多余模组，请先移除后再导出：" + String.join(", ", extra);
            return;
        }
        // 配方导出必然包含 GUI 底图
        RecipeExportApi.setAnimatedEnabled(animatedExport);
        RecipeExportApi.setExportGuis(true);
        RecipeExportApi.setGuisOnly(false);
        Minecraft minecraft = Minecraft.getInstance();
        if (picked.isEmpty()) {
            RecipeExportApi.start(namespace);
        } else {
            RecipeExportApi.startWithMods(namespace, picked);
        }
        minecraft.gui.setScreen(null);
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        // 纯色底自绘，不用原版模糊背景
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, width, height, MeowArchiveStyle.SCREEN_BG);
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);

        graphics.fill(panelX, panelY, panelX + panelW, panelY + panelH, MeowArchiveStyle.PANEL_BG);
        MeowArchiveStyle.centered(graphics, font, (guiMode ? "导出 GUI · " : "导出配方 · ") + namespace,
                panelX + panelW / 2, panelY + 10, MeowArchiveStyle.HEADER_COLOR);
        // 动图开关 + 警告
        graphics.text(font, animatedExport ? "[x]" : "[ ]", listX, panelY + 40,
                animatedExport ? MeowArchiveStyle.ACCENT : MeowArchiveStyle.SUBTEXT_COLOR, false);
        graphics.text(font, "导出动图底图（可能耗时极长，默认关闭）", listX + 24, panelY + 40,
                MeowArchiveStyle.TEXT_COLOR, false);
        graphics.text(font, "建议先导静态，再用 force-animated.txt 指定需要动的底图",
                listX + 24, panelY + 51, 0xFFFFAA55, false);
        graphics.text(font,
                "这个模组的配方是否必须依赖其它模组的机器 / 合成逻辑？勾选的模组不会被过滤。",
                listX, panelY + 26, MeowArchiveStyle.SUBTEXT_COLOR, false);

        for (int row = 0; row < visibleRows; row++) {
            int idx = scroll + row;
            if (idx >= mods.size()) {
                break;
            }
            String[] entry = mods.get(idx);
            int rowY = listY + row * ROW_H;
            boolean on = picked.contains(entry[0]);
            if (on) {
                graphics.fill(listX - 2, rowY - 1, listX + listW, rowY + ROW_H - 2, MeowArchiveStyle.ROW_SELECTED);
            }
            graphics.text(font, on ? "[x]" : "[ ]", listX, rowY + 3,
                    on ? MeowArchiveStyle.ACCENT : MeowArchiveStyle.SUBTEXT_COLOR, false);
            graphics.text(font, MeowArchiveStyle.clamp(font, entry[1], listW - 30),
                    listX + 24, rowY + 3, MeowArchiveStyle.TEXT_COLOR, false);
            graphics.text(font, MeowArchiveStyle.clamp(font, entry[0], listW - 30),
                    listX + 24, rowY + 11, MeowArchiveStyle.SUBTEXT_COLOR, false);
        }

        int contentH = mods.size() * ROW_H;
        if (contentH > listH) {
            int trackH = listH - 4;
            int thumbH = Math.max(14, trackH * listH / Math.max(1, contentH));
            int maxScroll = Math.max(1, mods.size() - visibleRows);
            int progress = (int) ((long) Math.min(scroll, maxScroll) * (trackH - thumbH) / maxScroll);
            int barX = listX + listW - 6;
            graphics.fill(barX, listY + 2, barX + 4, listY + 2 + trackH, 0x40000000);
            graphics.fill(barX, listY + 2 + progress, barX + 4, listY + 2 + progress + thumbH, 0xCCFFFFFF);
        }

        graphics.fill(cancelX, confirmY, cancelX + cancelW, confirmY + 20, MeowArchiveStyle.BUTTON_BG);
        MeowArchiveStyle.centered(graphics, font, "取消", cancelX + cancelW / 2, confirmY + 6,
                MeowArchiveStyle.TEXT_COLOR);
        graphics.fill(confirmX, confirmY, confirmX + confirmW, confirmY + 20, MeowArchiveStyle.BUTTON_BG);
        MeowArchiveStyle.centered(graphics, font,
                guiMode ? "导出 GUI"
                        : (picked.isEmpty() ? "直接导出" : "导出（" + picked.size() + " 个联动）"),
                confirmX + confirmW / 2, confirmY + 6, MeowArchiveStyle.ACCENT);

        if (!errorText.isEmpty()) {
            graphics.text(this.font,
                    MeowArchiveStyle.clamp(this.font, errorText, this.width - 24),
                    12, this.height - 14, 0xFFFF6B6B, false);
        }
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        double mouseX = event.x();
        double mouseY = event.y();
        if (MeowArchiveStyle.inRect(confirmX, confirmY, confirmW, 20, mouseX, mouseY)) {
            confirm();
            return true;
        }
        if (MeowArchiveStyle.inRect(listX, panelY + 38, listW, 14, mouseX, mouseY)) {
            animatedExport = !animatedExport;
            return true;
        }
        if (MeowArchiveStyle.inRect(cancelX, confirmY, cancelW, 20, mouseX, mouseY)) {
            Minecraft.getInstance().gui.setScreen(parent);
            return true;
        }
        if (MeowArchiveStyle.inRect(listX, listY, listW, listH, mouseX, mouseY)) {
            int row = (int) ((mouseY - listY) / ROW_H);
            int idx = scroll + row;
            if (idx >= 0 && idx < mods.size()) {
                String id = mods.get(idx)[0];
                if (!picked.remove(id)) {
                    picked.add(id);
                }
            }
            return true;
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (mods.size() > visibleRows && MeowArchiveStyle.inRect(listX, listY, listW, listH, mouseX, mouseY)) {
            scroll = Math.max(0, Math.min(mods.size() - visibleRows,
                    scroll - (int) Math.signum(scrollY) * 2));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
