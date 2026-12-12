package io.github.zgxhzhr.meowarchive.exporter.gui;

import com.mojang.blaze3d.vertex.PoseStack;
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
    private EntityRenderMode entityRenderMode = EntityRenderMode.VOID;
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
    private WoodSlider brightnessSlider;
    private WoodButton captureButton;
    private WoodButton offscreenButton;
    private WoodButton speedButton;
    private WoodButton qualityButton;
    private boolean voidQuality;
    private WoodButton vanillaItemButton;
    private WoodButton offscreenItemButton;
    private WoodButton startButton;
    private int hintY;
    private int itemModeLabelY;
    private int entityModeLabelY;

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

        // 自适应：不能超过屏幕可用区域（GUI 缩放 4 时可用宽度只有 ~317 单位），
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
                new TextComponent("搜索命名空间")));
        nsSearch.setMaxLength(64);
        nsSearch.setResponder(text -> {
            scroll = 0;
            refreshNamespaces();
        });
        refreshNamespaces();

        int y = contentTop + 13;
        modeButton = addRenderableWidget(new WoodButton(rightX, y, rightW, 20, modeLabel(), () -> {
            mode = switch (mode) {
                case FULL -> ExportMode.JSON_ONLY;
                case JSON_ONLY -> ExportMode.ICONS_ONLY;
                default -> ExportMode.FULL;
            };
            modeButton.setMessage(modeLabel());
        }));

        int half = (rightW - 8) / 2;
        itemsButton = addRenderableWidget(new WoodButton(rightX, y + 25, half, 20,
                new TextComponent("物品 / 方块"), () -> {
            items = !items;
            itemsButton.setChecked(items);
        }).withCheckBox(items));
        entitiesButton = addRenderableWidget(new WoodButton(rightX + rightW - half, y + 25, half, 20,
                new TextComponent("实体"), () -> {
            entities = !entities;
            entitiesButton.setChecked(entities);
        }).withCheckBox(entities));
        effectsButton = addRenderableWidget(new WoodButton(rightX, y + 50, half, 20,
                new TextComponent("效果"), () -> {
            effects = !effects;
            effectsButton.setChecked(effects);
        }).withCheckBox(effects));
        fluidsButton = addRenderableWidget(new WoodButton(rightX + rightW - half, y + 50, half, 20,
                new TextComponent("流体"), () -> {
            fluids = !fluids;
            fluidsButton.setChecked(fluids);
        }).withCheckBox(fluids));

        size32Button = addRenderableWidget(new WoodButton(rightX, y + 75, half, 20,
                new TextComponent("32×32"), () -> {
            size32 = !size32;
            size32Button.setChecked(size32);
        }).withCheckBox(size32));
        size128Button = addRenderableWidget(new WoodButton(rightX + rightW - half, y + 75, half, 20,
                new TextComponent("128×128"), () -> {
            size128 = !size128;
            size128Button.setChecked(size128);
        }).withCheckBox(size128));

        addRenderableWidget(new WoodButton(rightX, y + 100, half, 20,
                new TextComponent("单个图标…"), () ->
                Minecraft.getInstance().setScreen(new TargetPickerScreen(this, pickerRequest()))));
        animatedButton = addRenderableWidget(new WoodButton(rightX + rightW - half, y + 100, half, 20,
                new TextComponent("动图导出"), () -> {
            animated = !animated;
            ExporterConfig.get().animatedIcons = animated;
            ExporterConfig.save();
            animatedButton.setChecked(animated);
        }).withCheckBox(animated));

        int resetW = 40;
        brightnessSlider = addRenderableWidget(new WoodSlider(rightX, y + 125, rightW - resetW - 4,
                new TextComponent("图标亮度"), 0.5F, 3.0F, ExporterConfig.get().iconBrightness,
                v -> String.format(Locale.ROOT, "%.2f×", v),
                v -> ExporterConfig.get().iconBrightness = v));
        addRenderableWidget(new WoodButton(rightX + rightW - resetW, y + 125, resetW, 20,
                new TextComponent("默认"), () -> {
            ExporterConfig.get().iconBrightness = 1.0F;
            brightnessSlider.setValueSilently(1.0F);
            ExporterConfig.save();
        }));

        // 物品渲染方式：二选一（单选），组标题画在按钮上方
        itemRenderMode = ItemRenderMode.byId(ExporterConfig.get().itemRenderMode);
        itemModeLabelY = y + 149;
        int itemModeY = y + 159;
        vanillaItemButton = addRenderableWidget(new WoodButton(rightX, itemModeY, half, 20,
                new TextComponent(ItemRenderMode.VANILLA.label),
                () -> setItemRenderMode(ItemRenderMode.VANILLA))
                .withCheckBox(itemRenderMode == ItemRenderMode.VANILLA));
        offscreenItemButton = addRenderableWidget(new WoodButton(rightX + rightW - half, itemModeY, half, 20,
                new TextComponent(ItemRenderMode.OFFSCREEN.label),
                () -> setItemRenderMode(ItemRenderMode.OFFSCREEN))
                .withCheckBox(itemRenderMode == ItemRenderMode.OFFSCREEN));

        // 实体渲染方式：二选一（单选），组标题画在按钮上方
        entityRenderMode = EntityRenderMode.byId(ExporterConfig.get().entityRenderMode);
        entityModeLabelY = y + 183;
        int modeY = y + 193;
        captureButton = addRenderableWidget(new WoodButton(rightX, modeY, half, 20,
                new TextComponent(EntityRenderMode.VOID.label),
                () -> setEntityRenderMode(EntityRenderMode.VOID))
                .withCheckBox(entityRenderMode == EntityRenderMode.VOID));
        offscreenButton = addRenderableWidget(new WoodButton(rightX + rightW - half, modeY, half, 20,
                new TextComponent(EntityRenderMode.OFFSCREEN.label),
                () -> setEntityRenderMode(EntityRenderMode.OFFSCREEN))
                .withCheckBox(entityRenderMode == EntityRenderMode.OFFSCREEN));
        hintY = modeY + 23;
        voidQuality = ExporterConfig.get().voidCaptureQuality;
        speedButton = addRenderableWidget(new WoodButton(rightX, hintY, half, 20,
                new TextComponent("速度优先"), () -> setVoidQuality(false))
                .withCheckBox(!voidQuality));
        qualityButton = addRenderableWidget(new WoodButton(rightX + rightW - half, hintY, half, 20,
                new TextComponent("质量优先"), () -> setVoidQuality(true))
                .withCheckBox(voidQuality));

        // 配方导出：依赖 fork 过的助手模组，缺失时不显示；独立一行放在虚空拍照选项下方
        if (io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi.available()) {
            final Set<String> sel = selected;
            addRenderableWidget(new WoodButton(rightX, hintY + 25, rightW, 20,
                    new TextComponent("导出配方"), () -> {
                String ns = sel.isEmpty() ? null : sel.iterator().next();
                if (ns == null) {
                    return;
                }
                // 先问一句"是否依赖其它模组"，勾选的模组会放行命名空间过滤
                java.util.List<String[]> mods = new java.util.ArrayList<>();
                for (NsEntry entry : filteredNamespaces) {
                    mods.add(new String[]{entry.id(), entry.name()});
                }
                Minecraft.getInstance().setScreen(new LinkedModScreen(this, ns, mods));
            }));
        }

        int gap = 8;
        int closeW = 72;
        int openW = 92;
        int cancelW = 80;
        int startW = Math.max(90, contentRight - contentLeft - closeW - openW - cancelW - gap * 3);
        startButton = addRenderableWidget(new WoodButton(contentLeft, actionY, startW, 20,
                new TextComponent("开始导出"), this::start));
        addRenderableWidget(new WoodButton(contentLeft + startW + gap, actionY, cancelW, 20,
                new TextComponent("中断导出"), this::cancelExport));
        addRenderableWidget(new WoodButton(contentLeft + startW + gap + cancelW + gap, actionY, openW, 20,
                new TextComponent("打开目录"), this::openOutput));
        addRenderableWidget(new WoodButton(contentRight - closeW, actionY, closeW, 20,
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
            captureButton.setChecked(mode == EntityRenderMode.VOID);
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

    private static boolean isHiddenNamespace(String id) {
        return "minecraft".equals(id) || "java".equals(id) || "forge".equals(id)
                || "fml".equals(id) || "mcp".equals(id) || id.startsWith("fabric");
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
    public void renderBackground(PoseStack pose) {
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

        // 渲染方式的分组标题：物品、实体各自一组，效果不理想时可以切换
        font.draw(pose, MeowArchiveStyle.clamp(font, "物品", rightW), rightX, itemModeLabelY,
                MeowArchiveStyle.SUBTEXT_COLOR);
        font.draw(pose, MeowArchiveStyle.clamp(font, "实体", rightW), rightX, entityModeLabelY,
                MeowArchiveStyle.SUBTEXT_COLOR);

        super.render(pose, mouseX, mouseY, partialTick);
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
            int filled = (int) (barW * service.progressFraction());
            MeowArchiveStyle.fill(pose, contentLeft, statusY + 11, contentLeft + filled, statusY + 17, 0xFFD0A060);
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
