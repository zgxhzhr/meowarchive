package io.github.zgxhzhr.meowarchive.exporter.gui;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.core.SingleEntityConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.SingleEntityExporter;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityIconRenderer;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityRenderOptions;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.TagValueOutput;

import java.awt.image.BufferedImage;
import java.util.Locale;
import java.util.UUID;

/**
 * 单实体渲染界面：左边实时预览，右边分页提供视角/外观/导出配置，底部一键出图。
 *
 * <p>入口：手持喵呜机中键点中实体；也可以用 /meowarchive entity 对准实体打开。
 */
public final class EntityPreviewScreen extends Screen {
    private static final int PAD = 12;
    private static final int ROW_STEP = 24;
    private static final int PREVIEW_TEX = 256;
    private static final String[] TABS = {"视角", "外观", "导出"};
    private static final int[] SIZES = {32, 128, 256, 512};

    private final Entity live;
    private final EntityType<?> type;
    private final Component entityName;
    private final SingleEntityConfig cfg;
    private final PreviewTexture preview = new PreviewTexture();

    private Entity posed;
    private int tab;
    private boolean dirty = true;
    private int previewFailures;
    private boolean exportPending;
    private volatile boolean renderPending;
    private volatile BufferedImage pendingImage;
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
    private int toolsY;
    private int tabsY;
    private int contentTop;
    private int statusY;
    private int actionY;
    private int rowStep = 24;

    public EntityPreviewScreen(Entity source) {
        super(Component.literal("实体单独渲染"));
        this.live = source;
        this.type = source.getType();
        this.entityName = source.getDisplayName();
        this.cfg = SingleEntityConfig.get();
    }

    @Override
    protected void init() {
        panelW = Math.min(620, Math.max(260, width - 12));
        panelH = Math.min(360, Math.max(170, height - 8));
        panelX = (width - panelW) / 2;
        panelY = (height - panelH) / 2;

        previewX = panelX + PAD;
        previewY = panelY + 21;
        toolsY = panelY + 20;
        tabsY = toolsY + 16 + 3;
        contentTop = tabsY + 14 + 3;
        actionY = panelY + panelH - 5 - 16;
        statusY = actionY - 11;
        int contentBottom = statusY - 3;
        rowStep = Math.max(18, Math.min(24, Math.max(18, contentBottom - contentTop) / 6));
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

        // 工具行：直接作用于现场真实实体，与下面三个分页不是同级
        int toolW = (rightW - 8) / 2;
        addRenderableWidget(new WoodButton(rightX, toolsY, toolW, 16,
                Component.literal("清理生物AI"), this::clearLiveAi));
        addRenderableWidget(new WoodButton(rightX + toolW + 8, toolsY, toolW, 16,
                Component.literal("复制生物NBT"), this::copyEntityNbt));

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
            addRowSlider(y, "水平角度", -180.0F, 180.0F,
                    cfg.options.yaw == null ? 30.0F : cfg.options.yaw,
                    v -> String.format(Locale.ROOT, "%.0f°", v),
                    v -> cfg.options.yaw = v);
            y += rowStep;
            addRowSlider(y, "头部角度", -180.0F, 180.0F,
                    cfg.options.headYaw == null
                            ? (cfg.options.yaw == null ? 30.0F : cfg.options.yaw)
                            : cfg.options.headYaw,
                    v -> String.format(Locale.ROOT, "%.0f°", v),
                    v -> cfg.options.headYaw = v);
            y += rowStep;
            addRowSlider(y, "俯仰", -60.0F, 60.0F, cfg.options.pitch,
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
            addRowSlider(y, "姿态帧", 0.0F, 80.0F, cfg.options.tick,
                    v -> String.format(Locale.ROOT, "%.0f", v),
                    v -> cfg.options.tick = Math.round(v));
            y += rowStep;
            addToggle(y, "脚下阴影", cfg.options.shadow, on -> cfg.options.shadow = on);
            y += rowStep;
            addRenderableWidget(new WoodButton(rightX, y, rightW, 20,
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
        }

        int gap = 6;
        int bw = Math.max(48, (panelW - PAD * 2 - gap * 2) / 3);
        addRenderableWidget(new WoodButton(panelX + PAD, actionY, bw, 16,
                Component.literal("导出 PNG"), this::export));
        addRenderableWidget(new WoodButton(panelX + PAD + bw + gap, actionY, bw, 16,
                Component.literal("重置参数"), this::reset));
        addRenderableWidget(new WoodButton(panelX + PAD + (bw + gap) * 2, actionY, bw, 16,
                Component.literal("关闭"), this::onClose));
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

    private void addToggle(int y, String label, boolean on, java.util.function.Consumer<Boolean> apply) {
        addToggle(y, label, on, apply, rightX, rightW);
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
        cfg.options = new EntityRenderOptions();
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

    /**
     * 单实体渲染统一走 A 方案：直接渲染世界里那只真实实体。
     * 它带着服务端同步来的真实状态（例如要等出场动画结束才显形的模型），
     * 代价是姿势受 AI 影响，需要固定姿势时先点“清理生物AI”。
     */
    private Entity currentEntity() {
        if (!live.isRemoved()) {
            return live;
        }
        // 现场实体已被移除时才退回裸建，至少还能出一张默认姿势
        if (posed == null && minecraft != null && minecraft.level != null) {
            try {
                posed = type.create(minecraft.level, EntitySpawnReason.COMMAND);
            } catch (Throwable ignored) {
                posed = null;
            }
        }
        return posed;
    }

    /** 停用现场实体的 AI、清空目标并站定，避免“现场渲染”时姿势乱动。 */
    private void clearLiveAi() {
        if (!(live instanceof Mob clientMob)) {
            message = "该实体不是生物，没有可清理的 AI";
            return;
        }
        // 客户端的 noAi 只是本地字段，AI/寻路由服务端推进，必须让集成服务端那只实体也停手；
        // 否则服务端继续发位置包，画面上看起来就像“AI 没清理掉”。
        clientMob.setNoAi(true);
        clientMob.setTarget(null);
        clientMob.getNavigation().stop();
        clientMob.setDeltaMovement(0.0, 0.0, 0.0);
        Minecraft mc = Minecraft.getInstance();
        MinecraftServer server = mc.getSingleplayerServer();
        if (server == null) {
            message = "只能在单人/集成服务器里清理生物 AI";
            return;
        }
        UUID id = live.getUUID();
        ResourceKey<Level> dim = live.level().dimension();
        server.execute(() -> {
            ServerLevel level = server.getLevel(dim);
            Entity target = level == null ? null : level.getEntity(id);
            if (target instanceof Mob mob) {
                mob.setNoAi(true);
                mob.setTarget(null);
                mob.getNavigation().stop();
                mob.setDeltaMovement(0.0, 0.0, 0.0);
            }
        });
        dirty = true;
        message = "已停用该生物的 AI 与目标";
    }

    /** 把现场实体的 NBT（SNBT 文本）复制到剪贴板，便于排查模型不显形之类的问题。 */
    private void copyEntityNbt() {
        try {
            TagValueOutput output = TagValueOutput.createWithoutContext(ProblemReporter.DISCARDING);
            live.saveWithoutId(output);
            String snbt = output.buildResult().toString();
            Minecraft.getInstance().keyboardHandler.setClipboard(snbt);
            message = "已复制实体 NBT（" + snbt.length() + " 字符）";
        } catch (Throwable t) {
            message = "复制实体 NBT 失败：" + t;
        }
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics) {
        // 纯色底，避免世界画面透上来
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        int mouseX = graphics.mouseX();
        int mouseY = graphics.mouseY();
        graphics.fill(0, 0, width, height, MeowArchiveStyle.SCREEN_BG);
        MeowArchiveStyle.panel(graphics, panelX, panelY, panelW, panelH);

        Font font = this.font;
        String title = "实体：" + MeowArchiveStyle.clamp(font, entityName.getString(), panelW - 80);
        MeowArchiveStyle.centered(graphics, font, title, panelX + panelW / 2, panelY + 5,
                MeowArchiveStyle.HEADER_COLOR);
        MeowArchiveStyle.separator(graphics, panelX + 10, panelX + panelW - 10, panelY + 18);

        graphics.fill(previewX - 1, previewY - 1, previewX + previewBox + 1,
                previewY + previewBox + 1, MeowArchiveStyle.LIST_BORDER);
        graphics.fill(previewX, previewY, previewX + previewBox, previewY + previewBox,
                MeowArchiveStyle.LIST_BG);
        if (pendingImage != null) {
            preview.update(pendingImage);
            pendingImage = null;
        }
        if (dirty) {
            refreshPreview();
        }
        if (exportPending) {
            exportPending = false;
            SingleEntityConfig.save();
            Entity entity = currentEntity();
            if (entity != null) {
                SingleEntityExporter.exportAsync(entity, cfg.options, cfg.sizes,
                        result -> message = result);
            }
        }
        if (preview.ready()) {
            graphics.blit(preview.view(), preview.sampler(),
                    previewX, previewY, previewX + previewBox, previewY + previewBox,
                    0.0F, 1.0F, 0.0F, 1.0F);
        } else {
            MeowArchiveStyle.centered(graphics, font, "渲染中…", previewX + previewBox / 2,
                    previewY + previewBox / 2 - 4, MeowArchiveStyle.SUBTEXT_COLOR);
        }

        String typeId = BuiltInRegistries.ENTITY_TYPE.getKey(type).toString();
        graphics.text(font, MeowArchiveStyle.clamp(font, typeId, previewBox),
                previewX, previewY + previewBox + 3, MeowArchiveStyle.SUBTEXT_COLOR, false);
        String source = "来源：现场真实实体";
        graphics.text(font, MeowArchiveStyle.clamp(font, source, previewBox), previewX,
                previewY + previewBox + 12, MeowArchiveStyle.SUBTEXT_COLOR, false);
        graphics.text(font, "拖动预览可调整偏移", previewX, previewY + previewBox + 21,
                MeowArchiveStyle.SUBTEXT_COLOR, false);

        graphics.text(font, MeowArchiveStyle.clamp(font, message, panelW - PAD * 2),
                panelX + PAD, statusY, MeowArchiveStyle.ACCENT, false);

        super.extractRenderState(graphics);
    }

    /**
     * 返回 true 表示这一轮刷新已经结束；返回 false 时保持 dirty，下一帧继续重试。
     * 打开界面的第一帧离屏缓冲偶尔还没准备好，只试一次会让预览一直停在透明状态。
     */
    private void refreshPreview() {
        if (renderPending) {
            return;
        }
        // 上次连续失败已经放弃，这次是用户改了参数重新触发，给一轮新的重试预算
        if (previewFailures >= 40) {
            previewFailures = 0;
        }
        Entity entity = currentEntity();
        if (entity == null) {
            dirty = false;
            return;
        }
        dirty = false;
        renderPending = true;
        EntityIconRenderer.renderAsync(entity, PREVIEW_TEX, cfg.options, image -> {
            renderPending = false;
            if (image != null) {
                pendingImage = image;
                previewFailures = 0;
            } else if (++previewFailures < 40) {
                message = "预览渲染中…";
                dirty = true;
            } else {
                message = "预览渲染失败（详见日志）";
                ExporterLog.LOG.warn("单实体预览渲染为空：{}", entity.getType());
            }
        });
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        double mouseX = event.x();
        double mouseY = event.y();
        if (event.isLeftMouse() && MeowArchiveStyle.inRect(previewX, previewY, previewBox, previewBox,
                mouseX, mouseY)) {
            draggingPreview = true;
            dragStartX = mouseX;
            dragStartY = mouseY;
            dragStartOffsetX = cfg.options.offsetX;
            dragStartOffsetY = cfg.options.offsetY;
            return true;
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        double mouseX = event.x();
        double mouseY = event.y();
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
        SingleEntityConfig.save();
        preview.close();
        super.onClose();
    }
}
