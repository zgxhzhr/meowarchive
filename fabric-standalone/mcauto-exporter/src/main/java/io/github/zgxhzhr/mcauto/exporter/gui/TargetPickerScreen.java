package io.github.zgxhzhr.mcauto.exporter.gui;

import io.github.zgxhzhr.mcauto.exporter.core.ExportMode;
import io.github.zgxhzhr.mcauto.exporter.core.ExportRequest;
import io.github.zgxhzhr.mcauto.exporter.core.ExportService;
import io.github.zgxhzhr.mcauto.exporter.core.Target;
import io.github.zgxhzhr.mcauto.exporter.scan.RegistryScanner;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.SpawnEggItem;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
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
 * <p>物品直接渲染物品图标，效果显示颜色块，实体优先显示刷怪蛋。
 * 命名空间不是浮层下拉，而是在网格区域就地展开列表。
 */
public final class TargetPickerScreen extends Screen {
    private static final int CELL = 20;
    private static final int MAX_COLS = 12;
    private static final int PAD = 14;
    private static final int NS_ROW_H = 24;

    private static final int PANEL_BG = 0xCC101010;
    private static final int LIST_BG = 0x66000000;
    private static final int ROW_HOVER = 0x33FFFFFF;
    private static final int ROW_SELECTED = 0x667CFF7C;
    private static final int TEXT_COLOR = 0xFFFFFF;
    private static final int SUBTEXT_COLOR = 0x909090;
    private static final int ACCENT = 0x7CFF7C;
    private static final int DANGER = 0xFF6666;

    private final Screen parent;
    private final ExportRequest template;
    private final List<Target> all = new ArrayList<>();
    private final List<Target> filtered = new ArrayList<>();
    private final List<String> namespaces = new ArrayList<>();
    private final Map<String, String> namespaceNames = new HashMap<>();
    private final Set<Target.Kind> kinds = EnumSet.allOf(Target.Kind.class);
    private EditBox search;
    private Button nsButton;
    private Button itemsButton;
    private Button entitiesButton;
    private Button effectsButton;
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

    public TargetPickerScreen(Screen parent, ExportRequest template) {
        super(Component.literal("选择要导出的条目"));
        this.parent = parent;
        this.template = template;
    }

    @Override
    protected void init() {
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
        Map<String, String> modIdByLower = new HashMap<>();
        for (ModContainer mod : FabricLoader.getInstance().getAllMods()) {
            modIdByLower.put(mod.getMetadata().getId().toLowerCase(Locale.ROOT), mod.getMetadata().getId());
        }
        for (Target target : all) {
            String ns = target.namespace();
            if (namespaceNames.containsKey(ns)) {
                continue;
            }
            String modId = modIdByLower.get(ns.toLowerCase(Locale.ROOT));
            String display = ns;
            if (modId != null) {
                display = FabricLoader.getInstance().getModContainer(modId)
                        .map(m -> m.getMetadata().getName()).orElse(ns);
            }
            namespaceNames.put(ns, display);
        }
        rebuildNamespaces();

        search = addRenderableWidget(new EditBox(font, contentLeft, panelY + 33,
                contentW, 16, Component.literal("搜索")));
        search.setHint(Component.literal("搜索中文名、英文名或注册名…"));
        search.setMaxLength(128);
        search.setResponder(text -> {
            scroll = 0;
            refresh();
        });

        nsX = contentLeft;
        nsY = panelY + 53;
        nsW = contentW;
        nsButton = addRenderableWidget(Button.builder(nsLabel(), b -> {
            nsOpen = !nsOpen;
            nsScroll = 0;
        }).bounds(nsX, nsY, nsW, 20).build());

        int gap = 4;
        int kindW = (contentW - gap * 2) / 3;
        int kindY = panelY + 77;
        itemsButton = addRenderableWidget(Button.builder(kindLabel("物品", Target.Kind.ITEM),
                b -> toggleKind(Target.Kind.ITEM)).bounds(contentLeft, kindY, kindW, 20).build());
        entitiesButton = addRenderableWidget(Button.builder(kindLabel("实体", Target.Kind.ENTITY),
                b -> toggleKind(Target.Kind.ENTITY)).bounds(contentLeft + kindW + gap, kindY, kindW, 20).build());
        effectsButton = addRenderableWidget(Button.builder(kindLabel("效果", Target.Kind.EFFECT),
                b -> toggleKind(Target.Kind.EFFECT))
                .bounds(contentLeft + (kindW + gap) * 2, kindY, kindW, 20).build());

        actionY = panelY + panelH - PAD - 20;
        gridY = panelY + 102;
        cols = Math.max(1, Math.min(MAX_COLS, Math.max(CELL, contentW) / CELL));
        gridW = cols * CELL;
        gridX = panelX + (panelW - gridW) / 2;
        rows = Math.max(2, (actionY - 16 - gridY) / CELL);

        addRenderableWidget(Button.builder(Component.literal("返回"), b -> onClose())
                .bounds(contentRight - 80, actionY, 80, 20).build());
        refresh();
    }

    private Component kindLabel(String name, Target.Kind kind) {
        return Component.literal((kinds.contains(kind) ? "[x] " : "[ ] ") + name);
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
        itemsButton.setMessage(kindLabel("物品", Target.Kind.ITEM));
        entitiesButton.setMessage(kindLabel("实体", Target.Kind.ENTITY));
        effectsButton.setMessage(kindLabel("效果", Target.Kind.EFFECT));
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
        String query = search == null ? "" : search.getValue().trim().toLowerCase(Locale.ROOT);
        filtered.clear();
        for (Target target : all) {
            if (!kinds.contains(target.kind)) {
                continue;
            }
            if (!selectedNamespace.isEmpty() && !selectedNamespace.equals(target.namespace())) {
                continue;
            }
            String hay = (target.nameZh + " " + target.nameEn + " " + target.id).toLowerCase(Locale.ROOT);
            if (query.isEmpty() || hay.contains(query)) {
                filtered.add(target);
            }
        }
        int maxScroll = Math.max(0, (filtered.size() + cols - 1) / cols - rows);
        scroll = Math.min(scroll, maxScroll);
    }

    private Component nsLabel() {
        return Component.literal("命名空间：" + (selectedNamespace.isEmpty() ? "全部" : selectedNamespace));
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
        request.singleTarget = target;
        String error = ExportService.get().start(request);
        if (error != null) {
            message = error;
            return;
        }
        Minecraft.getInstance().setScreen(parent);
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics, mouseX, mouseY, partialTick);
        graphics.fill(panelX, panelY, panelX + panelW, panelY + panelH, PANEL_BG);

        super.render(graphics, mouseX, mouseY, partialTick);

        graphics.drawCenteredString(font, title, width / 2, panelY + 9, TEXT_COLOR);
        graphics.fill(panelX + 10, panelY + 24, panelX + panelW - 10, panelY + 25, 0x558B5A2B);

        if (nsOpen) {
            renderNamespaceList(graphics, mouseX, mouseY);
        } else {
            graphics.fill(gridX, gridY, gridX + gridW, gridY + rows * CELL, LIST_BG);
            graphics.renderOutline(gridX, gridY, gridW, rows * CELL, 0x558B5A2B);
            renderGrid(graphics, mouseX, mouseY);
        }

        String hint = nsOpen
                ? "选择命名空间 · 滚轮翻页 · Esc 关闭"
                : "共 " + filtered.size() + " 条 · 滚轮翻页 · 点击导出该条图标";
        graphics.drawString(font, hint, contentLeft, actionY + 6, SUBTEXT_COLOR);
        if (!message.isEmpty()) {
            graphics.drawString(font, message, contentLeft, actionY - 9, DANGER);
        }
    }

    private void renderNamespaceList(GuiGraphics graphics, int mouseX, int mouseY) {
        int listH = rows * CELL;
        graphics.fill(gridX, gridY, gridX + gridW, gridY + listH, LIST_BG);
        graphics.renderOutline(gridX, gridY, gridW, listH, 0x558B5A2B);

        int visibleRows = nsListRows();
        int total = nsOptionCount();
        graphics.enableScissor(gridX + 1, gridY + 1, gridX + gridW - 1, gridY + listH - 1);
        for (int row = 0; row < visibleRows; row++) {
            int option = nsScroll + row;
            if (option >= total) {
                break;
            }
            int rowY = gridY + 1 + row * NS_ROW_H;
            String ns = option == 0 ? "" : namespaces.get(option - 1);
            boolean isSelected = ns.equals(selectedNamespace);
            boolean hover = inRect(gridX + 1, rowY, gridW - 2, NS_ROW_H, mouseX, mouseY);
            if (isSelected) {
                graphics.fill(gridX + 1, rowY, gridX + gridW - 1, rowY + NS_ROW_H - 1, ROW_SELECTED);
            } else if (hover) {
                graphics.fill(gridX + 1, rowY, gridX + gridW - 1, rowY + NS_ROW_H - 1, ROW_HOVER);
            }
            int color = isSelected ? ACCENT : TEXT_COLOR;
            if (option == 0) {
                graphics.drawString(font, "全部命名空间", gridX + 6, rowY + 3, color);
                graphics.drawString(font, "不按命名空间过滤", gridX + 6, rowY + 13, SUBTEXT_COLOR);
            } else {
                String display = namespaceNames.get(ns);
                graphics.drawString(font, display == null || display.isBlank() ? ns : display,
                        gridX + 6, rowY + 3, color);
                graphics.drawString(font, ns, gridX + 6, rowY + 13, SUBTEXT_COLOR);
            }
        }
        graphics.disableScissor();

        if (total > visibleRows) {
            int trackH = listH - 4;
            int thumbH = Math.max(16, trackH * visibleRows / total);
            int maxScroll = total - visibleRows;
            int progress = Math.min(trackH - thumbH,
                    (int) ((long) nsScroll * (trackH - thumbH) / Math.max(1, maxScroll)));
            int barX = gridX + gridW - 4;
            graphics.fill(barX, gridY + 2 + progress, barX + 2, gridY + 2 + progress + thumbH, 0x66FFFFFF);
        }
    }

    private void renderGrid(GuiGraphics graphics, int mouseX, int mouseY) {
        if (filtered.isEmpty()) {
            graphics.drawString(font, "没有匹配的条目", gridX + 8, gridY + 8, SUBTEXT_COLOR);
            return;
        }
        int start = scroll * cols;
        Target hovered = null;
        for (int i = 0; i < cols * rows; i++) {
            int idx = start + i;
            if (idx >= filtered.size()) {
                break;
            }
            int col = i % cols;
            int row = i / cols;
            int cellX = gridX + col * CELL;
            int cellY = gridY + row * CELL;
            Target target = filtered.get(idx);
            if (inRect(cellX, cellY, CELL, CELL, mouseX, mouseY)) {
                graphics.fill(cellX, cellY, cellX + CELL - 1, cellY + CELL - 1, ROW_HOVER);
                hovered = target;
            }
            renderIcon(graphics, target, cellX + 2, cellY + 2);
        }

        if (hovered != null) {
            ItemStack stack = hovered.kind == Target.Kind.ITEM ? hovered.stack : null;
            if (stack != null && !stack.isEmpty()) {
                graphics.renderTooltip(font, stack, mouseX, mouseY);
            } else {
                String name = !hovered.nameZh.isEmpty() ? hovered.nameZh
                        : (!hovered.nameEn.isEmpty() ? hovered.nameEn : hovered.id.getPath());
                graphics.renderTooltip(font, Component.literal(name + "\n" + hovered.id), mouseX, mouseY);
            }
        }
    }

    private void renderIcon(GuiGraphics graphics, Target target, int x, int y) {
        switch (target.kind) {
            case ITEM -> {
                if (target.stack != null && !target.stack.isEmpty()) {
                    graphics.renderItem(target.stack, x, y);
                    graphics.renderItemDecorations(font, target.stack, x, y);
                }
            }
            case EFFECT -> graphics.fill(x + 1, y + 1, x + 15, y + 15,
                    0xFF000000 | (target.color & 0xFFFFFF));
            case ENTITY -> {
                SpawnEggItem egg = SpawnEggItem.byId(target.entityType);
                if (egg != null) {
                    graphics.renderItem(new ItemStack(egg), x, y);
                } else {
                    graphics.fill(x + 1, y + 1, x + 15, y + 15, 0xFF1F4040);
                    String letter = target.id.getPath().isEmpty() ? "?"
                            : target.id.getPath().substring(0, 1).toUpperCase(Locale.ROOT);
                    graphics.drawString(font, letter, x + 5, y + 4, 0xFF66E0E0);
                }
            }
        }
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (nsOpen) {
            if (inRect(gridX, gridY, gridW, rows * CELL, mouseX, mouseY)) {
                int row = (int) ((mouseY - (gridY + 1)) / NS_ROW_H) + nsScroll;
                if (row >= 0 && row < nsOptionCount()) {
                    selectedNamespace = row == 0 ? "" : namespaces.get(row - 1);
                    nsOpen = false;
                    nsButton.setMessage(nsLabel());
                    scroll = 0;
                    refresh();
                }
                return true;
            }
            if (!inRect(nsX, nsY, nsW, 20, mouseX, mouseY)) {
                nsOpen = false;
            }
        }
        if (super.mouseClicked(mouseX, mouseY, button)) {
            return true;
        }
        if (inRect(gridX, gridY, gridW, rows * CELL, mouseX, mouseY)) {
            int col = (int) ((mouseX - gridX) / CELL);
            int row = (int) ((mouseY - gridY) / CELL) + scroll;
            int idx = row * cols + col;
            if (col >= 0 && col < cols && idx >= 0 && idx < filtered.size()) {
                pick(filtered.get(idx));
                return true;
            }
        }
        return false;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (inRect(gridX, gridY, gridW, rows * CELL, mouseX, mouseY)) {
            if (nsOpen) {
                int maxScroll = Math.max(0, nsOptionCount() - nsListRows());
                nsScroll = Math.max(0, Math.min(maxScroll, nsScroll - (int) Math.signum(scrollY)));
            } else {
                int maxScroll = Math.max(0, (filtered.size() + cols - 1) / cols - rows);
                scroll = Math.max(0, Math.min(maxScroll, scroll - (int) Math.signum(scrollY)));
            }
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (nsOpen && keyCode == GLFW.GLFW_KEY_ESCAPE) {
            nsOpen = false;
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    private static boolean inRect(int x, int y, int w, int h, double mouseX, double mouseY) {
        return mouseX >= x && mouseX < x + w && mouseY >= y && mouseY < y + h;
    }

    @Override
    public void onClose() {
        Minecraft.getInstance().setScreen(parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
