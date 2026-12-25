package io.github.zgxhzhr.meowarchive.exporter.gui;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.core.SingleBlockConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.SingleBlockExporter;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockIconRenderer;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockRenderOptions;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.BlockPos;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 单方块渲染界面：左边实时预览，右边分页提供视角/外观/导出配置，底部一键出图。
 *
 * <p>入口：手持喵呜机中键点中方块；也可以用 /meowarchive entity 对准方块打开（方块优先于实体）。
 * 预览与导出都会读取方块状态和方块实体 NBT，因此告示牌文字、箱子朝向等都能还原。
 */
public final class BlockPreviewScreen extends GuiScreen {
    private static final int PAD = 12;
    /** 滑条行距：按可用高度在 18~24px 之间自适应。 */
    private int rowStep = 24;
    private static final int PREVIEW_TEX = 256;
    private static final String[] TABS = {"视角", "外观", "导出"};

    private final IBlockState state;
    private final BlockPos pos;
    private final NBTTagCompound blockEntityTag;
    private final String blockName;
    private final SingleBlockConfig cfg;
    private final PreviewTexture preview = new PreviewTexture();
    private final List<WoodSlider> sliders = new ArrayList<>();

    private int tab;
    private boolean dirty = true;
    private int previewFailures;
    private boolean exportPending;
    private boolean pendingRebuild;
    private String message = "拖动右侧滑条调整，满意后点“导出 PNG”";
    private int nextButtonId = 100;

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

    public BlockPreviewScreen(IBlockState state, BlockPos pos, NBTTagCompound blockEntityTag) {
        super();
        this.state = state;
        this.pos = pos;
        this.blockEntityTag = blockEntityTag;
        this.blockName = state == null ? "" : state.getBlock().getLocalizedName();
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
        buttonList.clear();
        sliders.clear();
        offsetXSlider = null;
        offsetYSlider = null;

        int tabW = (rightW - 8) / 3;
        for (int i = 0; i < TABS.length; i++) {
            final int index = i;
            String label = (tab == i ? "▸ " : "") + TABS[i];
            addButton(rightX + i * (tabW + 4), tabsY, tabW, 14, label, new Runnable() {
                @Override
                public void run() {
                    tab = index;
                    requestRebuild();
                }
            });
        }

        int y = contentTop;
        if (tab == 0) {
            addRowSlider(y, "水平角度", -180.0F, 180.0F, cfg.options.yaw,
                    v -> String.format(Locale.ROOT, "%.0f°", v),
                    v -> cfg.options.yaw = v);
            y += rowStep;
            addRowSlider(y, "俯仰", -90.0F, 90.0F, cfg.options.pitch,
                    v -> String.format(Locale.ROOT, "%.0f°", v),
                    v -> cfg.options.pitch = v);
            y += rowStep;
            addRowSlider(y, "缩放", 0.4F, 2.5F, cfg.options.zoom,
                    v -> String.format(Locale.ROOT, "%.2fx", v),
                    v -> cfg.options.zoom = v);
            y += rowStep;
            offsetXSlider = addRowSlider(y, "横向偏移", -0.4F, 0.4F, cfg.options.offsetX,
                    v -> String.format(Locale.ROOT, "%+.2f", v),
                    v -> cfg.options.offsetX = v);
            y += rowStep;
            offsetYSlider = addRowSlider(y, "纵向偏移", -0.4F, 0.4F, cfg.options.offsetY,
                    v -> String.format(Locale.ROOT, "%+.2f", v),
                    v -> cfg.options.offsetY = v);
        } else if (tab == 1) {
            addRowSlider(y, "亮度", 0.3F, 1.6F, cfg.options.brightness,
                    v -> String.format(Locale.ROOT, "%.2fx", v),
                    v -> cfg.options.brightness = v);
            y += rowStep;
            addButton(rightX, y, rightW, 18, "背景：" + backgroundLabel(), new Runnable() {
                @Override
                public void run() {
                    cycleBackground();
                    requestRebuild();
                }
            });
        } else {
            int half = (rightW - 8) / 2;
            addToggle(y, "32×32", cfg.sizes.contains(32), on -> toggleSize(32, on), rightX, half);
            addToggle(y, "128×128", cfg.sizes.contains(128), on -> toggleSize(128, on),
                    rightX + rightW - half, half);
            addToggle(y + rowStep, "256×256", cfg.sizes.contains(256), on -> toggleSize(256, on),
                    rightX, half);
            addToggle(y + rowStep, "512×512", cfg.sizes.contains(512), on -> toggleSize(512, on),
                    rightX + rightW - half, half);
            addButton(rightX, y + rowStep * 2, rightW, 18, "复制方块参数", new Runnable() {
                @Override
                public void run() {
                    copyParameter();
                }
            });
        }

        int gap = 6;
        int bw = Math.max(44, (panelW - PAD * 2 - gap * 3) / 4);
        addButton(panelX + PAD, actionY, bw, 16, "导出", new Runnable() {
            @Override
            public void run() {
                export();
            }
        });
        addButton(panelX + PAD + (bw + gap), actionY, bw, 16, "复制参数", new Runnable() {
            @Override
            public void run() {
                copyParameter();
            }
        });
        addButton(panelX + PAD + (bw + gap) * 2, actionY, bw, 16, "重置参数", new Runnable() {
            @Override
            public void run() {
                reset();
            }
        });
        addButton(panelX + PAD + (bw + gap) * 3, actionY, bw, 16, "关闭", new Runnable() {
            @Override
            public void run() {
                mc.displayGuiScreen(null);
            }
        });
    }

    private void addButton(int x, int y, int w, int h, String label, Runnable action) {
        buttonList.add(new WoodButton(nextButtonId++, x, y, w, h, label, action));
    }

    private WoodSlider addRowSlider(int y, String label, float min, float max, float value,
                                    java.util.function.Function<Float, String> format,
                                    java.util.function.Consumer<Float> apply) {
        WoodSlider slider = new WoodSlider(rightX, y, rightW, label, min, max, value, format,
                v -> {
                    apply.accept(v);
                    dirty = true;
                });
        sliders.add(slider);
        return slider;
    }

    private void addToggle(int y, String label, boolean on,
                           java.util.function.Consumer<Boolean> apply, int x, int w) {
        final boolean[] state = {on};
        final WoodButton[] holder = new WoodButton[1];
        WoodButton button = new WoodButton(nextButtonId++, x, y, w, 18, label, new Runnable() {
            @Override
            public void run() {
                state[0] = !state[0];
                holder[0].setChecked(state[0]);
                apply.accept(state[0]);
                dirty = true;
            }
        }).withCheckBox(on);
        holder[0] = button;
        buttonList.add(button);
    }

    private void toggleSize(int size, boolean on) {
        if (on) {
            if (!cfg.sizes.contains(size)) {
                cfg.sizes.add(size);
            }
        } else {
            cfg.sizes.remove(Integer.valueOf(size));
        }
        requestRebuild();
    }

    /** 按钮回调里不能直接重建控件表（正在遍历 buttonList），推迟到下一帧开头。 */
    private void requestRebuild() {
        pendingRebuild = true;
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
        requestRebuild();
    }

    private void export() {
        if (exportPending) {
            return;
        }
        // 离屏渲染只能在渲染帧内做：这里只排队，等下一次 render 时再执行
        exportPending = true;
        message = "正在导出…";
    }

    private void copyParameter() {
        setClipboardString(SingleBlockExporter.commandBlock(state, blockEntityTag));
        message = "已复制方块参数（/setblock 语法：id+数字 metadata，NBT 前需 replace；/fill 不支持 NBT）";
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        if (pendingRebuild) {
            pendingRebuild = false;
            buildWidgets();
        }
        MeowArchiveStyle.fill(0, 0, width, height, MeowArchiveStyle.SCREEN_BG);
        MeowArchiveStyle.panel(panelX, panelY, panelW, panelH);

        String title = "方块：" + MeowArchiveStyle.clamp(fontRendererObj, blockName, panelW - 80);
        MeowArchiveStyle.centered(fontRendererObj, title, panelX + panelW / 2, panelY + 5,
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
            Gui.drawModalRectWithCustomSizedTexture(previewX, previewY, 0, 0, previewBox, previewBox,
                    tex, tex);
        } else {
            MeowArchiveStyle.centered(fontRendererObj, "渲染中…", previewX + previewBox / 2,
                    previewY + previewBox / 2 - 4, MeowArchiveStyle.SUBTEXT_COLOR);
        }

        String blockId = SingleBlockExporter.blockId(state.getBlock());
        fontRendererObj.drawString(MeowArchiveStyle.clamp(fontRendererObj, blockId, previewBox),
                previewX, previewY + previewBox + 3, MeowArchiveStyle.SUBTEXT_COLOR, false);
        String nbt = blockEntityTag == null || blockEntityTag.hasNoTags()
                ? "方块实体：无"
                : "方块实体：有（" + blockEntityTag.getKeySet().size() + " 项 NBT）";
        fontRendererObj.drawString(MeowArchiveStyle.clamp(fontRendererObj, nbt, previewBox),
                previewX, previewY + previewBox + 12, MeowArchiveStyle.SUBTEXT_COLOR, false);
        String coord = "坐标：" + pos.getX() + ", " + pos.getY() + ", " + pos.getZ();
        fontRendererObj.drawString(MeowArchiveStyle.clamp(fontRendererObj, coord, previewBox),
                previewX, previewY + previewBox + 21, MeowArchiveStyle.SUBTEXT_COLOR, false);

        if (tab == 2) {
            int hintW = Math.max(40, panelX + panelW - PAD - rightX);
            fontRendererObj.drawString(MeowArchiveStyle.clamp(fontRendererObj,
                            "导出 PNG + SNBT；复制参数为 /setblock 语法（id+metadata，NBT 前需 replace）",
                            hintW), rightX, contentTop + rowStep * 3 + 4,
                    MeowArchiveStyle.SUBTEXT_COLOR, false);
        }

        fontRendererObj.drawString(MeowArchiveStyle.clamp(fontRendererObj, message, panelW - PAD * 2),
                panelX + PAD, statusY, MeowArchiveStyle.ACCENT, false);

        super.drawScreen(mouseX, mouseY, partialTicks);
        for (WoodSlider slider : sliders) {
            slider.draw(mc, mouseX, mouseY);
        }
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
            message = "拖动右侧滑条调整，满意后点“导出 PNG”";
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

    @Override
    protected void mouseClicked(int mouseX, int mouseY, int mouseButton) throws java.io.IOException {
        if (mouseButton == 0 && MeowArchiveStyle.inRect(previewX, previewY, previewBox, previewBox,
                mouseX, mouseY)) {
            draggingPreview = true;
            dragStartX = mouseX;
            dragStartY = mouseY;
            dragStartOffsetX = cfg.options.offsetX;
            dragStartOffsetY = cfg.options.offsetY;
            return;
        }
        if (mouseButton == 0) {
            for (WoodSlider slider : sliders) {
                if (slider.mousePressed(mouseX, mouseY)) {
                    return;
                }
            }
        }
        super.mouseClicked(mouseX, mouseY, mouseButton);
    }

    @Override
    protected void mouseClickMove(int mouseX, int mouseY, int clickedMouseButton,
                                  long timeSinceLastClick) {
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
            return;
        }
        if (clickedMouseButton == 0) {
            for (WoodSlider slider : sliders) {
                slider.mouseDragged(mouseX);
            }
        }
        super.mouseClickMove(mouseX, mouseY, clickedMouseButton, timeSinceLastClick);
    }

    @Override
    protected void mouseReleased(int mouseX, int mouseY, int state) {
        draggingPreview = false;
        for (WoodSlider slider : sliders) {
            slider.mouseReleased();
        }
        super.mouseReleased(mouseX, mouseY, state);
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    @Override
    public void onGuiClosed() {
        SingleBlockConfig.save();
        preview.close();
        super.onGuiClosed();
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }
}
