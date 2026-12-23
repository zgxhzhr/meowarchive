package io.github.zgxhzhr.meowarchive.exporter.gui;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.core.SingleBlockConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.SingleBlockExporter;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockIconRenderer;
import io.github.zgxhzhr.meowarchive.exporter.render.BlockRenderOptions;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.state.BlockState;

import java.awt.image.BufferedImage;
import java.util.Locale;

/**
 * 单方块渲染界面：左边实时预览，右边提供视角/外观/导出配置，底部一键出图。
 *
 * <p>入口：手持喵呜机中键点中方块；也可以用 /meowarchive entity 对准方块打开（方块优先于实体）。
 * 预览与导出都会读取方块状态和方块实体 NBT，因此告示牌文字、箱子朝向等都能还原。
 */
public final class BlockPreviewScreen extends Screen {
    private static final int PAD = 12;
    private static final int ROW_STEP = 24;
    private static final int PREVIEW_TEX = 256;
    private static final String[] TABS = {"视角", "外观", "导出"};

    private final BlockState state;
    private final BlockPos pos;
    private final CompoundTag blockEntityTag;
    private final Component blockName;
    private final SingleBlockConfig cfg;
    private final PreviewTexture preview = new PreviewTexture();

    private int tab;
    private boolean dirty = true;
    private int previewFailures;
    private boolean exportPending;
    private volatile boolean renderPending;
    private volatile BufferedImage pendingImage;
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

    public BlockPreviewScreen(BlockState state, BlockPos pos, CompoundTag blockEntityTag) {
        super(Component.literal("方块单独渲染"));
        this.state = state;
        this.pos = pos;
        this.blockEntityTag = blockEntityTag;
        this.blockName = state.getBlock().getName();
        this.cfg = SingleBlockConfig.get();
    }

    @Override
    protected void init() {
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
        clearWidgets();
        offsetXSlider = null;
        offsetYSlider = null;

        int tabW = (rightW - 8) / 3;
        for (int i = 0; i < TABS.length; i++) {
            int index = i;
            String label = (tab == i ? "▸ " : "") + TABS[i];
            addRenderableWidget(new WoodButton(rightX + i * (tabW + 4), tabsY, tabW, 14,
                    Component.literal(label), () -> {
                tab = index;
                buildWidgets();
            }));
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
            addRenderableWidget(new WoodButton(rightX, y, rightW, 18,
                    Component.literal("背景：" + backgroundLabel()), () -> {
                cycleBackground();
                buildWidgets();
            }));
        } else {
            int half = (rightW - 8) / 2;
            addToggle(y, "32×32", cfg.sizes.contains(32), on -> toggleSize(32, on), rightX, half);
            addToggle(y, "128×128", cfg.sizes.contains(128), on -> toggleSize(128, on),
                    rightX + rightW - half, half);
            addToggle(y + rowStep, "256×256", cfg.sizes.contains(256), on -> toggleSize(256, on),
                    rightX, half);
            addToggle(y + rowStep, "512×512", cfg.sizes.contains(512), on -> toggleSize(512, on),
                    rightX + rightW - half, half);
            addWidgetCopyNbt(y + rowStep * 2);
        }

        int gap = 6;
        int bw = Math.max(44, (panelW - PAD * 2 - gap * 3) / 4);
        addRenderableWidget(new WoodButton(panelX + PAD, actionY, bw, 16,
                Component.literal("导出"), this::export));
        addRenderableWidget(new WoodButton(panelX + PAD + (bw + gap), actionY, bw, 16,
                Component.literal("复制参数"), this::copyNbt));
        addRenderableWidget(new WoodButton(panelX + PAD + (bw + gap) * 2, actionY, bw, 16,
                Component.literal("重置参数"), this::reset));
        addRenderableWidget(new WoodButton(panelX + PAD + (bw + gap) * 3, actionY, bw, 16,
                Component.literal("关闭"), this::onClose));
    }

    private void addWidgetCopyNbt(int y) {
        addRenderableWidget(new WoodButton(rightX, y, rightW, 18,
                Component.literal("复制方块参数"), this::copyNbt));
    }

    private WoodSlider addRowSlider(int y, String label, float min, float max, float value,
                                    java.util.function.Function<Float, String> format,
                                    java.util.function.Consumer<Float> apply) {
        WoodSlider slider = new WoodSlider(rightX, y, rightW, Component.literal(label), min, max, value,
                format, v -> {
            apply.accept(v);
            dirty = true;
        });
        addRenderableWidget(slider);
        return slider;
    }

    private void addToggle(int y, String label, boolean on, java.util.function.Consumer<Boolean> apply,
                           int x, int w) {
        boolean[] state = {on};
        WoodButton[] holder = new WoodButton[1];
        WoodButton button = new WoodButton(x, y, w, 20, Component.literal(label), () -> {
            state[0] = !state[0];
            holder[0].setChecked(state[0]);
            apply.accept(state[0]);
            dirty = true;
        }).withCheckBox(on);
        holder[0] = button;
        addRenderableWidget(button);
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
        return switch (cfg.options.background) {
            case 0xFFFFFFFF -> "白色";
            case 0xFF282018 -> "木色";
            case 0xFF00FF00 -> "绿幕";
            default -> "深灰";
        };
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
        // 离屏渲染只能在渲染帧内做：这里只排队，等下一次 render 时再执行
        exportPending = true;
        message = "正在导出…";
    }

    private void copyNbt() {
        Minecraft.getInstance().keyboardHandler.setClipboard(
                SingleBlockExporter.commandBlock(state, blockEntityTag));
        message = "已复制方块参数，可直接粘贴到 /setblock 或 /fill";
    }

    @Override
    public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        // 纯色底，避免世界画面透上来
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, width, height, MeowArchiveStyle.SCREEN_BG);
        MeowArchiveStyle.panel(graphics, panelX, panelY, panelW, panelH);

        Font font = this.font;
        String title = "方块：" + MeowArchiveStyle.clamp(font, blockName.getString(), panelW - 80);
        MeowArchiveStyle.centered(graphics, font, title, panelX + panelW / 2, panelY + 5,
                MeowArchiveStyle.HEADER_COLOR);
        MeowArchiveStyle.separator(graphics, panelX + 10, panelX + panelW - 10, panelY + 18);

        graphics.fill(previewX - 1, previewY - 1, previewX + previewBox + 1,
                previewY + previewBox + 1, MeowArchiveStyle.LIST_BORDER);
        graphics.fill(previewX, previewY, previewX + previewBox, previewY + previewBox,
                MeowArchiveStyle.LIST_BG);
        graphics.submitOutline(previewX, previewY, previewBox, previewBox, 0x558B5A2B);

        if (pendingImage != null) {
            preview.update(pendingImage);
            pendingImage = null;
        }
        if (dirty) {
            refreshPreview();
        }
        if (exportPending) {
            exportPending = false;
            SingleBlockConfig.save();
            SingleBlockExporter.exportAsync(state, pos, blockEntityTag, cfg.options, cfg.sizes,
                    result -> message = result);
        }
        if (preview.ready()) {
            graphics.blit(preview.id(), previewX, previewY, previewX + previewBox, previewY + previewBox,
                    0.0F, 1.0F, 0.0F, 1.0F);
        } else {
            MeowArchiveStyle.centered(graphics, font, "渲染中…", previewX + previewBox / 2,
                    previewY + previewBox / 2 - 4, MeowArchiveStyle.SUBTEXT_COLOR);
        }

        String blockId = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        graphics.drawString(font, MeowArchiveStyle.clamp(font, blockId, previewBox),
                previewX, previewY + previewBox + 3, MeowArchiveStyle.SUBTEXT_COLOR, false);
        String nbt = blockEntityTag == null || blockEntityTag.isEmpty()
                ? "方块实体：无"
                : "方块实体：有（" + blockEntityTag.size() + " 项 NBT）";
        graphics.drawString(font, MeowArchiveStyle.clamp(font, nbt, previewBox), previewX,
                previewY + previewBox + 12, MeowArchiveStyle.SUBTEXT_COLOR, false);
        String coord = "坐标：" + pos.getX() + ", " + pos.getY() + ", " + pos.getZ();
        graphics.drawString(font, MeowArchiveStyle.clamp(font, coord, previewBox),
                previewX, previewY + previewBox + 21, MeowArchiveStyle.SUBTEXT_COLOR, false);

        if (tab == 2) {
            int hintW = Math.max(40, panelX + panelW - PAD - rightX);
            graphics.drawString(font, MeowArchiveStyle.clamp(font,
                            "导出 PNG + NBT；复制的参数可直接用于 /fill", hintW),
                    rightX, contentTop + rowStep * 3 + 4, MeowArchiveStyle.SUBTEXT_COLOR, false);
        }

        graphics.drawString(font, MeowArchiveStyle.clamp(font, message, panelW - PAD * 2),
                panelX + PAD, statusY, MeowArchiveStyle.ACCENT, false);

        super.render(graphics, mouseX, mouseY, partialTick);
    }

    /** 离屏渲染是异步的：发起后先把 dirty 清掉，失败时再标回，避免每帧重复提交任务。 */
    private void refreshPreview() {
        if (renderPending) {
            return;
        }
        // 上一次连续失败已经放弃，这次是用户改了参数重新触发，给一轮新的重试预算
        if (previewFailures >= 40) {
            previewFailures = 0;
        }
        dirty = false;
        renderPending = true;
        BlockIconRenderer.renderAsync(state, pos, blockEntityTag, PREVIEW_TEX, cfg.options, image -> {
            renderPending = false;
            if (image != null) {
                pendingImage = image;
                previewFailures = 0;
                message = "拖动右侧滑条调整，满意后点“导出”";
            } else if (++previewFailures < 40) {
                // 打开界面的第一帧离屏缓冲偶尔还没准备好，下一帧再试，避免预览一直停在透明状态
                message = "预览渲染中…";
                dirty = true;
            } else {
                message = "预览渲染失败（详见日志）";
                ExporterLog.LOG.warn("单方块预览渲染为空：{}", state);
            }
        });
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (event.button() == 0 && MeowArchiveStyle.inRect(previewX, previewY, previewBox, previewBox,
                event.x(), event.y())) {
            draggingPreview = true;
            dragStartX = event.x();
            dragStartY = event.y();
            dragStartOffsetX = cfg.options.offsetX;
            dragStartOffsetY = cfg.options.offsetY;
            return true;
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        if (draggingPreview) {
            double box = Math.max(1, previewBox);
            float dx = (float) ((event.x() - dragStartX) / box);
            float dy = (float) ((event.y() - dragStartY) / box);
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
        return super.mouseDragged(event, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        draggingPreview = false;
        return super.mouseReleased(event);
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        SingleBlockConfig.save();
        preview.close();
        super.onClose();
    }
}
