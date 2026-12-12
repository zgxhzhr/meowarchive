package io.github.zgxhzhr.meowarchive.exporter.gui;

import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.EntityRenderMode;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportMode;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportRequest;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportService;
import io.github.zgxhzhr.meowarchive.exporter.core.ItemRenderMode;
import io.github.zgxhzhr.meowarchive.exporter.core.Target;
import io.github.zgxhzhr.meowarchive.exporter.platform.Services;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;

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
public final class ExporterScreen extends Screen {
    private static final int ROW_H = 24;
    private static final int PAD = 14;

    private final List<NsEntry> namespaces = new ArrayList<>();
    private final List<NsEntry> filteredNamespaces = new ArrayList<>();
    private final Set<String> selected = new HashSet<>();
    private EditBox nsSearch;
    private ExportMode mode = ExportMode.FULL;
    private boolean items = true;
    private boolean entities = true;
    private boolean effects = true;
    private boolean fluids = true;
    private boolean size32 = true;
    private boolean size128 = true;
    private boolean animated = true;
    private EntityRenderMode entityRenderMode = EntityRenderMode.CAPTURE;
    private ItemRenderMode itemRenderMode = ItemRenderMode.VANILLA;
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
    private WoodButton captureButton;
    private WoodButton offscreenButton;
    private WoodButton vanillaItemButton;
    private WoodButton offscreenItemButton;
    private WoodSlider brightnessSlider;
    private WoodButton startButton;
    /** false = 速度优先（固定位置），true = 质量优先（每次换槽位）。 */
    private boolean voidQuality;
    private WoodButton speedButton;
    private WoodButton qualityButton;
    private int voidLabelY;
    private boolean tooSmall;
    private int speedX;
    private int speedY;
    private int speedW;
    private int speedH;
    private int qualityX;
    private int qualityY;
    private int qualityW;
    private int qualityH;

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
        super(Component.translatable("screen.meowarchive.exporter"));
    }

    @Override
    protected void init() {
        namespaces.clear();
        animated = ExporterConfig.get().animatedIcons;
        Set<String> contentNamespaces = contentNamespaces();
        Map<String, String> modIdByLower = new HashMap<>();
        for (String id : Services.PLATFORM.loadedModIds()) {
            if (isHiddenNamespace(id)) {
                continue;
            }
            modIdByLower.put(id.toLowerCase(Locale.ROOT), id);
        }
        List<String> domains = new ArrayList<>(contentNamespaces);
        domains.sort(String::compareTo);
        for (String domain : domains) {
            if (isHiddenNamespace(domain)) {
                continue;
            }
            // 注册表命名空间被强制小写，modId 却可能是 "Jaffas" 这类带大写的名字；
            // 按小写匹配回原始 modId 取显示名，匹配不到就直接用命名空间，避免整块内容被漏掉。
            String modId = modIdByLower.get(domain.toLowerCase(Locale.ROOT));
            namespaces.add(new NsEntry(domain, modId == null ? domain : Services.PLATFORM.modName(modId)));
        }
        if (contentNamespaces.contains("minecraft")) {
            namespaces.add(0, new NsEntry("minecraft", "Minecraft"));
        }
        if (selected.isEmpty() && !namespaces.isEmpty()) {
            selected.add(namespaces.get(0).id);
        }

        // 自适应：屏幕 70% 宽 / 80% 高，并保证最小可用尺寸
        // 不能超过屏幕可用区域（GUI 缩放 4 时可用宽度只有 ~317 单位），
        // 做法是在屏幕范围内取 92% 宽 / 94% 高，再按需要保留边距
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

        nsSearch = addRenderableWidget(new EditBox(font, listX, contentTop + 13, listW, 16,
                Component.literal("搜索命名空间")));
        nsSearch.setMaxLength(64);
        nsSearch.setResponder(text -> {
            scroll = 0;
            refreshNamespaces();
        });
        refreshNamespaces();

        itemRenderMode = ItemRenderMode.byId(ExporterConfig.get().itemRenderMode);
        entityRenderMode = EntityRenderMode.byId(ExporterConfig.get().entityRenderMode);
        voidQuality = ExporterConfig.get().voidCaptureQuality;

        // 右侧选项按可用高度压缩：大 GUI 缩放下固定 20px 行高会和底部状态/操作区重叠。
        // 亮度滑条固定 22px，其余 8 行按剩余空间取 12~20px。
        // 右侧选项按可用高度压缩：大 GUI 缩放下固定 20px 行高会和底部状态/操作区重叠。
        // 亮度滑条固定 22px，其余 9 行（含配方导出）按剩余空间取 10~20px。
        int rowGap = height >= 340 ? 5 : 2;
        int sliderH = 22;
        int labelH = 10;
        int rowTop = contentTop + 13;
        int rowAvail = statusY - 6 - rowTop;
        int rowH = Math.max(10, Math.min(20,
                (rowAvail - sliderH - labelH - 9 * rowGap) / 8));
        tooSmall = rowAvail < 9 * 10 + 9 * 2 + sliderH + labelH;
        if (!tooSmall) {
            int y = rowTop;
            modeButton = addRenderableWidget(new WoodButton(rightX, y, rightW, rowH, modeLabel(), () -> {
                mode = switch (mode) {
                    case FULL -> ExportMode.JSON_ONLY;
                    case JSON_ONLY -> ExportMode.ICONS_ONLY;
                    default -> ExportMode.FULL;
                };
                modeButton.setMessage(modeLabel());
            }));
            y += rowH + rowGap;

            // 配方导出：依赖配套 JEI，缺失时不显示
            if (io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi.available()) {
                final Set<String> sel = selected;
                addRenderableWidget(new WoodButton(rightX, y, rightW, rowH,
                        Component.literal("导出配方"), () -> {
                    String ns = sel.isEmpty() ? null : sel.iterator().next();
                    if (ns == null) {
                        return;
                    }
                    // 先问一句"是否依赖其它模组"，勾选的模组会放行命名空间过滤
                    java.util.List<String[]> mods = new java.util.ArrayList<>();
                    for (NsEntry entry : filteredNamespaces) {
                        mods.add(new String[]{entry.id(), entry.name()});
                    }
                    Minecraft.getInstance().setScreen(
                            new LinkedModScreen(this, ns, mods));
                }));
                y += rowH + rowGap;
            }

            int half = (rightW - 8) / 2;
            itemsButton = addRenderableWidget(new WoodButton(rightX, y, half, rowH,
                    Component.literal("物品 / 方块"), () -> {
                items = !items;
                itemsButton.setChecked(items);
            }).withCheckBox(items));
            entitiesButton = addRenderableWidget(new WoodButton(rightX + rightW - half, y, half, rowH,
                    Component.literal("实体"), () -> {
                entities = !entities;
                entitiesButton.setChecked(entities);
            }).withCheckBox(entities));
            y += rowH + rowGap;

            effectsButton = addRenderableWidget(new WoodButton(rightX, y, half, rowH,
                    Component.literal("效果"), () -> {
                effects = !effects;
                effectsButton.setChecked(effects);
            }).withCheckBox(effects));
            fluidsButton = addRenderableWidget(new WoodButton(rightX + rightW - half, y, half, rowH,
                    Component.literal("流体"), () -> {
                fluids = !fluids;
                fluidsButton.setChecked(fluids);
            }).withCheckBox(fluids));
            y += rowH + rowGap;

            size32Button = addRenderableWidget(new WoodButton(rightX, y, half, rowH,
                    Component.literal("32×32"), () -> {
                size32 = !size32;
                size32Button.setChecked(size32);
            }).withCheckBox(size32));
            size128Button = addRenderableWidget(new WoodButton(rightX + rightW - half, y, half, rowH,
                    Component.literal("128×128"), () -> {
                size128 = !size128;
                size128Button.setChecked(size128);
            }).withCheckBox(size128));
            y += rowH + rowGap;

            addRenderableWidget(new WoodButton(rightX, y, half, rowH,
                    Component.literal("导出单个图标…"), () ->
                    Minecraft.getInstance().setScreen(new TargetPickerScreen(this, pickerRequest()))));
            animatedButton = addRenderableWidget(new WoodButton(rightX + rightW - half, y, half, rowH,
                    Component.literal("动图导出"), () -> {
                animated = !animated;
                ExporterConfig.get().animatedIcons = animated;
                ExporterConfig.save();
                animatedButton.setChecked(animated);
            }).withCheckBox(animated));
            y += rowH + rowGap;

            int resetW = 40;
            brightnessSlider = addRenderableWidget(new WoodSlider(rightX, y, rightW - resetW - 4,
                    Component.literal("图标亮度"), 0.5F, 3.0F, ExporterConfig.get().iconBrightness,
                    v -> String.format(Locale.ROOT, "%.2f×", v),
                    v -> ExporterConfig.get().iconBrightness = v));
            addRenderableWidget(new WoodButton(rightX + rightW - resetW, y + (sliderH - rowH) / 2,
                    resetW, rowH, Component.literal("默认"), () -> {
                ExporterConfig.get().iconBrightness = 1.0F;
                brightnessSlider.setValueSilently(1.0F);
                ExporterConfig.save();
            }));
            y += sliderH + rowGap;

            // 物品渲染方式：二选一（单选），组名写进按钮，省掉单独的分组标题行
            vanillaItemButton = addRenderableWidget(new WoodButton(rightX, y, half, rowH,
                    Component.literal("物品：" + ItemRenderMode.VANILLA.label),
                    () -> setItemRenderMode(ItemRenderMode.VANILLA))
                    .withCheckBox(itemRenderMode == ItemRenderMode.VANILLA));
            offscreenItemButton = addRenderableWidget(new WoodButton(rightX + rightW - half, y, half, rowH,
                    Component.literal("物品：" + ItemRenderMode.OFFSCREEN.label),
                    () -> setItemRenderMode(ItemRenderMode.OFFSCREEN))
                    .withCheckBox(itemRenderMode == ItemRenderMode.OFFSCREEN));
            y += rowH + rowGap;

            // 实体渲染方式：二选一（单选）
            captureButton = addRenderableWidget(new WoodButton(rightX, y, half, rowH,
                    Component.literal("实体：" + EntityRenderMode.CAPTURE.label),
                    () -> setEntityRenderMode(EntityRenderMode.CAPTURE))
                    .withCheckBox(entityRenderMode == EntityRenderMode.CAPTURE));
            offscreenButton = addRenderableWidget(new WoodButton(rightX + rightW - half, y, half, rowH,
                    Component.literal("实体：" + EntityRenderMode.OFFSCREEN.label),
                    () -> setEntityRenderMode(EntityRenderMode.OFFSCREEN))
                    .withCheckBox(entityRenderMode == EntityRenderMode.OFFSCREEN));
            y += rowH + rowGap;

            // 虚空拍照位置：速度优先=固定位置（原行为），质量优先=每次换槽位
            voidLabelY = y;
            y += labelH;
            speedX = rightX;
            speedY = y;
            speedW = half;
            speedH = rowH;
            qualityX = rightX + rightW - half;
            qualityY = y;
            qualityW = half;
            qualityH = rowH;
            speedButton = addRenderableWidget(new WoodButton(speedX, speedY, speedW, speedH,
                    Component.literal("速度优先"), () -> setVoidQuality(false))
                    .withCheckBox(!voidQuality));
            qualityButton = addRenderableWidget(new WoodButton(qualityX, qualityY, qualityW, qualityH,
                    Component.literal("质量优先"), () -> setVoidQuality(true))
                    .withCheckBox(voidQuality));
        }

        int gap = 8;
        int closeW = 72;
        int openW = 92;
        int cancelW = 80;
        int startW = Math.max(90, contentRight - contentLeft - closeW - openW - cancelW - gap * 3);
        startButton = addRenderableWidget(new WoodButton(contentLeft, actionY, startW, 20,
                Component.literal("开始导出"), this::start));
        addRenderableWidget(new WoodButton(contentLeft + startW + gap, actionY, cancelW, 20,
                Component.literal("中断导出"), this::cancelExport));
        addRenderableWidget(new WoodButton(contentLeft + startW + gap + cancelW + gap, actionY, openW, 20,
                Component.literal("打开目录"), this::openOutput));
        addRenderableWidget(new WoodButton(contentRight - closeW, actionY, closeW, 20,
                Component.literal("关闭"), this::onClose));
    }

    /** 切换物品渲染方式（互斥单选），并立刻写入配置。 */
    private void setItemRenderMode(ItemRenderMode mode) {
        itemRenderMode = mode;
        ExporterConfig.get().itemRenderMode = mode.id;
        ExporterConfig.save();
        if (vanillaItemButton != null) {
            vanillaItemButton.setChecked(mode == ItemRenderMode.VANILLA);
        }
        if (offscreenItemButton != null) {
            offscreenItemButton.setChecked(mode == ItemRenderMode.OFFSCREEN);
        }
    }

    /** 切换实体渲染方式（互斥单选），并立刻写入配置。 */
    private void setEntityRenderMode(EntityRenderMode mode) {
        entityRenderMode = mode;
        ExporterConfig.get().entityRenderMode = mode.id;
        ExporterConfig.save();
        if (captureButton != null) {
            captureButton.setChecked(mode == EntityRenderMode.CAPTURE);
        }
        if (offscreenButton != null) {
            offscreenButton.setChecked(mode == EntityRenderMode.OFFSCREEN);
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
        if (!ExportService.get().isRunning()) {
            message = "当前没有进行中的导出";
            return;
        }
        ExportService.get().cancel();
        message = "正在中断导出…";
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
            Util.getPlatform().openUri(path.toUri().toString());
        } catch (Throwable e) {
            message = "无法打开目录：" + e.getMessage();
        }
    }

    private Component modeLabel() {
        return Component.literal("模式：" + mode.label);
    }

    private Set<String> contentNamespaces() {
        Set<String> out = new HashSet<>();
        BuiltInRegistries.ITEM.keySet().forEach(id -> out.add(id.getNamespace()));
        BuiltInRegistries.MOB_EFFECT.keySet().forEach(id -> out.add(id.getNamespace()));
        BuiltInRegistries.ENTITY_TYPE.keySet().forEach(id -> out.add(id.getNamespace()));
        BuiltInRegistries.FLUID.keySet().forEach(id -> out.add(id.getNamespace()));
        return out;
    }

    /** 加载器自己用的命名空间不展示；minecraft 由 init 单独放到列表首位。 */
    private static boolean isHiddenNamespace(String id) {
        return "minecraft".equals(id) || "java".equals(id) || "forge".equals(id)
                || "fml".equals(id) || "mcp".equals(id) || id.startsWith("fabric");
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // 不使用原版模糊/泥土背景：纯色底更稳，也避免世界画面透上来降低可读性。
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, width, height, MeowArchiveStyle.SCREEN_BG);
        MeowArchiveStyle.panel(graphics, panelX, panelY, panelW, panelH);

        Font font = this.font;
        MeowArchiveStyle.centered(graphics, font, title.getString(), width / 2, panelY + 9, MeowArchiveStyle.HEADER_COLOR);
        MeowArchiveStyle.separator(graphics, panelX + 10, panelX + panelW - 10, panelY + 25);

        // 分区标题
        graphics.drawString(font, "命名空间", listX, contentTop, MeowArchiveStyle.HEADER_COLOR, false);
        String count = "已选 " + selected.size() + " · 显示 " + filteredNamespaces.size() + "/" + namespaces.size();
        graphics.drawString(font, count, listX + listW - font.width(count), contentTop,
                MeowArchiveStyle.SUBTEXT_COLOR, false);
        graphics.drawString(font, "导出选项", rightX, contentTop, MeowArchiveStyle.HEADER_COLOR, false);

        renderList(graphics, mouseX, mouseY);
        renderStatus(graphics);

        if (tooSmall) {
            String tip = "界面高度不足，请降低 GUI 缩放";
            graphics.drawString(font, MeowArchiveStyle.clamp(font, tip, rightW),
                    rightX, contentTop + 13, MeowArchiveStyle.DANGER, false);
        } else {
            graphics.drawString(font,
                    MeowArchiveStyle.clamp(font, "虚空拍照（仅实体）", rightW),
                    rightX, voidLabelY, MeowArchiveStyle.SUBTEXT_COLOR, false);
        }

        super.render(graphics, mouseX, mouseY, partialTick);

        // 悬停说明：两个选项只影响实体的虚空拍照，不进画面污染
        Component voidTip = voidTip(mouseX, mouseY);
        if (voidTip != null) {
            graphics.renderTooltip(font, voidTip, mouseX, mouseY);
        }
    }

    /** 虚空拍照选项的悬停提示。 */
    private Component voidTip(int mouseX, int mouseY) {
        if (tooSmall) {
            return null;
        }
        if (MeowArchiveStyle.inRect(speedX, speedY, speedW, speedH, mouseX, mouseY)) {
            return Component.literal("仅影响实体虚空拍照：固定位置，速度更快");
        }
        if (MeowArchiveStyle.inRect(qualityX, qualityY, qualityW, qualityH, mouseX, mouseY)) {
            return Component.literal("仅影响实体虚空拍照：每次换位置，减少残留影响");
        }
        return null;
    }

    private void renderList(GuiGraphics graphics, int mouseX, int mouseY) {
        Font font = this.font;
        graphics.fill(listX, listY, listX + listW, listY + listH, MeowArchiveStyle.LIST_BG);
        graphics.renderOutline(listX, listY, listW, listH, 0x558B5A2B);

        if (filteredNamespaces.isEmpty()) {
            graphics.drawString(font, namespaces.isEmpty() ? "没有可导出的命名空间" : "没有匹配的命名空间",
                    listX + 8, listY + 8, MeowArchiveStyle.SUBTEXT_COLOR, false);
            return;
        }

        graphics.enableScissor(listX, listY, listX + listW, listY + listH);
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
                graphics.fill(listX, rowY, listX + listW, rowY + ROW_H - 1, MeowArchiveStyle.ROW_SELECTED);
            } else if (hover) {
                graphics.fill(listX, rowY, listX + listW, rowY + ROW_H - 1, MeowArchiveStyle.ROW_HOVER);
            }
            MeowArchiveStyle.checkBox(graphics, listX + 6, rowY + 7, on);
            int textLeft = listX + 6 + MeowArchiveStyle.checkSize() + 6;
            int textW = listX + listW - 6 - textLeft;
            graphics.drawString(font, MeowArchiveStyle.clamp(font, entry.name, textW), textLeft, rowY + 3,
                    on ? MeowArchiveStyle.ACCENT : MeowArchiveStyle.TEXT_COLOR, false);
            graphics.drawString(font, MeowArchiveStyle.clamp(font, entry.id, textW), textLeft, rowY + 13,
                    MeowArchiveStyle.SUBTEXT_COLOR, false);
        }
        graphics.disableScissor();

        int contentH = filteredNamespaces.size() * ROW_H;
        if (contentH > listH) {
            int trackH = listH - 4;
            int thumbH = Math.max(16, trackH * listH / contentH);
            int maxScroll = contentH - listH;
            int progress = Math.min(trackH - thumbH,
                    (int) ((long) scroll * (trackH - thumbH) / Math.max(1, maxScroll)));
            int barX = listX + listW - 7;
            // 轨道 + 加粗滑块（原来 2px 半透明，小窗口下几乎看不见）
            graphics.fill(barX, listY + 2, barX + 5, listY + 2 + trackH, 0x40000000);
            graphics.fill(barX, listY + 2 + progress, barX + 5, listY + 2 + progress + thumbH, 0xCCFFFFFF);
        }
    }

    private void renderStatus(GuiGraphics graphics) {
        Font font = this.font;
        ExportService service = ExportService.get();
        if (service.isRunning()) {
            String label = MeowArchiveStyle.clamp(font, "导出中：" + service.currentLabel(),
                    contentRight - contentLeft);
            graphics.drawString(font, label, contentLeft, statusY, MeowArchiveStyle.ACCENT, false);
            int barW = contentRight - contentLeft;
            graphics.fill(contentLeft, statusY + 11, contentLeft + barW, statusY + 17, 0x66000000);
            int filled = (int) (barW * service.progressFraction());
            graphics.fill(contentLeft, statusY + 11, contentLeft + filled, statusY + 17, 0xFFD0A060);
            String detail = service.done() + " / " + service.total()
                    + "  " + String.format("%.2f%%", service.progressFraction() * 100.0);
            String phase = io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeBatchExport
                    .phaseLabel();
            if (!phase.isEmpty()) {
                detail += "  · " + phase;
            }
            List<String> log = service.recentLog();
            if (!log.isEmpty()) {
                detail += " · " + log.get(log.size() - 1);
            }
            graphics.drawString(font, MeowArchiveStyle.clamp(font, detail, contentRight - contentLeft),
                    contentLeft, statusY + 20, MeowArchiveStyle.SUBTEXT_COLOR, false);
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
        graphics.drawString(font, MeowArchiveStyle.clamp(font, line, contentRight - contentLeft),
                contentLeft, statusY, color, false);
        graphics.drawString(font,
                MeowArchiveStyle.clamp(font, "输出：" + ExporterConfig.get().outputPath(),
                        contentRight - contentLeft),
                contentLeft, statusY + 11, MeowArchiveStyle.SUBTEXT_COLOR, false);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (MeowArchiveStyle.inRect(listX, listY, listW, listH, mouseX, mouseY)) {
            int row = (int) ((mouseY - listY) / ROW_H);
            int idx = scroll + row;
            if (idx < filteredNamespaces.size()) {
                String id = filteredNamespaces.get(idx).id;
                if (!selected.remove(id)) {
                    selected.add(id);
                }
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (filteredNamespaces.size() > visibleRows
                && MeowArchiveStyle.inRect(listX, listY, listW, listH, mouseX, mouseY)) {
            scroll = Math.max(0, Math.min(filteredNamespaces.size() - visibleRows,
                    scroll - (int) Math.signum(scrollY)));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        // 亮度滑条只在拖动时更新内存值，关闭界面时统一落盘。
        ExporterConfig.save();
        super.onClose();
    }

    private void refreshNamespaces() {
        String query = nsSearch == null ? "" : nsSearch.getValue().trim().toLowerCase(Locale.ROOT);
        filteredNamespaces.clear();
        for (NsEntry entry : namespaces) {
            if (query.isEmpty()
                    || entry.id.toLowerCase(Locale.ROOT).contains(query)
                    || entry.name.toLowerCase(Locale.ROOT).contains(query)) {
                filteredNamespaces.add(entry);
            }
        }
    }

    private record NsEntry(String id, String name) {
    }
}
