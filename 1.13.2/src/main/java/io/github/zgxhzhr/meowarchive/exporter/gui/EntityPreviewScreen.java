package io.github.zgxhzhr.meowarchive.exporter.gui;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.core.SingleEntityConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.SingleEntityExporter;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityIconRenderer;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityRenderOptions;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.text.ITextComponent;

import java.awt.image.BufferedImage;
import java.util.Locale;

/**
 * 单实体渲染界面：左边实时预览，右边分页提供视角/外观/导出配置，底部一键出图。
 *
 * <p>入口：手持喵呜机中键点中实体；也可以用 /meowarchive entity 对准实体打开。
 * 1.13.2 的 GUI 没有 PoseStack，绘制全部走固定管线。
 */
public final class EntityPreviewScreen extends GuiScreen {
    private static final int PAD = 12;
    private static final int ROW_STEP = 24;
    private static final int PREVIEW_TEX = 256;
    private static final String[] TABS = {"视角", "外观", "导出"};
    private static final int[] SIZES = {32, 128, 256, 512};

    private final Entity live;
    private final EntityType<?> type;
    private final ITextComponent entityName;
    private final SingleEntityConfig cfg;
    private final PreviewTexture preview = new PreviewTexture();

    private Entity posed;
    private int tab;
    private boolean dirty = true;
    /** 按钮回调里直接重建控件会破坏 GuiScreen 正在遍历的 children，延迟到下一帧开始处。 */
    private boolean rebuildPending;
    private int previewFailures;
    private boolean exportPending;
    private String message = "拖动右侧滑条调整，满意后点“导出 PNG”";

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
    private int nextId;

    public EntityPreviewScreen(Entity source) {
        super();
        this.live = source;
        this.type = source.getType();
        this.entityName = source.getDisplayName();
        this.cfg = SingleEntityConfig.get();
    }

    @Override
    protected void initGui() {
        panelW = Math.min(620, Math.max(280, width - 20));
        panelH = Math.min(330, Math.max(190, height - 20));
        panelX = (width - panelW) / 2;
        panelY = (height - panelH) / 2;

        previewBox = Math.max(84, Math.min(200, Math.min(panelH - 96, (int) (panelW * 0.38F))));
        previewX = panelX + PAD;
        previewY = panelY + 30;

        rightX = previewX + previewBox + 14;
        rightW = Math.max(120, panelX + panelW - PAD - rightX);
        tabsY = panelY + 30;
        contentTop = tabsY + 24;
        statusY = panelY + panelH - 42;
        actionY = panelY + panelH - 24;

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
            addButton(new WoodButton(nextId++, rightX + i * (tabW + 4), tabsY, tabW, 18,
                    label, new Runnable() {
                @Override
                public void run() {
                    tab = index;
                    requestRebuild();
                }
            }));
        }

        int y = contentTop;
        if (tab == 0) {
            addRowSlider(y, "水平角度", -180.0F, 180.0F,
                    cfg.options.yaw == null ? 30.0F : cfg.options.yaw,
                    new Fmt() {
                        public String format(float v) {
                            return String.format(Locale.ROOT, "%.0f°", v);
                        }
                    },
                    new Apply() {
                        public void apply(float v) {
                            cfg.options.yaw = v;
                        }
                    });
            y += ROW_STEP;
            addRowSlider(y, "头部角度", -180.0F, 180.0F,
                    cfg.options.headYaw == null
                            ? (cfg.options.yaw == null ? 30.0F : cfg.options.yaw)
                            : cfg.options.headYaw,
                    new Fmt() {
                        public String format(float v) {
                            return String.format(Locale.ROOT, "%.0f°", v);
                        }
                    },
                    new Apply() {
                        public void apply(float v) {
                            cfg.options.headYaw = v;
                        }
                    });
            y += ROW_STEP;
            addRowSlider(y, "俯仰", -60.0F, 60.0F, cfg.options.pitch,
                    new Fmt() {
                        public String format(float v) {
                            return String.format(Locale.ROOT, "%.0f°", v);
                        }
                    },
                    new Apply() {
                        public void apply(float v) {
                            cfg.options.pitch = v;
                        }
                    });
            y += ROW_STEP;
            addRowSlider(y, "缩放", 0.4F, 2.5F, cfg.options.zoom,
                    new Fmt() {
                        public String format(float v) {
                            return String.format(Locale.ROOT, "%.2fx", v);
                        }
                    },
                    new Apply() {
                        public void apply(float v) {
                            cfg.options.zoom = v;
                        }
                    });
            y += ROW_STEP;
            offsetXSlider = addRowSlider(y, "横向偏移", -0.4F, 0.4F, cfg.options.offsetX,
                    new Fmt() {
                        public String format(float v) {
                            return String.format(Locale.ROOT, "%+.2f", v);
                        }
                    },
                    new Apply() {
                        public void apply(float v) {
                            cfg.options.offsetX = v;
                        }
                    });
            y += ROW_STEP;
            offsetYSlider = addRowSlider(y, "纵向偏移", -0.4F, 0.4F, cfg.options.offsetY,
                    new Fmt() {
                        public String format(float v) {
                            return String.format(Locale.ROOT, "%+.2f", v);
                        }
                    },
                    new Apply() {
                        public void apply(float v) {
                            cfg.options.offsetY = v;
                        }
                    });
        } else if (tab == 1) {
            addRowSlider(y, "亮度", 0.3F, 1.6F, cfg.options.brightness,
                    new Fmt() {
                        public String format(float v) {
                            return String.format(Locale.ROOT, "%.2fx", v);
                        }
                    },
                    new Apply() {
                        public void apply(float v) {
                            cfg.options.brightness = v;
                        }
                    });
            y += ROW_STEP;
            addRowSlider(y, "姿态帧", 0.0F, 80.0F, cfg.options.tick,
                    new Fmt() {
                        public String format(float v) {
                            return String.format(Locale.ROOT, "%.0f", v);
                        }
                    },
                    new Apply() {
                        public void apply(float v) {
                            cfg.options.tick = Math.round(v);
                        }
                    });
            y += ROW_STEP;
            addToggle(y, "脚下阴影", cfg.options.shadow, new BoolApply() {
                public void accept(boolean on) {
                    cfg.options.shadow = on;
                }
            });
            y += ROW_STEP;
            addButton(new WoodButton(nextId++, rightX, y, rightW, 20,
                    "背景：" + backgroundLabel(), new Runnable() {
                @Override
                public void run() {
                    cycleBackground();
                    requestRebuild();
                }
            }));
        } else {
            int half = (rightW - 8) / 2;
            addSizeToggle(y, "32×32", 32, rightX, half);
            addSizeToggle(y, "128×128", 128, rightX + rightW - half, half);
            addSizeToggle(y + ROW_STEP, "256×256", 256, rightX, half);
            addSizeToggle(y + ROW_STEP, "512×512", 512, rightX + rightW - half, half);
            addToggle(y + ROW_STEP * 2, "使用现场实体", cfg.useLiveEntity, new BoolApply() {
                public void accept(boolean on) {
                    cfg.useLiveEntity = on;
                    posed = null;
                    dirty = true;
                }
            });
        }

        int gap = 6;
        int bw = Math.max(48, (panelW - PAD * 2 - gap * 2) / 3);
        addButton(new WoodButton(nextId++, panelX + PAD, actionY, bw, 20, "导出 PNG", new Runnable() {
            @Override
            public void run() {
                export();
            }
        }));
        addButton(new WoodButton(nextId++, panelX + PAD + bw + gap, actionY, bw, 20, "重置参数", new Runnable() {
            @Override
            public void run() {
                reset();
            }
        }));
        addButton(new WoodButton(nextId++, panelX + PAD + (bw + gap) * 2, actionY, bw, 20, "关闭", new Runnable() {
            @Override
            public void run() {
                mc.displayGuiScreen(null);
            }
        }));
    }

    private WoodSlider addRowSlider(int y, String label, float min, float max, float value,
                                    final Fmt format, final Apply apply) {
        WoodSlider slider = new WoodSlider(rightX, y, rightW, label, min, max, value,
                new java.util.function.Function<Float, String>() {
                    @Override
                    public String apply(Float v) {
                        return format.format(v);
                    }
                }, new java.util.function.Consumer<Float>() {
            @Override
            public void accept(Float v) {
                apply.apply(v);
                dirty = true;
            }
        });
        addButton(slider);
        return slider;
    }

    private void addSizeToggle(int y, String label, final int size, int x, int w) {
        addToggle(y, label, cfg.sizes.contains(size), new BoolApply() {
            public void accept(boolean on) {
                toggleSize(size, on);
            }
        }, x, w);
    }

    private void addToggle(int y, String label, boolean on, final BoolApply apply) {
        addToggle(y, label, on, apply, rightX, rightW);
    }

    private void addToggle(int y, String label, boolean on, final BoolApply apply, int x, int w) {
        final boolean[] state = {on};
        final WoodButton[] holder = new WoodButton[1];
        WoodButton button = new WoodButton(nextId++, x, y, w, 20, label, new Runnable() {
            @Override
            public void run() {
                state[0] = !state[0];
                holder[0].setChecked(state[0]);
                apply.accept(state[0]);
                dirty = true;
            }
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
        requestRebuild();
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

    private void requestRebuild() {
        rebuildPending = true;
        dirty = true;
    }

    private void reset() {
        cfg.options = new EntityRenderOptions();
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

    /**
     * 预览和导出共用同一份“冻结”实体：现场模式拷 NBT 复制一份，默认模式按类型新建。
     * 这样两次渲染之间不会因为生物动画（史莱姆挤压、手臂摆动）而变形，位置也就对得上了。
     */
    private Entity currentEntity() {
        if (posed != null) {
            return posed;
        }
        Entity built = null;
        if (cfg.useLiveEntity) {
            built = SingleEntityExporter.copyOf(live);
        }
        if (built == null && mc != null && mc.world != null) {
            try {
                built = type.create(mc.world);
            } catch (Throwable ignored) {
                built = null;
            }
        }
        posed = built == null ? live : built;
        return posed;
    }

    @Override
    public void render(int mouseX, int mouseY, float partialTicks) {
        if (rebuildPending) {
            rebuildPending = false;
            buildWidgets();
        }
        MeowArchiveStyle.fill(0, 0, width, height, MeowArchiveStyle.SCREEN_BG);
        MeowArchiveStyle.panel(panelX, panelY, panelW, panelH);

        String title = "实体：" + MeowArchiveStyle.clamp(fontRenderer,
                entityName.getUnformattedComponentText(), panelW - 80);
        MeowArchiveStyle.centered(fontRenderer, title, panelX + panelW / 2, panelY + 9,
                MeowArchiveStyle.HEADER_COLOR);
        MeowArchiveStyle.separator(panelX + 10, panelX + panelW - 10, panelY + 24);

        MeowArchiveStyle.fill(previewX, previewY, previewX + previewBox, previewY + previewBox,
                MeowArchiveStyle.LIST_BG);
        MeowArchiveStyle.outline(previewX, previewY, previewBox, previewBox, 0x558B5A2B);
        if (dirty && refreshPreview()) {
            dirty = false;
        }
        if (exportPending) {
            exportPending = false;
            SingleEntityConfig.save();
            message = SingleEntityExporter.export(currentEntity(), cfg.options, cfg.sizes);
        }
        if (preview.ready()) {
            int tex = preview.size();
            Gui.drawModalRectWithCustomSizedTexture(previewX, previewY, 0.0F, 0.0F,
                    previewBox, previewBox, (float) tex, (float) tex);
        } else {
            MeowArchiveStyle.centered(fontRenderer, "渲染中…", previewX + previewBox / 2,
                    previewY + previewBox / 2 - 4, MeowArchiveStyle.SUBTEXT_COLOR);
        }

        ResourceLocation typeId = type.getRegistryName();
        String idText = typeId == null ? type.getTranslationKey() : typeId.toString();
        fontRenderer.drawString(MeowArchiveStyle.clamp(fontRenderer, idText, previewBox),
                previewX, previewY + previewBox + 5, MeowArchiveStyle.SUBTEXT_COLOR);
        String source = cfg.useLiveEntity ? "来源：现场实体" : "来源：默认实体";
        fontRenderer.drawString(source, previewX, previewY + previewBox + 16,
                MeowArchiveStyle.SUBTEXT_COLOR);
        fontRenderer.drawString("拖动预览可调整偏移", previewX, previewY + previewBox + 27,
                MeowArchiveStyle.SUBTEXT_COLOR);

        fontRenderer.drawString(MeowArchiveStyle.clamp(fontRenderer, message, panelW - PAD * 2),
                panelX + PAD, statusY, MeowArchiveStyle.ACCENT);

        super.render(mouseX, mouseY, partialTicks);
    }

    /**
     * 返回 true 表示这一轮刷新已经结束；返回 false 时保持 dirty，下一帧继续重试。
     * 打开界面的第一帧离屏缓冲偶尔还没准备好，只试一次会让预览一直停在透明状态。
     */
    private boolean refreshPreview() {
        // 上次连续失败已经放弃，这次是用户改了参数重新触发，给一轮新的重试预算
        if (previewFailures >= 40) {
            previewFailures = 0;
        }
        Entity entity = currentEntity();
        if (entity == null) {
            return true;
        }
        BufferedImage image = EntityIconRenderer.render(entity, PREVIEW_TEX, cfg.options);
        if (image != null) {
            preview.update(image);
            previewFailures = 0;
            message = "拖动右侧滑条调整，满意后点“导出 PNG”";
            return true;
        }
        if (++previewFailures == 1) {
            ExporterLog.LOG.warn("单实体预览渲染为空，稍后重试：{}", entity.getType());
        }
        if (previewFailures >= 40) {
            message = "预览渲染失败（详见日志）";
            return true;
        }
        message = "预览渲染中…";
        return false;
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0 && MeowArchiveStyle.inRect(previewX, previewY, previewBox, previewBox,
                mouseX, mouseY)) {
            draggingPreview = true;
            dragStartX = mouseX;
            dragStartY = mouseY;
            dragStartOffsetX = cfg.options.offsetX;
            dragStartOffsetY = cfg.options.offsetY;
            return true;
        }
        // 1.13.2 的 GuiScreen 不一定把拖动事件派发给按钮，这里接管滑条
        if (button == 0) {
            if (offsetXSlider != null && offsetXSlider.contains(mouseX, mouseY)) {
                offsetXSlider.beginDrag(mouseX);
                return true;
            }
            if (offsetYSlider != null && offsetYSlider.contains(mouseX, mouseY)) {
                offsetYSlider.beginDrag(mouseX);
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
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
        if (offsetXSlider != null && offsetXSlider.dragTo(mouseX)) {
            return true;
        }
        if (offsetYSlider != null && offsetYSlider.dragTo(mouseX)) {
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        draggingPreview = false;
        return super.mouseReleased(mouseX, mouseY, button);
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
        SingleEntityConfig.save();
        preview.close();
        super.onGuiClosed();
    }

    private interface Fmt {
        String format(float value);
    }

    private interface Apply {
        void apply(float value);
    }

    private interface BoolApply {
        void accept(boolean value);
    }
}
