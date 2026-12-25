package io.github.zgxhzhr.meowarchive.exporter.gui;

import io.github.zgxhzhr.meowarchive.exporter.client.ClientPlatform;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportMode;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportRequest;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportService;
import io.github.zgxhzhr.meowarchive.exporter.core.Target;
import io.github.zgxhzhr.meowarchive.exporter.scan.RegistryScanner;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.client.renderer.RenderHelper;
import net.minecraft.client.renderer.entity.RenderItem;
import org.lwjgl.input.Mouse;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * 单条图标导出：图标网格 + 搜索 + 类型选择 + 命名空间选择。
 *
 * <p>物品直接渲染物品图标（与原版物品栏一致），效果显示颜色块，
 * 实体取不到统一刷怪蛋，显示首字母色块。命名空间不是浮层下拉，而是在网格区域
 * 就地展开列表，避免物品图标渲染批次盖住浮层。
 */
@SideOnly(Side.CLIENT)
public final class TargetPickerScreen extends GuiScreen {
    private static final int CELL = 20;
    private static final int MAX_COLS = 12;
    private static final int PAD = 14;
    private static final int NS_ROW_H = 24;

    private final GuiScreen parent;
    private final ExportRequest template;
    private final List<Target> all = new ArrayList<>();
    private final List<Target> filtered = new ArrayList<>();
    private final List<String> namespaces = new ArrayList<>();
    private final Map<String, String> namespaceNames = new HashMap<>();
    private final Set<Target.Kind> kinds = EnumSet.allOf(Target.Kind.class);
    private GuiTextField search;
    private WoodButton nsButton;
    private WoodButton itemsButton;
    private WoodButton entitiesButton;
    private WoodButton effectsButton;
    private WoodButton fluidsButton;
    private String selectedNamespace = "";
    private boolean nsOpen;
    private int nsScroll;
    private int scroll;
    private String message = "";

    private int panelX;
    private int panelY;
    private int panelW;
    private int panelH;
    private int contentLeft;
    private int contentRight;
    private int gridX;
    private int gridY;
    private int gridW;
    private int cols;
    private int rows;
    private int actionY;
    private int nsX;
    private int nsY;
    private int nsW;

    public TargetPickerScreen(GuiScreen parent, ExportRequest template) {
        this.parent = parent;
        this.template = template;
    }

    @Override
    public void initGui() {
        this.buttonList.clear();
        all.clear();
        try {
            all.addAll(RegistryScanner.scan(template));
        } catch (Throwable e) {
            message = "扫描失败：" + e.getMessage();
        }

        panelW = Math.min(300, width - 32);
        panelH = height - 32;
        panelX = (width - panelW) / 2;
        panelY = (height - panelH) / 2;
        contentLeft = panelX + PAD;
        contentRight = panelX + panelW - PAD;
        int contentW = contentRight - contentLeft;

        namespaceNames.clear();
        for (Target target : all) {
            String ns = target.namespace();
            if (namespaceNames.containsKey(ns)) {
                continue;
            }
            ClientPlatform.NamespaceOwner owner = ClientPlatform.namespaceOwner(ns);
            namespaceNames.put(ns, owner == null ? ns : owner.name);
        }
        rebuildNamespaces();

        search = new GuiTextField(fontRendererObj, contentLeft, panelY + 33, contentW, 16);
        search.setMaxStringLength(128);
        search.setFocused(true);

        nsX = contentLeft;
        nsY = panelY + 53;
        nsW = contentW;
        nsButton = new WoodButton(1, nsX, nsY, nsW, 20, nsLabel(), () -> {
            nsOpen = !nsOpen;
            nsScroll = 0;
        });
        buttonList.add(nsButton);

        int gap = 4;
        int kindW = (contentW - gap * 3) / 4;
        int kindY = panelY + 77;
        itemsButton = new WoodButton(2, contentLeft, kindY, kindW, 20, "物品",
                () -> toggleKind(Target.Kind.ITEM)).withCheckBox(kinds.contains(Target.Kind.ITEM));
        buttonList.add(itemsButton);
        entitiesButton = new WoodButton(3, contentLeft + kindW + gap, kindY, kindW, 20, "实体",
                () -> toggleKind(Target.Kind.ENTITY)).withCheckBox(kinds.contains(Target.Kind.ENTITY));
        buttonList.add(entitiesButton);
        effectsButton = new WoodButton(4, contentLeft + (kindW + gap) * 2, kindY, kindW, 20, "效果",
                () -> toggleKind(Target.Kind.EFFECT)).withCheckBox(kinds.contains(Target.Kind.EFFECT));
        buttonList.add(effectsButton);
        fluidsButton = new WoodButton(6, contentLeft + (kindW + gap) * 3, kindY, kindW, 20, "流体",
                () -> toggleKind(Target.Kind.FLUID)).withCheckBox(kinds.contains(Target.Kind.FLUID));
        buttonList.add(fluidsButton);

        actionY = panelY + panelH - PAD - 20;
        gridY = panelY + 102;
        cols = Math.max(1, Math.min(MAX_COLS, Math.max(CELL, contentW) / CELL));
        gridW = cols * CELL;
        gridX = panelX + (panelW - gridW) / 2;
        rows = Math.max(2, (actionY - 16 - gridY) / CELL);

        buttonList.add(new WoodButton(5, contentRight - 80, actionY, 80, 20, "返回",
                () -> mc.displayGuiScreen(parent)));
        refresh();
    }

    private void toggleKind(Target.Kind kind) {
        if (kinds.contains(kind)) {
            if (kinds.size() == 1) {
                return;
            }
            kinds.remove(kind);
        } else {
            kinds.add(kind);
        }
        itemsButton.setChecked(kinds.contains(Target.Kind.ITEM));
        entitiesButton.setChecked(kinds.contains(Target.Kind.ENTITY));
        effectsButton.setChecked(kinds.contains(Target.Kind.EFFECT));
        fluidsButton.setChecked(kinds.contains(Target.Kind.FLUID));
        nsOpen = false;
        rebuildNamespaces();
        scroll = 0;
        refresh();
    }

    private void rebuildNamespaces() {
        Set<String> set = new TreeSet<>();
        for (Target target : all) {
            if (kinds.contains(target.kind)) {
                set.add(target.namespace());
            }
        }
        namespaces.clear();
        namespaces.addAll(set);
        if (!selectedNamespace.isEmpty() && !namespaces.contains(selectedNamespace)) {
            selectedNamespace = "";
            if (nsButton != null) {
                nsButton.setMessage(nsLabel());
            }
        }
    }

    private void refresh() {
        String query = search == null ? "" : search.getText().trim().toLowerCase(Locale.ROOT);
        filtered.clear();
        for (Target target : all) {
            if (!kinds.contains(target.kind)) {
                continue;
            }
            if (!selectedNamespace.isEmpty() && !selectedNamespace.equals(target.namespace())) {
                continue;
            }
            String hay = (target.nameZh + " " + target.nameEn + " " + target.id)
                    .toLowerCase(Locale.ROOT);
            if (query.isEmpty() || hay.contains(query)) {
                filtered.add(target);
            }
        }
        int maxScroll = Math.max(0, (filtered.size() + cols - 1) / cols - rows);
        scroll = Math.min(scroll, maxScroll);
    }

    private String nsLabel() {
        return "命名空间：" + (selectedNamespace.isEmpty() ? "全部" : selectedNamespace);
    }

    private int nsOptionCount() {
        return namespaces.size() + 1;
    }

    private int nsListRows() {
        return Math.max(1, rows * CELL / NS_ROW_H);
    }

    private void pick(Target target) {
        ExportRequest request = new ExportRequest(ExportMode.SINGLE_ICON);
        request.namespaces.addAll(template.namespaces);
        request.kinds.addAll(template.kinds);
        request.sizes.addAll(template.sizes);
        request.entityRenderMode = template.entityRenderMode;
        request.itemRenderMode = template.itemRenderMode;
        request.singleTarget = target;
        String error = ExportService.get().start(request);
        if (error != null) {
            message = error;
            return;
        }
        mc.displayGuiScreen(parent);
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        MeowArchiveStyle.fill(0, 0, width, height, MeowArchiveStyle.SCREEN_BG);
        MeowArchiveStyle.panel(panelX, panelY, panelW, panelH);

        Target hovered = null;
        if (nsOpen) {
            renderNamespaceList(mouseX, mouseY);
        } else {
            MeowArchiveStyle.fill(gridX, gridY, gridX + gridW, gridY + rows * CELL,
                    MeowArchiveStyle.LIST_BG);
            MeowArchiveStyle.outline(gridX, gridY, gridW, rows * CELL, 0x558B5A2B);
            RenderHelper.enableGUIStandardItemLighting();
            hovered = renderGrid(mouseX, mouseY);
            RenderHelper.disableStandardItemLighting();
        }

        MeowArchiveStyle.centered(fontRendererObj, "选择要导出的条目", width / 2, panelY + 9,
                MeowArchiveStyle.HEADER_COLOR);
        MeowArchiveStyle.separator(panelX + 10, panelX + panelW - 10, panelY + 25);

        String hint = nsOpen
                ? "选择命名空间 · 滚轮翻页 · Esc 关闭"
                : "共 " + filtered.size() + " 条 · 滚轮翻页 · 点击导出该条图标";
        fontRendererObj.drawString(MeowArchiveStyle.clamp(fontRendererObj, hint,
                contentRight - contentLeft - 88), contentLeft, actionY + 6,
                MeowArchiveStyle.SUBTEXT_COLOR, false);
        if (!message.isEmpty()) {
            fontRendererObj.drawString(MeowArchiveStyle.clamp(fontRendererObj, message,
                    contentRight - contentLeft - 88), contentLeft, actionY - 9,
                    MeowArchiveStyle.DANGER, false);
        }

        search.drawTextBox();
        super.drawScreen(mouseX, mouseY, partialTicks);

        if (hovered != null) {
            drawTooltip(hovered, mouseX, mouseY);
        }
    }

    private void drawTooltip(Target target, int mouseX, int mouseY) {
        String name = !target.nameZh.isEmpty() ? target.nameZh
                : (!target.nameEn.isEmpty() ? target.nameEn : target.id.getResourcePath());
        java.util.List<String> lines = new java.util.ArrayList<>();
        lines.add(name);
        lines.add(target.id.toString());
        // 流体没有自己的物品形态，悬停时给出对应容器名
        if (target.kind == Target.Kind.FLUID && target.bucket != null
                && target.bucket.getItem() != null) {
            try {
                lines.add(target.bucket.getDisplayName());
            } catch (Throwable ignored) {
            }
        }
        drawHoveringText(lines, mouseX, mouseY, fontRendererObj);
    }

    private void renderNamespaceList(int mouseX, int mouseY) {
        int listH = rows * CELL;
        MeowArchiveStyle.fill(gridX, gridY, gridX + gridW, gridY + listH, MeowArchiveStyle.LIST_BG);
        MeowArchiveStyle.outline(gridX, gridY, gridW, listH, MeowArchiveStyle.PANEL_BORDER);

        int visibleRows = nsListRows();
        int total = nsOptionCount();
        MeowArchiveStyle.enableScissor(mc, gridX + 1, gridY + 1, gridW - 2, listH - 2);
        for (int row = 0; row < visibleRows; row++) {
            int option = nsScroll + row;
            if (option >= total) {
                break;
            }
            int rowY = gridY + 1 + row * NS_ROW_H;
            String ns = option == 0 ? "" : namespaces.get(option - 1);
            boolean isSelected = ns.equals(selectedNamespace);
            boolean hover = MeowArchiveStyle.inRect(gridX + 1, rowY, gridW - 2, NS_ROW_H, mouseX, mouseY);
            if (isSelected) {
                MeowArchiveStyle.fill(gridX + 1, rowY, gridX + gridW - 1, rowY + NS_ROW_H - 1,
                        MeowArchiveStyle.ROW_SELECTED);
            } else if (hover) {
                MeowArchiveStyle.fill(gridX + 1, rowY, gridX + gridW - 1, rowY + NS_ROW_H - 1,
                        MeowArchiveStyle.ROW_HOVER);
            }
            int color = isSelected ? MeowArchiveStyle.ACCENT : MeowArchiveStyle.TEXT_COLOR;
            if (option == 0) {
                fontRendererObj.drawString("全部命名空间", gridX + 6, rowY + 3, color, false);
                fontRendererObj.drawString("不按命名空间过滤", gridX + 6, rowY + 13,
                        MeowArchiveStyle.SUBTEXT_COLOR, false);
            } else {
                String display = namespaceNames.get(ns);
                String top = display == null || display.isEmpty() ? ns : display;
                fontRendererObj.drawString(MeowArchiveStyle.clamp(fontRendererObj, top, gridW - 12),
                        gridX + 6, rowY + 3, color, false);
                fontRendererObj.drawString(MeowArchiveStyle.clamp(fontRendererObj, ns, gridW - 12),
                        gridX + 6, rowY + 13, MeowArchiveStyle.SUBTEXT_COLOR, false);
            }
        }
        MeowArchiveStyle.disableScissor();

        if (total > visibleRows) {
            int trackH = listH - 4;
            int thumbH = Math.max(16, trackH * visibleRows / total);
            int maxScroll = total - visibleRows;
            int progress = Math.min(trackH - thumbH,
                    (int) ((long) nsScroll * (trackH - thumbH) / Math.max(1, maxScroll)));
            int barX = gridX + gridW - 4;
            MeowArchiveStyle.fill(barX, gridY + 2 + progress, barX + 2,
                    gridY + 2 + progress + thumbH, 0x66FFFFFF);
        }
    }

    private Target renderGrid(int mouseX, int mouseY) {
        if (filtered.isEmpty()) {
            fontRendererObj.drawString("没有匹配的条目", gridX + 8, gridY + 8,
                    MeowArchiveStyle.SUBTEXT_COLOR, false);
            return null;
        }
        int start = scroll * cols;
        Target hovered = null;
        MeowArchiveStyle.enableScissor(mc, gridX, gridY, gridW, rows * CELL);
        for (int i = 0; i < cols * rows; i++) {
            int idx = start + i;
            if (idx >= filtered.size()) {
                break;
            }
            int col = i % cols;
            int row = i / cols;
            int cellX = gridX + col * CELL;
            int cellY = gridY + row * CELL;
            int iconX = cellX + 2;
            int iconY = cellY + 2;
            Target target = filtered.get(idx);
            if (MeowArchiveStyle.inRect(cellX, cellY, CELL, CELL, mouseX, mouseY)) {
                MeowArchiveStyle.fill(cellX, cellY, cellX + CELL - 1, cellY + CELL - 1,
                        MeowArchiveStyle.ROW_HOVER);
                hovered = target;
            }
            renderIcon(target, iconX, iconY);
        }
        MeowArchiveStyle.disableScissor();
        return hovered;
    }

    private final Map<Object, PreviewTexture> effectTextures = new java.util.HashMap<>();
    private final Set<Object> missingEffectTextures = new java.util.HashSet<>();

    private PreviewTexture effectTexture(Target target) {
        Object key = target.id;
        if (key == null) {
            return null;
        }
        PreviewTexture cached = effectTextures.get(key);
        if (cached != null || missingEffectTextures.contains(key)) {
            return cached;
        }
        try {
            java.awt.image.BufferedImage image =
                    io.github.zgxhzhr.meowarchive.exporter.render.EffectIconRenderer.render(target.effect, 16);
            if (image == null || image.getWidth() <= 0) {
                missingEffectTextures.add(key);
                return null;
            }
            PreviewTexture created = new PreviewTexture();
            created.update(image);
            effectTextures.put(key, created);
            return created;
        } catch (Throwable t) {
            missingEffectTextures.add(key);
            return null;
        }
    }

    private boolean drawEffectTexture(Target target, int x, int y) {
        PreviewTexture tex = effectTexture(target);
        if (tex == null || !tex.ready()) {
            return false;
        }
        tex.bind();
        org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
        org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_BLEND);
        org.lwjgl.opengl.GL11.glBlendFunc(org.lwjgl.opengl.GL11.GL_SRC_ALPHA, org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA);
        org.lwjgl.opengl.GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        org.lwjgl.opengl.GL11.glBegin(org.lwjgl.opengl.GL11.GL_QUADS);
        org.lwjgl.opengl.GL11.glTexCoord2f(0.0F, 0.0F);
        org.lwjgl.opengl.GL11.glVertex2f(x, y);
        org.lwjgl.opengl.GL11.glTexCoord2f(0.0F, 1.0F);
        org.lwjgl.opengl.GL11.glVertex2f(x, y + 16);
        org.lwjgl.opengl.GL11.glTexCoord2f(1.0F, 1.0F);
        org.lwjgl.opengl.GL11.glVertex2f(x + 16, y + 16);
        org.lwjgl.opengl.GL11.glTexCoord2f(1.0F, 0.0F);
        org.lwjgl.opengl.GL11.glVertex2f(x + 16, y);
        org.lwjgl.opengl.GL11.glEnd();
        org.lwjgl.opengl.GL11.glDisable(org.lwjgl.opengl.GL11.GL_BLEND);
        return true;
    }

    private final Map<Object, PreviewTexture> entityTextures = new java.util.HashMap<>();
    private final Set<Object> pendingEntityTextures = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Set<Object> missingEntityTextures = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Map<Object, java.awt.image.BufferedImage> readyEntityImages =
            new java.util.concurrent.ConcurrentHashMap<>();
    private PreviewTexture entityTexture(Target target) {
        Object key = target.entityClass;
        if (key == null) {
            return null;
        }
        PreviewTexture cached = entityTextures.get(key);
        if (cached != null || missingEntityTextures.contains(key)) {
            return cached;
        }
        try {
            java.awt.image.BufferedImage image =
                    io.github.zgxhzhr.meowarchive.exporter.render.EntityIconRenderer
                            .render(target.entityClass, 16);
            if (image == null || image.getWidth() <= 0) {
                missingEntityTextures.add(key);
                return null;
            }
            PreviewTexture created = new PreviewTexture();
            created.update(image);
            entityTextures.put(key, created);
            return created;
        } catch (Throwable t) {
            missingEntityTextures.add(key);
            return null;
        }
    }

    private boolean drawEntityTexture(Target target, int x, int y) {
        PreviewTexture tex = entityTexture(target);
        if (tex == null || !tex.ready()) {
            return false;
        }
        tex.bind();
        org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
        org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_BLEND);
        org.lwjgl.opengl.GL11.glBlendFunc(org.lwjgl.opengl.GL11.GL_SRC_ALPHA, org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA);
        org.lwjgl.opengl.GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        org.lwjgl.opengl.GL11.glBegin(org.lwjgl.opengl.GL11.GL_QUADS);
        org.lwjgl.opengl.GL11.glTexCoord2f(0.0F, 0.0F);
        org.lwjgl.opengl.GL11.glVertex2f(x, y);
        org.lwjgl.opengl.GL11.glTexCoord2f(0.0F, 1.0F);
        org.lwjgl.opengl.GL11.glVertex2f(x, y + 16);
        org.lwjgl.opengl.GL11.glTexCoord2f(1.0F, 1.0F);
        org.lwjgl.opengl.GL11.glVertex2f(x + 16, y + 16);
        org.lwjgl.opengl.GL11.glTexCoord2f(1.0F, 0.0F);
        org.lwjgl.opengl.GL11.glVertex2f(x + 16, y);
        org.lwjgl.opengl.GL11.glEnd();
        org.lwjgl.opengl.GL11.glDisable(org.lwjgl.opengl.GL11.GL_BLEND);
        return true;
    }

    private final Map<String, PreviewTexture> fluidTextures = new java.util.HashMap<>();
    private final Set<String> missingFluidTextures = new java.util.HashSet<>();

    private PreviewTexture fluidTexture(Target target) {
        if (target.stillTexture == null) {
            return null;
        }
        String key = target.stillTexture + "#" + target.fluidColor;
        PreviewTexture cached = fluidTextures.get(key);
        if (cached != null || missingFluidTextures.contains(key)) {
            return cached;
        }
        try {
            java.awt.image.BufferedImage image =
                    io.github.zgxhzhr.meowarchive.exporter.render.FluidIconRenderer
                            .loadStillIcon(target.stillTexture, target.fluidColor, 16);
            if (image == null || image.getWidth() <= 0) {
                missingFluidTextures.add(key);
                return null;
            }
            PreviewTexture created = new PreviewTexture();
            created.update(image);
            fluidTextures.put(key, created);
            return created;
        } catch (Throwable t) {
            missingFluidTextures.add(key);
            return null;
        }
    }

    private void closePreviewTextures() {
        for (PreviewTexture tex : fluidTextures.values()) {
            try {
                tex.close();
            } catch (Throwable ignored) {
            }
        }
        fluidTextures.clear();
        missingFluidTextures.clear();
        for (PreviewTexture tex : entityTextures.values()) {
            try {
                tex.close();
            } catch (Throwable ignored) {
            }
        }
        entityTextures.clear();
        pendingEntityTextures.clear();
        missingEntityTextures.clear();
        readyEntityImages.clear();
        for (PreviewTexture tex : effectTextures.values()) {
            try {
                tex.close();
            } catch (Throwable ignored) {
            }
        }
        effectTextures.clear();
        missingEffectTextures.clear();
    }

    private boolean drawFluidTexture(Target target, int x, int y) {
        PreviewTexture tex = fluidTexture(target);
        if (tex == null || !tex.ready()) {
            return false;
        }
        tex.bind();
        org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_TEXTURE_2D);
        org.lwjgl.opengl.GL11.glEnable(org.lwjgl.opengl.GL11.GL_BLEND);
        org.lwjgl.opengl.GL11.glBlendFunc(org.lwjgl.opengl.GL11.GL_SRC_ALPHA, org.lwjgl.opengl.GL11.GL_ONE_MINUS_SRC_ALPHA);
        org.lwjgl.opengl.GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        org.lwjgl.opengl.GL11.glBegin(org.lwjgl.opengl.GL11.GL_QUADS);
        org.lwjgl.opengl.GL11.glTexCoord2f(0.0F, 0.0F);
        org.lwjgl.opengl.GL11.glVertex2f(x, y);
        org.lwjgl.opengl.GL11.glTexCoord2f(0.0F, 1.0F);
        org.lwjgl.opengl.GL11.glVertex2f(x, y + 16);
        org.lwjgl.opengl.GL11.glTexCoord2f(1.0F, 1.0F);
        org.lwjgl.opengl.GL11.glVertex2f(x + 16, y + 16);
        org.lwjgl.opengl.GL11.glTexCoord2f(1.0F, 0.0F);
        org.lwjgl.opengl.GL11.glVertex2f(x + 16, y);
        org.lwjgl.opengl.GL11.glEnd();
        org.lwjgl.opengl.GL11.glDisable(org.lwjgl.opengl.GL11.GL_BLEND);
        return true;
    }

    private void renderIcon(Target target, int x, int y) {
        if (target.kind == Target.Kind.ITEM) {
            if (target.stack != null && target.stack.getItem() != null) {
                RenderItem.getInstance().renderItemAndEffectIntoGUI(fontRendererObj,
                        mc.getTextureManager(), target.stack, x, y);
            }
        } else if (target.kind == Target.Kind.EFFECT) {
            if (drawEffectTexture(target, x, y)) {
                return;
            }
            MeowArchiveStyle.fill(x + 1, y + 1, x + 15, y + 15,
                    0xFF000000 | (target.color & 0xFFFFFF));
        } else if (target.kind == Target.Kind.FLUID) {
            if (drawFluidTexture(target, x, y)) {
                return;
            }
            if (target.bucket != null && target.bucket.getItem() != null) {
                RenderItem.getInstance().renderItemAndEffectIntoGUI(fontRendererObj,
                        mc.getTextureManager(), target.bucket, x, y);
            } else {
                int rgb = target.fluidColor < 0 ? 0x3F76E4 : target.fluidColor;
                MeowArchiveStyle.fill(x + 1, y + 1, x + 15, y + 15,
                        0xFF000000 | (rgb & 0xFFFFFF));
            }
        } else {
            if (drawEntityTexture(target, x, y)) {
                return;
            }
            MeowArchiveStyle.fill(x + 1, y + 1, x + 15, y + 15, 0xFF1F4040);
            String path = target.id.getResourcePath();
            String letter = path.isEmpty() ? "?" : path.substring(0, 1).toUpperCase(Locale.ROOT);
            fontRendererObj.drawString(letter, x + 5, y + 4, 0xFF66E0E0, false);
        }
    }

    @Override
    protected void mouseClicked(int mouseX, int mouseY, int mouseButton) {
        search.mouseClicked(mouseX, mouseY, mouseButton);
        if (nsOpen) {
            if (MeowArchiveStyle.inRect(gridX, gridY, gridW, rows * CELL, mouseX, mouseY)) {
                int row = (int) ((mouseY - (gridY + 1)) / NS_ROW_H) + nsScroll;
                if (row >= 0 && row < nsOptionCount()) {
                    selectedNamespace = row == 0 ? "" : namespaces.get(row - 1);
                    nsOpen = false;
                    nsButton.setMessage(nsLabel());
                    scroll = 0;
                    refresh();
                }
                return;
            }
            nsOpen = false;
        }
        super.mouseClicked(mouseX, mouseY, mouseButton);
        if (MeowArchiveStyle.inRect(gridX, gridY, gridW, rows * CELL, mouseX, mouseY)) {
            int col = (int) ((mouseX - gridX) / CELL);
            int row = (int) ((mouseY - gridY) / CELL) + scroll;
            int idx = row * cols + col;
            if (col >= 0 && col < cols && idx >= 0 && idx < filtered.size()) {
                pick(filtered.get(idx));
            }
        }
    }

    @Override
    protected void keyTyped(char typedChar, int keyCode) {
        if (keyCode == 1) {
            if (nsOpen) {
                nsOpen = false;
                return;
            }
            mc.displayGuiScreen(parent);
            return;
        }
        if (search.textboxKeyTyped(typedChar, keyCode)) {
            scroll = 0;
            refresh();
            return;
        }
        super.keyTyped(typedChar, keyCode);
    }

    @Override
    public void handleMouseInput() {
        super.handleMouseInput();
        int delta = Mouse.getEventDWheel();
        if (delta != 0) {
            int mouseX = Mouse.getEventX() * width / mc.displayWidth;
            int mouseY = height - Mouse.getEventY() * height / mc.displayHeight - 1;
            if (MeowArchiveStyle.inRect(gridX, gridY, gridW, rows * CELL, mouseX, mouseY)) {
                if (nsOpen) {
                    int maxScroll = Math.max(0, nsOptionCount() - nsListRows());
                    nsScroll = Math.max(0, Math.min(maxScroll, nsScroll - Integer.signum(delta)));
                } else {
                    int maxScroll = Math.max(0, (filtered.size() + cols - 1) / cols - rows);
                    scroll = Math.max(0, Math.min(maxScroll, scroll - Integer.signum(delta)));
                }
            }
        }
    }

    @Override
    public void onGuiClosed() {
        closePreviewTextures();
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }
}
