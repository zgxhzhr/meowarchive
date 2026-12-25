package io.github.zgxhzhr.meowarchive.exporter.gui;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.core.SingleBlockConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.SingleBlockExporter;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockIconRenderer;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockRenderOptions;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.BlockPos;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * 单方块渲染界面：左边实时预览，右边提供视角/外观/导出配置，底部一键出图。
 *
 * <p>入口：手持喵呜机中键点中方块；也可以用 /meowarchive entity 对准方块打开（方块优先于实体）。
 * 预览与导出都会读取方块状态和方块实体 NBT，因此告示牌文字、箱子朝向等都能还原。
 */
public final class BlockPreviewScreen extends GuiScreen {
    private static final int PAD = 12;
    private static final int ROW_STEP = 24;
    private static final int PREVIEW_TEX = 256;
    private static final String[] TABS = {"视角", "外观", "导出"};

    private final IBlockState state;
    private final BlockPos pos;
    private final NBTTagCompound blockEntityTag;
    private final SingleBlockConfig cfg;
    private final PreviewTexture preview = new PreviewTexture();

    private int tab;
    private boolean dirty = true;
    private int previewFailures;
    private boolean exportPending;
    private String message = "拖动右侧滑条调整，满意后点“导出”";

    private WoodSlider offsetXSlider;
    private WoodSlider offsetYSlider;
    private boolean draggingPreview;
    private double dragStartX;
    private double dragStartY;
    private float dragStartOffsetX;
    private float dragStartOffsetY;

    private int panelX;
    private int panelY;
    private int panelW;
    private int panelH;
    private int previewX;
    private int previewY;
    private int previewBox;
    private int rightX;
    private int rightW;
    private int tabsY;
    private int contentTop;
    private int statusY;
    private int actionY;
    private int rowStep = 24;

    public BlockPreviewScreen(IBlockState state, BlockPos pos, NBTTagCompound blockEntityTag) {
        super();
        this.state = state;
        this.pos = pos;
        this.blockEntityTag = blockEntityTag;
        this.cfg = SingleBlockConfig.get();
    }

    @Override
    public void initGui() {
        panelW = Math.min(620, Math.max(260, width - 12));
        panelH = Math.min(360, Math.max(170, height - 8));
        panelX = (width - panelW) / 2;
        panelY = (height - panelH) / 2;

        previewX = panelX + PAD;
        previewY = panelY + 21;
        tabsY = panelY + 20;
        contentTop = tabsY + 14 + 3;
        actionY = panelY + panelH - 5 - 16;
        statusY = actionY - 11;
        int contentBottom = statusY - 3;
        // 视角页最多 5 行滑条，按可用高度在 18~24px 之间收缩行距
        rowStep = Math.max(18, Math.min(24, Math.max(18, contentBottom - contentTop) / 5));
        int previewAvail = Math.max(56, statusY - 32 - previewY);
        previewBox = Math.max(56, Math.min(200,
                Math.min(previewAvail, (int) (panelW * 0.38F))));

        rightX = previewX + previewBox + 14;
        rightW = Math.max(120, panelX + panelW - PAD - rightX);

        buildWidgets();
        dirty = true;
    }

    private void buildWidgets() {
        this.buttons.clear();
        this.children.clear();
        offsetXSlider = null;
        offsetYSlider = null;

        int tabW = (rightW - 8) / 3;
        for (int i = 0; i < TABS.length; i++) {
            final int index = i;
            String label = (tab == i ? "▸ " : "") + TABS[i];
            addButton(new WoodButton(100 + i, rightX + i * (tabW + 4), tabsY, tabW, 14,
                    label, () -> {
                tab = index;
                buildWidgets();
            }));
        }

        int y = contentTop;
        if (tab == 0) {
            addRowSlider(200, y, "水平角度", -180.0F, 180.0F, cfg.options.yaw,
                    v -> String.format(Locale.ROOT, "%.0f°", v),
                    v -> cfg.options.yaw = v);
            y += rowStep;
            addRowSlider(201, y, "俯仰", -90.0F, 90.0F, cfg.options.pitch,
                    v -> String.format(Locale.ROOT, "%.0f°", v),
                    v -> cfg.options.pitch = v);
            y += rowStep;
            addRowSlider(202, y, "缩放", 0.4F, 2.5F, cfg.options.zoom,
                    v -> String.format(Locale.ROOT, "%.2fx", v),
                    v -> cfg.options.zoom = v);
            y += rowStep;
            offsetXSlider = addRowSlider(203, y, "横向偏移", -0.4F, 0.4F, cfg.options.offsetX,
                    v -> String.format(Locale.ROOT, "%+.2f", v),
                    v -> cfg.options.offsetX = v);
            y += rowStep;
            offsetYSlider = addRowSlider(204, y, "纵向偏移", -0.4F, 0.4F, cfg.options.offsetY,
                    v -> String.format(Locale.ROOT, "%+.2f", v),
                    v -> cfg.options.offsetY = v);
        } else if (tab == 1) {
            addRowSlider(210, y, "亮度", 0.3F, 1.6F, cfg.options.brightness,
                    v -> String.format(Locale.ROOT, "%.2fx", v),
                    v -> cfg.options.brightness = v);
            y += rowStep;
            addButton(new WoodButton(211, rightX, y, rightW, 18,
                    "背景：" + backgroundLabel(), () -> {
                cycleBackground();
                buildWidgets();
            }));
        } else {
            int half = (rightW - 8) / 2;
            addToggle(300, y, "32×32", cfg.sizes.contains(32), on -> toggleSize(32, on), rightX, half);
            addToggle(301, y, "128×128", cfg.sizes.contains(128), on -> toggleSize(128, on),
                    rightX + rightW - half, half);
            addToggle(302, y + rowStep, "256×256", cfg.sizes.contains(256), on -> toggleSize(256, on),
                    rightX, half);
            addToggle(303, y + rowStep, "512×512", cfg.sizes.contains(512), on -> toggleSize(512, on),
                    rightX + rightW - half, half);
            addButton(new WoodButton(304, rightX, y + rowStep * 2, rightW, 18,
                    "复制 SNBT（不含 id/x/y/z）", this::copySnbt));
        }

        int gap = 6;
        int bw = Math.max(44, (panelW - PAD * 2 - gap * 3) / 4);
        addButton(new WoodButton(400, panelX + PAD, actionY, bw, 16, "导出", this::export));
        addButton(new WoodButton(401, panelX + PAD + (bw + gap), actionY, bw, 16,
                "复制参数", this::copyCommand));
        addButton(new WoodButton(402, panelX + PAD + (bw + gap) * 2, actionY, bw, 16,
                "重置参数", this::reset));
        addButton(new WoodButton(403, panelX + PAD + (bw + gap) * 3, actionY, bw, 16,
                "关闭", () -> mc.displayGuiScreen(null)));
    }

    private WoodSlider addRowSlider(int id, int y, String label, float min, float max, float value,
                                    java.util.function.Function<Float, String> format,
                                    Consumer<Float> apply) {
        WoodSlider slider = new WoodSlider(id, rightX, y, rightW, label, min, max, value,
                format, v -> {
            apply.accept(v);
            dirty = true;
        });
        addButton(slider);
        return slider;
    }

    private void addToggle(int id, int y, String label, boolean on, Consumer<Boolean> apply,
                           int x, int w) {
        boolean[] state = {on};
        WoodButton[] holder = new WoodButton[1];
        WoodButton button = new WoodButton(id, x, y, w, 18, label, () -> {
            state[0] = !state[0];
            holder[0].setChecked(state[0]);
            apply.accept(state[0]);
            dirty = true;
        }).withCheckBox(on);
        holder[0] = button;
        addButton(button);
    }

    private void toggleSize(int size, boolean on) {
        if (on) {
            if (!cfg.sizes.contains(size)) {
                cfg.sizes.add(size);
            }
        } else {
            cfg.sizes.remove(Integer.valueOf(size));
        }
        buildWidgets();
    }

    private String backgroundLabel() {
        if (cfg.options.transparent) {
            return "透明";
        }
        if (cfg.options.background == 0xFFFFFFFF) {
            return "白色";
        }
        if (cfg.options.background == 0xFF282018) {
            return "木色";
        }
        if (cfg.options.background == 0xFF00FF00) {
            return "绿幕";
        }
        return "深灰";
    }

    private void cycleBackground() {
        if (cfg.options.transparent) {
            cfg.options.transparent = false;
            cfg.options.background = 0xFF202020;
        } else if (cfg.options.background == 0xFF202020) {
            cfg.options.background = 0xFFFFFFFF;
        } else if (cfg.options.background == 0xFFFFFFFF) {
            cfg.options.background = 0xFF282018;
        } else if (cfg.options.background == 0xFF282018) {
            cfg.options.background = 0xFF00FF00;
        } else {
            cfg.options.transparent = true;
        }
        dirty = true;
    }

    private void reset() {
        cfg.options = new BlockRenderOptions();
        dirty = true;
        message = "已恢复默认参数";
        buildWidgets();
    }

    private void export() {
        if (exportPending) {
            return;
        }
        // 离屏渲染只能在渲染帧内做：这里只排队，等下一次 drawScreen 时再执行
        exportPending = true;
        message = "正在导出…";
    }

    private void copyCommand() {
        mc.keyboardListener.setClipboardString(SingleBlockExporter.commandBlock(state, blockEntityTag));
        message = "已复制 setblock 参数；fill 请写成「id 元数据 replace {NBT}」";
    }

    private void copySnbt() {
        String snbt = SingleBlockExporter.snbt(blockEntityTag);
        mc.keyboardListener.setClipboardString(snbt);
        message = snbt.isEmpty() ? "该方块没有方块实体 NBT" : "已复制 SNBT（不含 id/x/y/z）";
    }

    @Override
    public void render(int mouseX, int mouseY, float partialTicks) {
        MeowArchiveStyle.fill(0, 0, width, height, MeowArchiveStyle.SCREEN_BG);
        MeowArchiveStyle.panel(panelX, panelY, panelW, panelH);

        String title = "方块：" + MeowArchiveStyle.clamp(fontRenderer,
                net.minecraft.client.resources.I18n.format(state.getBlock().getTranslationKey()), panelW - 80);
        MeowArchiveStyle.centered(fontRenderer, title, panelX + panelW / 2, panelY + 5,
                MeowArchiveStyle.HEADER_COLOR);
        MeowArchiveStyle.separator(panelX + 10, panelX + panelW - 10, panelY + 18);

        MeowArchiveStyle.fill(previewX - 1, previewY - 1, previewX + previewBox + 1,
                previewY + previewBox + 1, MeowArchiveStyle.LIST_BORDER);
        MeowArchiveStyle.fill(previewX, previewY, previewX + previewBox, previewY + previewBox,
                MeowArchiveStyle.LIST_BG);
        if (dirty && refreshPreview()) {
            dirty = false;
        }
        if (exportPending) {
            exportPending = false;
            SingleBlockConfig.save();
            message = SingleBlockExporter.export(state, pos, blockEntityTag, cfg.options, cfg.sizes);
        }
        if (preview.ready()) {
            int tex = preview.size();
            mc.getTextureManager().bindTexture(preview.id());
            Gui.drawModalRectWithCustomSizedTexture(previewX, previewY, 0.0F, 0.0F,
                    previewBox, previewBox, (float) tex, (float) tex);
        } else {
            MeowArchiveStyle.centered(fontRenderer, "渲染中…", previewX + previewBox / 2,
                    previewY + previewBox / 2 - 4, MeowArchiveStyle.SUBTEXT_COLOR);
        }

        fontRenderer.drawString(MeowArchiveStyle.clamp(fontRenderer, blockId(), previewBox),
                previewX, previewY + previewBox + 3, MeowArchiveStyle.SUBTEXT_COLOR);
        String nbt = blockEntityTag == null || blockEntityTag.isEmpty()
                ? "方块实体：无"
                : "方块实体：有（" + blockEntityTag.size() + " 项 NBT）";
        fontRenderer.drawString(MeowArchiveStyle.clamp(fontRenderer, nbt, previewBox), previewX,
                previewY + previewBox + 12, MeowArchiveStyle.SUBTEXT_COLOR);
        String coord = "坐标：" + pos.getX() + ", " + pos.getY() + ", " + pos.getZ();
        fontRenderer.drawString(MeowArchiveStyle.clamp(fontRenderer, coord, previewBox),
                previewX, previewY + previewBox + 21, MeowArchiveStyle.SUBTEXT_COLOR);

        if (tab == 2) {
            int hintW = Math.max(40, panelX + panelW - PAD - rightX);
            fontRenderer.drawString(MeowArchiveStyle.clamp(fontRenderer,
                            "1.12 指令用数字元数据；fill 需在 NBT 前加 replace", hintW),
                    rightX, contentTop + rowStep * 3 + 4, MeowArchiveStyle.SUBTEXT_COLOR);
        }

        fontRenderer.drawString(MeowArchiveStyle.clamp(fontRenderer, message, panelW - PAD * 2),
                panelX + PAD, statusY, MeowArchiveStyle.ACCENT);

        super.render(mouseX, mouseY, partialTicks);
    }

    /**
     * 返回 true 表示这一轮刷新已经结束；返回 false 时保持 dirty，下一帧继续重试。
     * 打开界面的第一帧离屏缓冲偶尔还没准备好，只试一次会让预览一直停在透明状态。
     */
    private boolean refreshPreview() {
        if (previewFailures >= 40) {
            previewFailures = 0;
        }
        BufferedImage image = BlockIconRenderer.render(state, pos, blockEntityTag, PREVIEW_TEX,
                cfg.options);
        if (image != null) {
            preview.update(image);
            previewFailures = 0;
            message = "拖动右侧滑条调整，满意后点“导出”";
            return true;
        }
        if (++previewFailures == 1) {
            ExporterLog.LOG.warn("单方块预览渲染为空，稍后重试：{}", state);
        }
        if (previewFailures >= 40) {
            message = "预览渲染失败（详见日志）";
            return true;
        }
        message = "预览渲染中…";
        return false;
    }

    private String blockId() {
        ResourceLocation id = state.getBlock().getRegistryName();
        return id == null ? state.getBlock().getTranslationKey() : id.toString();
    }

    @Override
    public boolean mouseClicked(double dmx, double dmy, int mouseButton) {
        int mouseX = (int) dmx;
        int mouseY = (int) dmy;
        // 中键快捷入口打开界面时，同一个鼠标事件还会派发到这里；
        // 非左键一律不处理，避免误触按钮。
        if (mouseButton != 0) {
            return super.mouseClicked(dmx, dmy, mouseButton);
        }
        if (MeowArchiveStyle.inRect(previewX, previewY, previewBox, previewBox, mouseX, mouseY)) {
            draggingPreview = true;
            dragStartX = mouseX;
            dragStartY = mouseY;
            dragStartOffsetX = cfg.options.offsetX;
            dragStartOffsetY = cfg.options.offsetY;
            return true;
        }
        return super.mouseClicked(dmx, dmy, mouseButton);
    }

    @Override
    public boolean mouseDragged(double dmx, double dmy, int clickedMouseButton, double dragX, double dragY) {
        int mouseX = (int) dmx;
        int mouseY = (int) dmy;
        if (offsetXSlider != null && offsetXSlider.dragTo(mouseX)) {
            return true;
        }
        if (offsetYSlider != null && offsetYSlider.dragTo(mouseX)) {
            return true;
        }
        if (draggingPreview) {
            double box = Math.max(1, previewBox);
            float dx = (float) ((mouseX - dragStartX) / box);
            float dy = (float) ((mouseY - dragStartY) / box);
            cfg.options.offsetX = clamp(dragStartOffsetX + dx, -0.4F, 0.4F);
            cfg.options.offsetY = clamp(dragStartOffsetY - dy, -0.4F, 0.4F);
            if (offsetXSlider != null) {
                offsetXSlider.setValueSilently(cfg.options.offsetX);
            }
            if (offsetYSlider != null) {
                offsetYSlider.setValueSilently(cfg.options.offsetY);
            }
            dirty = true;
            return true;
        }
        return super.mouseDragged(dmx, dmy, clickedMouseButton, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double dmx, double dmy, int state) {
        draggingPreview = false;
        return super.mouseReleased(dmx, dmy, state);
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }

    @Override
    public void onGuiClosed() {
        SingleBlockConfig.save();
        preview.close();
        super.onGuiClosed();
    }
}
