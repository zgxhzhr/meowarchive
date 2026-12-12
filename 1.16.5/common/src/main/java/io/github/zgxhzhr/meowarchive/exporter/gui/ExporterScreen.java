package io.github.zgxhzhr.meowarchive.exporter.gui;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.EntityRenderMode;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportMode;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportRequest;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportService;
import io.github.zgxhzhr.meowarchive.exporter.core.ItemRenderMode;
import io.github.zgxhzhr.meowarchive.exporter.core.Target;
import io.github.zgxhzhr.meowarchive.exporter.platform.Services;
import io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.Registry;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.TextComponent;
import net.minecraft.network.chat.TranslatableComponent;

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
    private static final float MIN_BRIGHTNESS = 0.5F;
    private static final float MAX_BRIGHTNESS = 3.0F;
    private static final float DEFAULT_BRIGHTNESS = 1.0F;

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
    private WoodButton speedButton;
    private WoodButton qualityButton;
    private boolean voidQuality;
    private WoodButton vanillaItemButton;
    private WoodButton offscreenItemButton;
    private WoodButton startButton;
    private int itemModeLabelY;
    private int entityModeLabelY;
    /** 右侧选项纵向空间不足时置 true：不建控件，只画提示。 */
    private boolean tooSmall;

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
    private int brightX;
    private int brightY;
    private int brightW;
    private boolean brightnessDragging;

    public ExporterScreen() {
        super(new TranslatableComponent("screen.meowarchive.exporter"));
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
            // 1.16.5 的注册域被 ResourceLocation 强制小写，modId 却可能是 "Jaffas" 这类带大写的名字；
            // 按小写匹配回原始 modId 取显示名，匹配不到就直接用域名，避免整块内容被漏掉。
            String modId = modIdByLower.get(domain.toLowerCase(Locale.ROOT));
            namespaces.add(new NsEntry(domain, modId == null ? domain : Services.PLATFORM.modName(modId)));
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

        nsSearch = addButton(new EditBox(font, listX, contentTop + 13, listW, 16,
                new TextComponent("搜索命名空间")));
        nsSearch.setMaxLength(64);
        nsSearch.setResponder(text -> {
            scroll = 0;
            refreshNamespaces();
        });
        refreshNamespaces();

        // 右侧选项按可用高度压缩：大 GUI 缩放下固定 20px 行高会和底部状态/操作区重叠。
        // 亮度滑条固定 22px、两条分组标题各 10px，其余 8 行（有配方导出时多一行）按剩余空间取 10~20px。
        itemRenderMode = ItemRenderMode.byId(ExporterConfig.get().itemRenderMode);
        entityRenderMode = EntityRenderMode.byId(ExporterConfig.get().entityRenderMode);
        voidQuality = ExporterConfig.get().voidCaptureQuality;
        int recipeRow = RecipeExportApi.available() ? 1 : 0;
        int rows = 8 + recipeRow;
        int labels = 2;
        int rowGap = height >= 340 ? 5 : 2;
        int sliderH = 22;
        int labelH = 10;
        int rowTop = contentTop + 13;
        int rowAvail = statusY - 6 - rowTop;
        int fixed = sliderH + labels * labelH + (rows + labels) * rowGap;
        int rowH = Math.max(10, Math.min(20, (rowAvail - fixed) / rows));
        tooSmall = rowAvail < rows * 10 + fixed;
        int half = (rightW - 8) / 2;
        if (!tooSmall) {
            int y = rowTop;
            modeButton = addButton(new WoodButton(rightX, y, rightW, rowH, modeLabel(), () -> {
                switch (mode) {
                    case FULL:
                        mode = ExportMode.JSON_ONLY;
                        break;
                    case JSON_ONLY:
                        mode = ExportMode.ICONS_ONLY;
                        break;
                    default:
                        mode = ExportMode.FULL;
                        break;
                }
                modeButton.setMessage(modeLabel());
            }));
            y += rowH + rowGap;

            // 配方导出：提供方未注册（Fabric 端或未进世界）时不显示入口
            if (recipeRow == 1) {
                addButton(new WoodButton(rightX, y, rightW, rowH, new TextComponent("导出配方"),
                        this::exportRecipes));
                y += rowH + rowGap;
            }

            itemsButton = addButton(new WoodButton(rightX, y, half, rowH,
                    new TextComponent("物品 / 方块"), () -> {
                items = !items;
                itemsButton.setChecked(items);
            }).withCheckBox(items));
            entitiesButton = addButton(new WoodButton(rightX + rightW - half, y, half, rowH,
                    new TextComponent("实体"), () -> {
                entities = !entities;
                entitiesButton.setChecked(entities);
            }).withCheckBox(entities));
            y += rowH + rowGap;

            effectsButton = addButton(new WoodButton(rightX, y, half, rowH,
                    new TextComponent("效果"), () -> {
                effects = !effects;
                effectsButton.setChecked(effects);
            }).withCheckBox(effects));
            fluidsButton = addButton(new WoodButton(rightX + rightW - half, y, half, rowH,
                    new TextComponent("流体"), () -> {
                fluids = !fluids;
                fluidsButton.setChecked(fluids);
            }).withCheckBox(fluids));
            y += rowH + rowGap;

            size32Button = addButton(new WoodButton(rightX, y, half, rowH,
                    new TextComponent("32×32"), () -> {
                size32 = !size32;
                size32Button.setChecked(size32);
            }).withCheckBox(size32));
            size128Button = addButton(new WoodButton(rightX + rightW - half, y, half, rowH,
                    new TextComponent("128×128"), () -> {
                size128 = !size128;
                size128Button.setChecked(size128);
            }).withCheckBox(size128));
            y += rowH + rowGap;

            addButton(new WoodButton(rightX, y, half, rowH,
                    new TextComponent("单个图标…"), () ->
                    Minecraft.getInstance().setScreen(new TargetPickerScreen(this, pickerRequest()))));
            animatedButton = addButton(new WoodButton(rightX + rightW - half, y, half, rowH,
                    new TextComponent("动图导出"), () -> {
                animated = !animated;
                ExporterConfig.get().animatedIcons = animated;
                ExporterConfig.save();
                animatedButton.setChecked(animated);
            }).withCheckBox(animated));
            y += rowH + rowGap;

            int resetW = 40;
            brightX = rightX;
            brightY = y;
            brightW = rightW - resetW - 4;
            addButton(new WoodButton(rightX + rightW - resetW, y + (sliderH - rowH) / 2, resetW, rowH,
                    new TextComponent("默认"), () -> {
                ExporterConfig.get().iconBrightness = DEFAULT_BRIGHTNESS;
                ExporterConfig.save();
            }));
            y += sliderH + rowGap;

            // 物品渲染方式：二选一（单选），组标题画在按钮上方
            itemModeLabelY = y;
            y += labelH;
            vanillaItemButton = addButton(new WoodButton(rightX, y, half, rowH,
                    new TextComponent(ItemRenderMode.VANILLA.label),
                    () -> setItemRenderMode(ItemRenderMode.VANILLA))
                    .withCheckBox(itemRenderMode == ItemRenderMode.VANILLA));
            offscreenItemButton = addButton(new WoodButton(rightX + rightW - half, y, half, rowH,
                    new TextComponent(ItemRenderMode.OFFSCREEN.label),
                    () -> setItemRenderMode(ItemRenderMode.OFFSCREEN))
                    .withCheckBox(itemRenderMode == ItemRenderMode.OFFSCREEN));
            y += rowH + rowGap;

            // 实体渲染方式：二选一（单选），组标题画在按钮上方
            entityModeLabelY = y;
            y += labelH;
            captureButton = addButton(new WoodButton(rightX, y, half, rowH,
                    new TextComponent(EntityRenderMode.CAPTURE.label),
                    () -> setEntityRenderMode(EntityRenderMode.CAPTURE))
                    .withCheckBox(entityRenderMode == EntityRenderMode.CAPTURE));
            offscreenButton = addButton(new WoodButton(rightX + rightW - half, y, half, rowH,
                    new TextComponent(EntityRenderMode.OFFSCREEN.label),
                    () -> setEntityRenderMode(EntityRenderMode.OFFSCREEN))
                    .withCheckBox(entityRenderMode == EntityRenderMode.OFFSCREEN));
            y += rowH + rowGap;

            // 虚空拍照位置：速度优先=固定位置（原行为），质量优先=每次换槽位
            speedButton = addButton(new WoodButton(rightX, y, half, rowH,
                    new TextComponent("速度优先"), () -> setVoidQuality(false))
                    .withCheckBox(!voidQuality));
            qualityButton = addButton(new WoodButton(rightX + rightW - half, y, half, rowH,
                    new TextComponent("质量优先"), () -> setVoidQuality(true))
                    .withCheckBox(voidQuality));
        }

        int gap = 8;
        int closeW = 72;
        int openW = 92;
        int cancelW = 80;
        int startW = Math.max(90, contentRight - contentLeft - closeW - openW - cancelW - gap * 3);
        startButton = addButton(new WoodButton(contentLeft, actionY, startW, 20,
                new TextComponent("开始导出"), this::start));
        addButton(new WoodButton(contentLeft + startW + gap, actionY, cancelW, 20,
                new TextComponent("中断导出"), this::cancelExport));
        addButton(new WoodButton(contentLeft + startW + gap + cancelW + gap, actionY, openW, 20,
                new TextComponent("打开目录"), this::openOutput));
        addButton(new WoodButton(contentRight - closeW, actionY, closeW, 20,
                new TextComponent("关闭"), this::onClose));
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

    /** 切换虚空拍照位置策略（速度优先/质量优先），并立刻写入配置。 */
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

    /**
     * 导出配方：只针对当前选中的第一个命名空间，且要求已进入世界。
     * 本版本没有槽位几何与 GUI 底图，产物只有 {@code <ns>_recipes.json}。
     */
    private void exportRecipes() {
        if (selected.isEmpty()) {
            message = "至少选择一个命名空间";
            return;
        }
        String namespace = selected.iterator().next();
        // 环境检查（只提示不拦截）：候选取自界面能列出的命名空间，与 1.21.1 的候选口径一致
        List<String> candidates = new ArrayList<>();
        for (NsEntry entry : filteredNamespaces) {
            candidates.add(entry.id);
        }
        List<String> extra = RecipeExportApi.extraMods(namespace,
                java.util.Collections.<String>emptyList(), candidates);
        if (!extra.isEmpty()) {
            ExporterLog.LOG.warn("目标 {} 之外还装了模组，建议移除后重导出：{}", namespace, extra);
        }
        String result = RecipeExportApi.start(namespace);
        message = result == null ? "配方导出不可用：没有可用的提供方" : result;
        if (!extra.isEmpty()) {
            message += " · 提示：存在多余模组，建议移除后重导出：" + String.join(", ", extra);
        }
    }

    private static boolean isHiddenNamespace(String id) {
        return "minecraft".equals(id) || "java".equals(id) || "forge".equals(id)
                || "fml".equals(id) || "mcp".equals(id) || id.startsWith("fabric");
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
        return new TextComponent("模式：" + mode.label);
    }

    private Set<String> contentNamespaces() {
        Set<String> out = new HashSet<>();
        Registry.ITEM.keySet().forEach(id -> out.add(id.getNamespace()));
        Registry.MOB_EFFECT.keySet().forEach(id -> out.add(id.getNamespace()));
        Registry.ENTITY_TYPE.keySet().forEach(id -> out.add(id.getNamespace()));
        Registry.FLUID.keySet().forEach(id -> out.add(id.getNamespace()));
        return out;
    }

    @Override
    public void renderBackground(PoseStack pose, int vOffset) {
        // 不使用原版模糊/泥土背景：纯色底更稳，也避免世界画面透上来降低可读性。
    }

    @Override
    public void render(PoseStack pose, int mouseX, int mouseY, float partialTick) {
        MeowArchiveStyle.fill(pose, 0, 0, width, height, MeowArchiveStyle.SCREEN_BG);
        MeowArchiveStyle.panel(pose, panelX, panelY, panelW, panelH);

        Font font = this.font;
        MeowArchiveStyle.centered(pose, font, title.getString(), width / 2, panelY + 9, MeowArchiveStyle.HEADER_COLOR);
        MeowArchiveStyle.separator(pose, panelX + 10, panelX + panelW - 10, panelY + 25);

        // 分区标题
        font.draw(pose, "命名空间", listX, contentTop, MeowArchiveStyle.HEADER_COLOR);
        String count = "已选 " + selected.size() + " · 显示 " + filteredNamespaces.size() + "/" + namespaces.size();
        font.draw(pose, count, listX + listW - font.width(count), contentTop,
                MeowArchiveStyle.SUBTEXT_COLOR);
        font.draw(pose, "导出选项", rightX, contentTop, MeowArchiveStyle.HEADER_COLOR);

        renderList(pose, mouseX, mouseY);
        renderStatus(pose);

        if (tooSmall) {
            font.draw(pose, MeowArchiveStyle.clamp(font, "界面高度不足，请降低 GUI 缩放", rightW),
                    rightX, contentTop + 13, MeowArchiveStyle.DANGER);
        } else {
            renderBrightnessSlider(pose, mouseX, mouseY);

            // 渲染方式的分组标题：物品、实体各自一组，效果不理想时可以切换
            font.draw(pose, MeowArchiveStyle.clamp(font, "物品", rightW), rightX, itemModeLabelY,
                    MeowArchiveStyle.SUBTEXT_COLOR);
            font.draw(pose, MeowArchiveStyle.clamp(font, "实体", rightW), rightX, entityModeLabelY,
                    MeowArchiveStyle.SUBTEXT_COLOR);
        }

        super.render(pose, mouseX, mouseY, partialTick);
    }

    /** 图标亮度滑条：上行标签+数值，下行轨道+手柄。 */
    private void renderBrightnessSlider(PoseStack pose, int mouseX, int mouseY) {
        Font font = this.font;
        float brightness = ExporterConfig.get().iconBrightness;
        font.draw(pose, "图标亮度", brightX, brightY, MeowArchiveStyle.TEXT_COLOR);
        String value = String.format(Locale.ROOT, "%.2f×", brightness);
        font.draw(pose, value, brightX + brightW - font.width(value), brightY, MeowArchiveStyle.SUBTEXT_COLOR);

        int trackY = brightY + 12;
        int trackH = 6;
        MeowArchiveStyle.fill(pose, brightX, trackY, brightX + brightW, trackY + trackH, 0xFF1A1510);
        MeowArchiveStyle.outline(pose, brightX, trackY, brightW, trackH, 0x558B5A2B);
        float t = (brightness - MIN_BRIGHTNESS) / (MAX_BRIGHTNESS - MIN_BRIGHTNESS);
        int handleX = brightX + Math.round(t * (brightW - 1));
        MeowArchiveStyle.fill(pose, brightX, trackY, handleX + 1, trackY + trackH, MeowArchiveStyle.ACCENT);
        boolean hover = MeowArchiveStyle.inRect(brightX, brightY, brightW, 22, mouseX, mouseY);
        int handleColor = hover || brightnessDragging ? 0xFFFFE082 : MeowArchiveStyle.PANEL_BORDER;
        MeowArchiveStyle.fill(pose, handleX - 1, trackY - 1, handleX + 2, trackY + trackH + 1, handleColor);
    }

    /** 按鼠标横坐标换算亮度值，范围 [MIN_BRIGHTNESS, MAX_BRIGHTNESS]，步进到 0.01。 */
    private void applyBrightnessMouse(double mouseX) {
        double t = brightW <= 1 ? 0.0 : (mouseX - brightX) / (brightW - 1.0);
        t = Math.max(0.0, Math.min(1.0, t));
        float next = Math.round((MIN_BRIGHTNESS + (MAX_BRIGHTNESS - MIN_BRIGHTNESS) * t) * 100.0F) / 100.0F;
        ExporterConfig.get().iconBrightness = Math.max(MIN_BRIGHTNESS, Math.min(MAX_BRIGHTNESS, next));
    }

    private void renderList(PoseStack pose, int mouseX, int mouseY) {
        Font font = this.font;
        MeowArchiveStyle.fill(pose, listX, listY, listX + listW, listY + listH, MeowArchiveStyle.LIST_BG);
        MeowArchiveStyle.outline(pose, listX, listY, listW, listH, 0x558B5A2B);

        if (filteredNamespaces.isEmpty()) {
            font.draw(pose, namespaces.isEmpty() ? "没有可导出的命名空间" : "没有匹配的命名空间",
                    listX + 8, listY + 8, MeowArchiveStyle.SUBTEXT_COLOR);
            return;
        }

        MeowArchiveStyle.enableScissor(Minecraft.getInstance(), listX, listY, listW, listH);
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
                MeowArchiveStyle.fill(pose, listX, rowY, listX + listW, rowY + ROW_H - 1, MeowArchiveStyle.ROW_SELECTED);
            } else if (hover) {
                MeowArchiveStyle.fill(pose, listX, rowY, listX + listW, rowY + ROW_H - 1, MeowArchiveStyle.ROW_HOVER);
            }
            MeowArchiveStyle.checkBox(pose, listX + 6, rowY + 7, on);
            int textLeft = listX + 6 + MeowArchiveStyle.checkSize() + 6;
            int textW = listX + listW - 6 - textLeft;
            font.draw(pose, MeowArchiveStyle.clamp(font, entry.name, textW), textLeft, rowY + 3,
                    on ? MeowArchiveStyle.ACCENT : MeowArchiveStyle.TEXT_COLOR);
            font.draw(pose, MeowArchiveStyle.clamp(font, entry.id, textW), textLeft, rowY + 13,
                    MeowArchiveStyle.SUBTEXT_COLOR);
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
            MeowArchiveStyle.fill(pose, barX, listY + 2, barX + 5, listY + 2 + trackH, 0x40000000);
            MeowArchiveStyle.fill(pose, barX, listY + 2 + progress, barX + 5,
                    listY + 2 + progress + thumbH, 0xCCFFFFFF);
        }
    }

    private void renderStatus(PoseStack pose) {
        Font font = this.font;
        ExportService service = ExportService.get();
        if (service.isRunning()) {
            String label = MeowArchiveStyle.clamp(font, "导出中：" + service.currentLabel(),
                    contentRight - contentLeft);
            font.draw(pose, label, contentLeft, statusY, MeowArchiveStyle.ACCENT);
            int barW = contentRight - contentLeft;
            MeowArchiveStyle.fill(pose, contentLeft, statusY + 11, contentLeft + barW, statusY + 17, 0x66000000);
            double fraction = service.progressFraction();
            int filled = (int) Math.round(barW * fraction);
            MeowArchiveStyle.fill(pose, contentLeft, statusY + 11, contentLeft + filled, statusY + 17, 0xFFD0A060);
            String detail = service.done() + " / " + service.total()
                    + "  " + String.format(Locale.ROOT, "%.2f%%", fraction * 100.0);
            String phase = service.phaseLabel();
            if (!phase.isEmpty()) {
                detail += "  · " + phase;
            }
            List<String> log = service.recentLog();
            if (!log.isEmpty()) {
                detail += " · " + log.get(log.size() - 1);
            }
            font.draw(pose, MeowArchiveStyle.clamp(font, detail, contentRight - contentLeft),
                    contentLeft, statusY + 20, MeowArchiveStyle.SUBTEXT_COLOR);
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
        font.draw(pose, MeowArchiveStyle.clamp(font, line, contentRight - contentLeft),
                contentLeft, statusY, color);
        font.draw(pose,
                MeowArchiveStyle.clamp(font, "输出：" + ExporterConfig.get().outputPath(),
                        contentRight - contentLeft),
                contentLeft, statusY + 11, MeowArchiveStyle.SUBTEXT_COLOR);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (!tooSmall && button == 0
                && MeowArchiveStyle.inRect(brightX, brightY, brightW, 22, mouseX, mouseY)) {
            brightnessDragging = true;
            applyBrightnessMouse(mouseX);
            return true;
        }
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
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (brightnessDragging) {
            applyBrightnessMouse(mouseX);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        brightnessDragging = false;
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollY) {
        if (filteredNamespaces.size() > visibleRows
                && MeowArchiveStyle.inRect(listX, listY, listW, listH, mouseX, mouseY)) {
            scroll = Math.max(0, Math.min(filteredNamespaces.size() - visibleRows,
                    scroll - (int) Math.signum(scrollY)));
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollY);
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

    private static final class NsEntry {
        final String id;
        final String name;

        NsEntry(String id, String name) {
            this.id = id;
            this.name = name;
        }
    }
}
