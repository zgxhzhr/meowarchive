package io.github.zgxhzhr.meowarchive.exporter.gui;

import io.github.zgxhzhr.meowarchive.exporter.client.ClientPlatform;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportMode;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportRequest;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportService;
import io.github.zgxhzhr.meowarchive.exporter.core.EntityRenderMode;
import io.github.zgxhzhr.meowarchive.exporter.core.ItemRenderMode;
import io.github.zgxhzhr.meowarchive.exporter.core.Target;
import io.github.zgxhzhr.meowarchive.exporter.scan.RegistryScanner;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.client.renderer.GlStateManager;
import net.minecraft.util.Util;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import org.lwjgl.input.Mouse;

import java.io.File;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 导出主界面：命名空间、类型、尺寸、模式、进度。
 *
 * <p>视觉层级：纯色底 → 木色主面板 → 分区（命名空间 / 导出选项 / 状态 / 操作）。
 */
@SideOnly(Side.CLIENT)
public final class ExporterScreen extends GuiScreen {
    private static final int ROW_H = 24;
    private static final int PAD = 14;
    private static final float BRIGHTNESS_MIN = 0.5F;
    private static final float BRIGHTNESS_MAX = 3.0F;

    private final List<NsEntry> namespaces = new ArrayList<>();
    private final List<NsEntry> filteredNamespaces = new ArrayList<>();
    private final Set<String> selected = new HashSet<>();
    private GuiTextField nsSearch;
    private ExportMode mode = ExportMode.FULL;
    private boolean items = true;
    private boolean entities = true;
    private boolean effects = true;
    private boolean fluids = true;
    private boolean size32 = true;
    private boolean size128 = true;
    private boolean animated = true;
    private int scroll;
    private String message = "";
    private WoodButton modeButton;
    private WoodButton itemsButton;
    private WoodButton entitiesButton;
    private WoodButton effectsButton;
    private WoodButton fluidsButton;
    private WoodButton size32Button;
    private WoodButton size128Button;
    private WoodButton animatedButton;
    private WoodButton vanillaItemButton;
    private WoodButton offscreenItemButton;
    private WoodButton captureModeButton;
    private WoodButton offscreenModeButton;
    private WoodButton speedButton;
    private WoodButton qualityButton;
    private WoodButton cancelButton;
    private EntityRenderMode entityRenderMode = EntityRenderMode.CAPTURE;
    private ItemRenderMode itemRenderMode = ItemRenderMode.VANILLA;
    /** false = 速度优先（固定位置），true = 质量优先（每次换槽位）。 */
    private boolean voidQuality;
    private int itemModeLabelY;
    private int entityModeLabelY;
    private int entityHintY;
    private float iconBrightness = 1.0F;
    private boolean brightnessDragging;
    private int brightnessX;
    private int brightnessY;
    private int brightnessW;
    private int brightnessH;

    private int panelX;
    private int panelY;
    private int panelW;
    private int panelH;
    private int contentLeft;
    private int contentRight;
    private int contentTop;
    private int listX;
    private int listY;
    private int listW;
    private int listH;
    private int visibleRows;
    private int rightX;
    private int rightW;
    private int statusY;
    private int actionY;

    public ExporterScreen() {
    }

    @Override
    public void initGui() {
        this.buttonList.clear();
        namespaces.clear();
        animated = ExporterConfig.get().animatedIcons;
        iconBrightness = ExporterConfig.get().iconBrightness;
        entityRenderMode = EntityRenderMode.byId(ExporterConfig.get().entityRenderMode);
        voidQuality = ExporterConfig.get().voidCaptureQuality;
        Set<String> contentNamespaces = RegistryScanner.contentNamespaces();
        Map<String, String> modIdByLower = new HashMap<>();
        for (String id : ClientPlatform.loadedModIds()) {
            if (isHiddenNamespace(id)) {
                continue;
            }
            modIdByLower.put(id.toLowerCase(Locale.ROOT), id);
        }
        List<String> domains = new ArrayList<>(contentNamespaces);
        java.util.Collections.sort(domains);
        for (String domain : domains) {
            if (isHiddenNamespace(domain)) {
                continue;
            }
            // 注册域被 ResourceLocation 强制小写，modId 却可能是 "Jaffas" 这类带大写的名字；
            // 按小写匹配回原始 modId 取显示名，匹配不到就直接用域名，避免整块内容被漏掉。
            String modId = modIdByLower.get(domain.toLowerCase(Locale.ROOT));
            namespaces.add(new NsEntry(domain, modId == null ? domain : ClientPlatform.modName(modId)));
        }
        if (contentNamespaces.contains("minecraft")) {
            namespaces.add(0, new NsEntry("minecraft", "Minecraft"));
        }
        if (selected.isEmpty() && !namespaces.isEmpty()) {
            selected.add(namespaces.get(0).id);
        }

        // 自适应：屏幕 92% 宽 / 94% 高，并保证最小可用尺寸。
        // GUI 缩放 4 时可用宽度只有 ~317 单位，固定 560 会被裁掉。
        panelW = Math.min(width - 20, Math.max(280, (int) Math.round(width * 0.92)));
        panelH = Math.min(height - 20, Math.max(150, (int) Math.round(height * 0.94)));
        panelX = (width - panelW) / 2;
        panelY = (height - panelH) / 2;
        contentLeft = panelX + PAD;
        contentRight = panelX + panelW - PAD;
        contentTop = panelY + 32;

        rightW = Math.min(208, Math.max(150, (contentRight - contentLeft) / 2));
        rightX = contentRight - rightW;
        listX = contentLeft;
        listW = rightX - 12 - listX;
        listY = contentTop + 33;

        actionY = panelY + panelH - PAD - 20;
        statusY = actionY - 30;
        listH = Math.max(36, statusY - 8 - listY);
        visibleRows = Math.max(2, listH / ROW_H);

        nsSearch = new GuiTextField(0, fontRenderer, listX, contentTop + 13, listW, 16);
        nsSearch.setMaxStringLength(64);
        nsSearch.setFocused(true);
        refreshNamespaces();

        int y = contentTop + 13;
        modeButton = new WoodButton(1, rightX, y, rightW, 20, modeLabel(), () -> {
            if (mode == ExportMode.FULL) {
                mode = ExportMode.JSON_ONLY;
            } else if (mode == ExportMode.JSON_ONLY) {
                mode = ExportMode.ICONS_ONLY;
            } else {
                mode = ExportMode.FULL;
            }
            modeButton.setMessage(modeLabel());
        });
        buttonList.add(modeButton);

        int half = (rightW - 8) / 2;
        itemsButton = new WoodButton(2, rightX, y + 25, half, 20, "物品 / 方块", () -> {
            items = !items;
            itemsButton.setChecked(items);
        }).withCheckBox(items);
        buttonList.add(itemsButton);
        entitiesButton = new WoodButton(3, rightX + rightW - half, y + 25, half, 20, "实体", () -> {
            entities = !entities;
            entitiesButton.setChecked(entities);
        }).withCheckBox(entities);
        buttonList.add(entitiesButton);
        effectsButton = new WoodButton(4, rightX, y + 50, half, 20, "效果", () -> {
            effects = !effects;
            effectsButton.setChecked(effects);
        }).withCheckBox(effects);
        buttonList.add(effectsButton);
        fluidsButton = new WoodButton(13, rightX + rightW - half, y + 50, half, 20, "流体", () -> {
            fluids = !fluids;
            fluidsButton.setChecked(fluids);
        }).withCheckBox(fluids);
        buttonList.add(fluidsButton);

        size32Button = new WoodButton(5, rightX, y + 75, half, 20, "32×32", () -> {
            size32 = !size32;
            size32Button.setChecked(size32);
        }).withCheckBox(size32);
        buttonList.add(size32Button);
        size128Button = new WoodButton(6, rightX + rightW - half, y + 75, half, 20, "128×128", () -> {
            size128 = !size128;
            size128Button.setChecked(size128);
        }).withCheckBox(size128);
        buttonList.add(size128Button);

        buttonList.add(new WoodButton(7, rightX, y + 100, half, 20, "导出单个图标…",
                () -> mc.displayGuiScreen(new TargetPickerScreen(this, pickerRequest()))));
        animatedButton = new WoodButton(11, rightX + rightW - half, y + 100, half, 20, "动图导出", () -> {
            animated = !animated;
            ExporterConfig.get().animatedIcons = animated;
            ExporterConfig.save();
            animatedButton.setChecked(animated);
        }).withCheckBox(animated);
        buttonList.add(animatedButton);

        int resetW = 42;
        brightnessX = rightX;
        brightnessY = y + 125;
        brightnessW = rightW - resetW - 4;
        brightnessH = 20;
        buttonList.add(new WoodButton(12, rightX + rightW - resetW, y + 125, resetW, 20, "默认", () -> {
            setIconBrightness(1.0F);
            ExporterConfig.save();
        }));

        // 物品渲染方式：二选一（单选），组标题画在按钮上方
        itemRenderMode = ItemRenderMode.byId(ExporterConfig.get().itemRenderMode);
        itemModeLabelY = y + 149;
        int itemModeY = y + 159;
        vanillaItemButton = new WoodButton(17, rightX, itemModeY, half, 20, ItemRenderMode.VANILLA.label, () -> {
            setItemRenderMode(ItemRenderMode.VANILLA);
        }).withCheckBox(itemRenderMode == ItemRenderMode.VANILLA);
        buttonList.add(vanillaItemButton);
        offscreenItemButton = new WoodButton(18, rightX + rightW - half, itemModeY, half, 20,
                ItemRenderMode.OFFSCREEN.label, () -> {
            setItemRenderMode(ItemRenderMode.OFFSCREEN);
        }).withCheckBox(itemRenderMode == ItemRenderMode.OFFSCREEN);
        buttonList.add(offscreenItemButton);

        // 实体渲染方式：二选一（单选），组标题画在按钮上方
        entityModeLabelY = y + 183;
        int entityModeY = y + 193;
        captureModeButton = new WoodButton(14, rightX, entityModeY, half, 20, "虚空拍照", () -> {
            setEntityRenderMode(EntityRenderMode.CAPTURE);
        }).withCheckBox(entityRenderMode == EntityRenderMode.CAPTURE);
        buttonList.add(captureModeButton);
        offscreenModeButton = new WoodButton(15, rightX + rightW - half, entityModeY, half, 20, "离屏渲染", () -> {
            setEntityRenderMode(EntityRenderMode.OFFSCREEN);
        }).withCheckBox(entityRenderMode == EntityRenderMode.OFFSCREEN);
        buttonList.add(offscreenModeButton);
        entityHintY = entityModeY + 23;

        // 虚空拍照位置：速度优先=固定位置（原行为），质量优先=每次换槽位
        int voidModeY = entityModeY + 33;
        speedButton = new WoodButton(19, rightX, voidModeY, half, 20, "速度优先", () -> {
            setVoidQuality(false);
        }).withCheckBox(!voidQuality);
        buttonList.add(speedButton);
        qualityButton = new WoodButton(20, rightX + rightW - half, voidModeY, half, 20, "质量优先", () -> {
            setVoidQuality(true);
        }).withCheckBox(voidQuality);
        buttonList.add(qualityButton);

        int gap = 8;
        int closeW = 72;
        int openW = 92;
        int cancelW = 80;
        int startW = Math.max(80, contentRight - contentLeft - closeW - openW - cancelW - gap * 3);
        buttonList.add(new WoodButton(8, contentLeft, actionY, startW, 20, "开始导出", this::start));
        cancelButton = new WoodButton(16, contentLeft + startW + gap, actionY, cancelW, 20, "中断导出",
                this::cancelExport);
        buttonList.add(cancelButton);
        buttonList.add(new WoodButton(9, contentLeft + startW + cancelW + gap * 2, actionY, openW, 20, "打开目录",
                this::openOutput));
        buttonList.add(new WoodButton(10, contentRight - closeW, actionY, closeW, 20, "关闭",
                () -> mc.displayGuiScreen(null)));
    }

    /** 切换物品渲染方式（互斥单选），并立刻写入配置。 */
    private void setItemRenderMode(ItemRenderMode renderMode) {
        itemRenderMode = renderMode;
        ExporterConfig.get().itemRenderMode = renderMode.id;
        ExporterConfig.save();
        if (vanillaItemButton != null) {
            vanillaItemButton.setChecked(renderMode == ItemRenderMode.VANILLA);
        }
        if (offscreenItemButton != null) {
            offscreenItemButton.setChecked(renderMode == ItemRenderMode.OFFSCREEN);
        }
    }

    private void setEntityRenderMode(EntityRenderMode renderMode) {
        entityRenderMode = renderMode;
        ExporterConfig.get().entityRenderMode = renderMode.id;
        ExporterConfig.save();
        if (captureModeButton != null) {
            captureModeButton.setChecked(renderMode == EntityRenderMode.CAPTURE);
        }
        if (offscreenModeButton != null) {
            offscreenModeButton.setChecked(renderMode == EntityRenderMode.OFFSCREEN);
        }
    }

    /** 切换虚空拍照位置策略（互斥单选），并立刻写入配置。 */
    private void setVoidQuality(boolean quality) {
        voidQuality = quality;
        ExporterConfig.get().voidCaptureQuality = quality;
        ExporterConfig.save();
        if (speedButton != null) {
            speedButton.setChecked(!quality);
        }
        if (qualityButton != null) {
            qualityButton.setChecked(quality);
        }
    }

    private void cancelExport() {
        if (ExportService.get().isRunning()) {
            ExportService.get().cancel();
            message = "正在中断导出…";
        }
    }

    private void start() {
        if (ExportService.get().isRunning()) {
            message = "已有任务在运行";
            return;
        }
        if (selected.isEmpty()) {
            message = "至少选择一个命名空间";
            return;
        }
        if (!items && !entities && !effects && !fluids) {
            message = "至少选择一种类型";
            return;
        }
        message = "";
        ExporterConfig.save();
        String err = ExportService.get().start(baseRequest(mode));
        if (err != null) {
            message = err;
        }
    }

    private ExportRequest baseRequest(ExportMode exportMode) {
        ExportRequest request = new ExportRequest(exportMode);
        request.entityRenderMode = entityRenderMode;
        request.itemRenderMode = itemRenderMode;
        request.namespaces.addAll(selected);
        if (items) {
            request.kinds.add(Target.Kind.ITEM);
        }
        if (entities) {
            request.kinds.add(Target.Kind.ENTITY);
        }
        if (effects) {
            request.kinds.add(Target.Kind.EFFECT);
        }
        if (fluids) {
            request.kinds.add(Target.Kind.FLUID);
        }
        if (size32) {
            request.sizes.add(32);
        }
        if (size128) {
            request.sizes.add(128);
        }
        return request;
    }

    /**
     * 单个导出的选择器需要浏览全部命名空间与类型，不能沿用主界面当前的勾选，
     * 否则只能看到默认选中的那一个命名空间。
     */
    private ExportRequest pickerRequest() {
        ExportRequest request = new ExportRequest(ExportMode.SINGLE_ICON);
        request.entityRenderMode = entityRenderMode;
        request.itemRenderMode = itemRenderMode;
        for (NsEntry entry : namespaces) {
            request.namespaces.add(entry.id);
        }
        request.kinds.add(Target.Kind.ITEM);
        request.kinds.add(Target.Kind.ENTITY);
        request.kinds.add(Target.Kind.EFFECT);
        request.kinds.add(Target.Kind.FLUID);
        if (size32) {
            request.sizes.add(32);
        }
        if (size128) {
            request.sizes.add(128);
        }
        return request;
    }

    private void openOutput() {
        Path path = ExporterConfig.get().outputPath();
        try {
            if (java.awt.Desktop.isDesktopSupported()) {
                java.awt.Desktop.getDesktop().open(path.toFile());
            } else {
                message = "当前系统不支持打开目录：" + path;
            }
        } catch (Throwable e) {
            message = "无法打开目录：" + e.getMessage();
        }
    }

    private String modeLabel() {
        return "模式：" + mode.label;
    }

    private static boolean isHiddenNamespace(String id) {
        return "minecraft".equals(id) || "java".equals(id) || "forge".equals(id)
                || "fml".equals(id) || "mcp".equals(id);
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        MeowArchiveStyle.fill(0, 0, width, height, MeowArchiveStyle.SCREEN_BG);
        MeowArchiveStyle.panel(panelX, panelY, panelW, panelH);

        MeowArchiveStyle.centered(fontRenderer, "喵呜档案导出器", width / 2, panelY + 9,
                MeowArchiveStyle.HEADER_COLOR);
        MeowArchiveStyle.separator(panelX + 10, panelX + panelW - 10, panelY + 25);

        fontRenderer.drawString("命名空间", listX, contentTop, MeowArchiveStyle.HEADER_COLOR, false);
        String count = "已选 " + selected.size() + " · 显示 " + filteredNamespaces.size()
                + "/" + namespaces.size();
        fontRenderer.drawString(count, listX + listW - fontRenderer.getStringWidth(count), contentTop,
                MeowArchiveStyle.SUBTEXT_COLOR, false);
        fontRenderer.drawString("导出选项", rightX, contentTop, MeowArchiveStyle.HEADER_COLOR, false);

        nsSearch.drawTextBox();
        if (nsSearch.getText().isEmpty()) {
            fontRenderer.drawString("搜索命名空间名或 id", listX + 4, contentTop + 17,
                    MeowArchiveStyle.SUBTEXT_COLOR, false);
        }
        renderList(mouseX, mouseY);
        renderStatus();
        renderBrightnessSlider(mouseX, mouseY);
        // 渲染方式的分组标题与提示：物品、实体各自一组，效果不理想时可以切换
        fontRenderer.drawString(MeowArchiveStyle.clamp(fontRenderer, "物品", rightW),
                rightX, itemModeLabelY, MeowArchiveStyle.SUBTEXT_COLOR, false);
        fontRenderer.drawString(MeowArchiveStyle.clamp(fontRenderer, "实体", rightW),
                rightX, entityModeLabelY, MeowArchiveStyle.SUBTEXT_COLOR, false);
        fontRenderer.drawString(MeowArchiveStyle.clamp(fontRenderer,
                "虚空拍照（仅实体）", rightW),
                rightX, entityHintY, MeowArchiveStyle.SUBTEXT_COLOR, false);

        super.drawScreen(mouseX, mouseY, partialTicks);
    }

    /** 图标亮度滑条：上行标签与数值，下行轨道与手柄。 */
    private void renderBrightnessSlider(int mouseX, int mouseY) {
        boolean hovered = MeowArchiveStyle.inRect(brightnessX, brightnessY, brightnessW, brightnessH,
                mouseX, mouseY);
        MeowArchiveStyle.fill(brightnessX, brightnessY, brightnessX + brightnessW,
                brightnessY + brightnessH,
                hovered || brightnessDragging ? MeowArchiveStyle.BUTTON_BG_HOVER : MeowArchiveStyle.BUTTON_BG);
        MeowArchiveStyle.outline(brightnessX, brightnessY, brightnessW, brightnessH,
                MeowArchiveStyle.PANEL_BORDER);

        fontRenderer.drawString("图标亮度", brightnessX + 6, brightnessY + 4,
                MeowArchiveStyle.TEXT_COLOR, false);
        String value = String.format(Locale.ROOT, "%.2f×", iconBrightness);
        fontRenderer.drawString(value, brightnessX + brightnessW - 6 - fontRenderer.getStringWidth(value),
                brightnessY + 4, MeowArchiveStyle.ACCENT, false);

        int trackX = brightnessX + 6;
        int trackW = brightnessW - 12;
        int trackY = brightnessY + 14;
        MeowArchiveStyle.fill(trackX, trackY, trackX + trackW, trackY + 2, 0x40FFFFFF);
        float progress = (iconBrightness - BRIGHTNESS_MIN) / (BRIGHTNESS_MAX - BRIGHTNESS_MIN);
        int handleX = trackX + Math.round(progress * trackW);
        MeowArchiveStyle.fill(handleX - 2, trackY - 2, handleX + 2, trackY + 4,
                MeowArchiveStyle.ACCENT);
        MeowArchiveStyle.outline(handleX - 3, trackY - 3, 7, 8, MeowArchiveStyle.PANEL_BORDER);
    }

    private void updateIconBrightness(int mouseX) {
        int trackX = brightnessX + 6;
        int trackW = brightnessW - 12;
        float progress = Math.max(0.0F, Math.min(1.0F, (mouseX - trackX) / (float) trackW));
        setIconBrightness(BRIGHTNESS_MIN + progress * (BRIGHTNESS_MAX - BRIGHTNESS_MIN));
    }

    /** 写回内存值（量化到 0.01），关闭界面或开始导出时再落盘。 */
    private void setIconBrightness(float value) {
        float clamped = Math.max(BRIGHTNESS_MIN, Math.min(BRIGHTNESS_MAX, value));
        iconBrightness = Math.round(clamped * 100.0F) / 100.0F;
        ExporterConfig.get().iconBrightness = iconBrightness;
    }

    private void renderList(int mouseX, int mouseY) {
        MeowArchiveStyle.fill(listX, listY, listX + listW, listY + listH, MeowArchiveStyle.LIST_BG);
        MeowArchiveStyle.outline(listX, listY, listW, listH, 0x558B5A2B);

        if (filteredNamespaces.isEmpty()) {
            fontRenderer.drawString(namespaces.isEmpty() ? "没有可导出的命名空间" : "没有匹配的命名空间",
                    listX + 8, listY + 8, MeowArchiveStyle.SUBTEXT_COLOR, false);
            return;
        }

        MeowArchiveStyle.enableScissor(mc, listX, listY, listW, listH);
        for (int row = 0; row < visibleRows; row++) {
            int idx = scroll + row;
            if (idx >= filteredNamespaces.size()) {
                break;
            }
            NsEntry entry = filteredNamespaces.get(idx);
            int rowY = listY + row * ROW_H;
            boolean on = selected.contains(entry.id);
            boolean hover = MeowArchiveStyle.inRect(listX, rowY, listW, ROW_H, mouseX, mouseY);
            if (on) {
                MeowArchiveStyle.fill(listX, rowY, listX + listW, rowY + ROW_H - 1,
                        MeowArchiveStyle.ROW_SELECTED);
            } else if (hover) {
                MeowArchiveStyle.fill(listX, rowY, listX + listW, rowY + ROW_H - 1,
                        MeowArchiveStyle.ROW_HOVER);
            }
            MeowArchiveStyle.checkBox(listX + 6, rowY + 7, on);
            int textLeft = listX + 6 + MeowArchiveStyle.checkSize() + 6;
            int textW = listX + listW - 6 - textLeft;
            fontRenderer.drawString(MeowArchiveStyle.clamp(fontRenderer, entry.name, textW), textLeft,
                    rowY + 3, on ? MeowArchiveStyle.ACCENT : MeowArchiveStyle.TEXT_COLOR, false);
            fontRenderer.drawString(MeowArchiveStyle.clamp(fontRenderer, entry.id, textW), textLeft,
                    rowY + 13, MeowArchiveStyle.SUBTEXT_COLOR, false);
        }
        MeowArchiveStyle.disableScissor();

        int contentH = filteredNamespaces.size() * ROW_H;
        if (contentH > listH) {
            int trackH = listH - 4;
            int thumbH = Math.max(16, trackH * listH / contentH);
            int maxScroll = contentH - listH;
            int progress = Math.min(trackH - thumbH,
                    (int) ((long) scroll * (trackH - thumbH) / Math.max(1, maxScroll)));
            int barX = listX + listW - 7;
            // 轨道 + 加粗滑块（原来 2px 半透明，小窗口下几乎看不见）
            MeowArchiveStyle.fill(barX, listY + 2, barX + 5, listY + 2 + trackH, 0x40000000);
            MeowArchiveStyle.fill(barX, listY + 2 + progress, barX + 5,
                    listY + 2 + progress + thumbH, 0xCCFFFFFF);
        }
    }

    private void renderStatus() {
        ExportService service = ExportService.get();
        if (service.isRunning()) {
            String label = MeowArchiveStyle.clamp(fontRenderer, "导出中：" + service.currentLabel(),
                    contentRight - contentLeft);
            fontRenderer.drawString(label, contentLeft, statusY, MeowArchiveStyle.ACCENT, false);
            int barW = contentRight - contentLeft;
            MeowArchiveStyle.fill(contentLeft, statusY + 11, contentLeft + barW, statusY + 17, 0x66000000);
            // 用精确浮点比例画进度条，避免只按条目数取整导致长时间停在 0%
            double fraction = service.progressFraction();
            int filled = (int) (barW * fraction);
            MeowArchiveStyle.fill(contentLeft, statusY + 11, contentLeft + filled, statusY + 17,
                    0xFFD0A060);
            String detail = service.done() + " / " + service.total()
                    + "  " + String.format(Locale.ROOT, "%.2f%%", fraction * 100.0);
            List<String> log = service.recentLog();
            if (!log.isEmpty()) {
                detail += " · " + log.get(log.size() - 1);
            }
            fontRenderer.drawString(MeowArchiveStyle.clamp(fontRenderer, detail,
                    contentRight - contentLeft), contentLeft, statusY + 20,
                    MeowArchiveStyle.SUBTEXT_COLOR, false);
            return;
        }
        String line;
        int color;
        if (!message.isEmpty()) {
            line = message;
            color = MeowArchiveStyle.ACCENT;
        } else if (!service.error().isEmpty()) {
            line = service.error();
            color = MeowArchiveStyle.DANGER;
        } else if (!service.lastResult().isEmpty()) {
            line = service.lastResult();
            color = MeowArchiveStyle.ACCENT;
        } else {
            line = "就绪";
            color = MeowArchiveStyle.SUBTEXT_COLOR;
        }
        fontRenderer.drawString(MeowArchiveStyle.clamp(fontRenderer, line, contentRight - contentLeft),
                contentLeft, statusY, color, false);
        fontRenderer.drawString(MeowArchiveStyle.clamp(fontRenderer,
                "输出：" + ExporterConfig.get().outputPath(), contentRight - contentLeft),
                contentLeft, statusY + 11, MeowArchiveStyle.SUBTEXT_COLOR, false);
    }

    @Override
    protected void mouseClicked(int mouseX, int mouseY, int mouseButton) throws java.io.IOException {
        if (nsSearch.mouseClicked(mouseX, mouseY, mouseButton)) {
            return;
        }
        if (mouseButton == 0 && MeowArchiveStyle.inRect(brightnessX, brightnessY, brightnessW,
                brightnessH, mouseX, mouseY)) {
            brightnessDragging = true;
            updateIconBrightness(mouseX);
            return;
        }
        if (mouseButton == 0 && MeowArchiveStyle.inRect(listX, listY, listW, listH, mouseX, mouseY)) {
            int row = (mouseY - listY) / ROW_H;
            int idx = scroll + row;
            if (idx < filteredNamespaces.size()) {
                String id = filteredNamespaces.get(idx).id;
                if (!selected.remove(id)) {
                    selected.add(id);
                }
                return;
            }
        }
        super.mouseClicked(mouseX, mouseY, mouseButton);
    }

    @Override
    protected void mouseClickMove(int mouseX, int mouseY, int clickedMouseButton, long timeSinceLastClick) {
        if (brightnessDragging) {
            updateIconBrightness(mouseX);
            return;
        }
        super.mouseClickMove(mouseX, mouseY, clickedMouseButton, timeSinceLastClick);
    }

    @Override
    protected void mouseReleased(int mouseX, int mouseY, int state) {
        if (brightnessDragging) {
            brightnessDragging = false;
            ExporterConfig.save();
        }
        super.mouseReleased(mouseX, mouseY, state);
    }

    @Override
    public void onGuiClosed() {
        ExporterConfig.save();
        super.onGuiClosed();
    }

    @Override
    protected void keyTyped(char typedChar, int keyCode) throws java.io.IOException {
        if (nsSearch.textboxKeyTyped(typedChar, keyCode)) {
            refreshNamespaces();
            return;
        }
        super.keyTyped(typedChar, keyCode);
    }

    @Override
    public void handleMouseInput() throws java.io.IOException {
        super.handleMouseInput();
        int delta = Mouse.getEventDWheel();
        if (delta != 0 && filteredNamespaces.size() > visibleRows) {
            int mouseX = Mouse.getEventX() * width / mc.displayWidth;
            int mouseY = height - Mouse.getEventY() * height / mc.displayHeight - 1;
            if (MeowArchiveStyle.inRect(listX, listY, listW, listH, mouseX, mouseY)) {
                scroll = Math.max(0, Math.min(filteredNamespaces.size() - visibleRows,
                        scroll - Integer.signum(delta)));
            }
        }
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }

    private void refreshNamespaces() {
        String query = nsSearch == null ? "" : nsSearch.getText().trim().toLowerCase(Locale.ROOT);
        filteredNamespaces.clear();
        for (NsEntry entry : namespaces) {
            if (query.isEmpty()
                    || entry.id.toLowerCase(Locale.ROOT).contains(query)
                    || entry.name.toLowerCase(Locale.ROOT).contains(query)) {
                filteredNamespaces.add(entry);
            }
        }
        scroll = 0;
    }

    private static final class NsEntry {
        final String id;
        final String name;

        NsEntry(String id, String name) {
            this.id = id;
            this.name = name;
        }
    }
}
