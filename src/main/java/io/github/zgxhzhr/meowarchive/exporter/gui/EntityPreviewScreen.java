package io.github.zgxhzhr.meowarchive.exporter.gui;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.core.SingleEntityConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.SingleEntityExporter;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityIconRenderer;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityRenderOptions;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.GuiButton;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.EntityLiving;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.WorldServer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * 单实体渲染界面：左边实时预览，右边分页提供视角/外观/导出配置，底部一键出图。
 *
 * <p>入口：手持喵呜机中键点中实体；也可以用 /meowarchive entity 对准实体打开。
 */
@OnlyIn(Dist.CLIENT)
public final class EntityPreviewScreen extends GuiScreen {
    private static final int PAD = 12;
    private static final int ROW_STEP = 24;
    private static final int PREVIEW_TEX = 256;
    private static final String[] TABS = {"视角", "外观", "导出"};
    private static final int[] SIZES = {32, 128, 256, 512};

    private final Entity live;
    private final SingleEntityConfig cfg;
    private final PreviewTexture preview = new PreviewTexture();

    private Entity posed;
    private int tab;
    private boolean dirty = true;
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
    private int toolsY;
    private int tabsY;
    private int contentTop;
    private int statusY;
    private int actionY;
    private int rowStep = 24;

    public EntityPreviewScreen(Entity source) {
        this.live = source;
        this.cfg = SingleEntityConfig.get();
    }

    @Override
    public void initGui() {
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
        this.buttons.clear();
        this.children.clear();
        offsetXSlider = null;
        offsetYSlider = null;

        // 工具行：直接作用于现场真实实体，与下面三个分页不是同级
        int toolW = (rightW - 8) / 2;
        addButton(new WoodButton(90, rightX, toolsY, toolW, 16, "清理生物AI", this::clearLiveAi));
        addButton(new WoodButton(91, rightX + toolW + 8, toolsY, toolW, 16,
                "复制生物NBT", this::copyEntityNbt));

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
            addRowSlider(200, y, "水平角度", -180.0F, 180.0F,
                    cfg.options.yaw == null ? 30.0F : cfg.options.yaw,
                    v -> String.format(Locale.ROOT, "%.0f°", v),
                    v -> cfg.options.yaw = v);
            y += rowStep;
            addRowSlider(201, y, "头部角度", -180.0F, 180.0F,
                    cfg.options.headYaw == null
                            ? (cfg.options.yaw == null ? 30.0F : cfg.options.yaw)
                            : cfg.options.headYaw,
                    v -> String.format(Locale.ROOT, "%.0f°", v),
                    v -> cfg.options.headYaw = v);
            y += rowStep;
            addRowSlider(202, y, "俯仰", -60.0F, 60.0F, cfg.options.pitch,
                    v -> String.format(Locale.ROOT, "%.0f°", v),
                    v -> cfg.options.pitch = v);
            y += rowStep;
            addRowSlider(203, y, "缩放", 0.4F, 2.5F, cfg.options.zoom,
                    v -> String.format(Locale.ROOT, "%.2fx", v),
                    v -> cfg.options.zoom = v);
            y += rowStep;
            offsetXSlider = addRowSlider(204, y, "横向偏移", -0.4F, 0.4F, cfg.options.offsetX,
                    v -> String.format(Locale.ROOT, "%+.2f", v),
                    v -> cfg.options.offsetX = v);
            y += rowStep;
            offsetYSlider = addRowSlider(205, y, "纵向偏移", -0.4F, 0.4F, cfg.options.offsetY,
                    v -> String.format(Locale.ROOT, "%+.2f", v),
                    v -> cfg.options.offsetY = v);
        } else if (tab == 1) {
            addRowSlider(210, y, "亮度", 0.3F, 1.6F, cfg.options.brightness,
                    v -> String.format(Locale.ROOT, "%.2fx", v),
                    v -> cfg.options.brightness = v);
            y += rowStep;
            addRowSlider(211, y, "姿态帧", 0.0F, 80.0F, cfg.options.tick,
                    v -> String.format(Locale.ROOT, "%.0f", v),
                    v -> cfg.options.tick = Math.round(v));
            y += rowStep;
            addToggle(300, y, "脚下阴影", cfg.options.shadow, on -> cfg.options.shadow = on,
                    rightX, rightW);
            y += rowStep;
            addButton(new WoodButton(301, rightX, y, rightW, 18,
                    "背景：" + backgroundLabel(), () -> {
                cycleBackground();
                buildWidgets();
            }));
        } else {
            int half = (rightW - 8) / 2;
            addToggle(310, y, "32×32", cfg.sizes.contains(32), on -> toggleSize(32, on), rightX, half);
            addToggle(311, y, "128×128", cfg.sizes.contains(128), on -> toggleSize(128, on),
                    rightX + rightW - half, half);
            addToggle(312, y + rowStep, "256×256", cfg.sizes.contains(256), on -> toggleSize(256, on),
                    rightX, half);
            addToggle(313, y + rowStep, "512×512", cfg.sizes.contains(512), on -> toggleSize(512, on),
                    rightX + rightW - half, half);
        }

        int gap = 6;
        int bw = Math.max(48, (panelW - PAD * 2 - gap * 2) / 3);
        addButton(new WoodButton(400, panelX + PAD, actionY, bw, 16, "导出 PNG", this::export));
        addButton(new WoodButton(401, panelX + PAD + bw + gap, actionY, bw, 16, "重置参数", this::reset));
        addButton(new WoodButton(402, panelX + PAD + (bw + gap) * 2, actionY, bw, 16, "关闭",
                () -> mc.displayGuiScreen(null)));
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
        cfg.options = new EntityRenderOptions();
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

    /**
     * 单实体渲染统一走 A 方案：直接渲染世界里那只真实实体。
     * 它带着服务端同步来的真实状态（例如要等出场动画结束才显形的模型），
     * 代价是姿势受 AI 影响，需要固定姿势时先点“清理生物AI”。
     */
    private Entity currentEntity() {
        if (live.isAlive()) {
            return live;
        }
        // 现场实体已被移除时才退回裸建，至少还能出一张默认姿势
        if (posed == null && mc != null && mc.world != null) {
            try {
                posed = live.getType().create(mc.world);
            } catch (Throwable ignored) {
                posed = null;
            }
        }
        return posed;
    }

    /** 停用现场实体的 AI、清空目标并站定，避免“现场渲染”时姿势乱动。 */
    private void clearLiveAi() {
        if (!(live instanceof EntityLiving)) {
            message = "该实体不是生物，没有可清理的 AI";
            return;
        }
        // 客户端的字段只是本地态，AI/寻路由服务端推进，必须让集成服务端那只实体也停手
        stopAi(live);
        MinecraftServer server = mc.getIntegratedServer();
        if (server == null) {
            message = "只能在单人/集成服务器里清理生物 AI";
            return;
        }
        UUID id = live.getUniqueID();
        net.minecraft.world.dimension.DimensionType dimension = live.world.getDimension().getType();
        server.addScheduledTask(() -> {
            WorldServer level = server.getWorld(dimension);
            Entity target = level == null ? null : level.getEntityFromUuid(id);
            if (target != null) {
                stopAi(target);
            }
        });
        dirty = true;
        message = "已停用该生物的 AI 与目标";
    }

    /** 停用生物 AI、清空攻击目标并停在原地。 */
    private static void stopAi(Entity entity) {
        if (!(entity instanceof EntityLiving)) {
            return;
        }
        EntityLiving living = (EntityLiving) entity;
        living.setNoAI(true);
        living.setAttackTarget(null);
        living.getNavigator().clearPath();
        living.motionX = 0.0D;
        living.motionY = 0.0D;
        living.motionZ = 0.0D;
    }

    /** 把现场实体的 NBT（SNBT 文本）复制到剪贴板，便于排查模型不显形之类的问题。 */
    private void copyEntityNbt() {
        try {
            NBTTagCompound tag = new NBTTagCompound();
            ResourceLocation key = live.getType().getRegistryName();
            if (key != null) {
                tag.setString("id", key.toString());
            }
            live.writeWithoutTypeId(tag);
            String snbt = tag.toString();
            mc.keyboardListener.setClipboardString(snbt);
            message = "已复制实体 NBT（" + snbt.length() + " 字符）";
        } catch (Throwable t) {
            message = "复制实体 NBT 失败：" + t;
        }
    }

    @Override
    public void render(int mouseX, int mouseY, float partialTicks) {
        MeowArchiveStyle.fill(0, 0, width, height, MeowArchiveStyle.SCREEN_BG);
        MeowArchiveStyle.panel(panelX, panelY, panelW, panelH);

        String entityName = live.getDisplayName().getUnformattedComponentText();
        String title = "实体：" + MeowArchiveStyle.clamp(fontRenderer, entityName, panelW - 80);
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
            SingleEntityConfig.save();
            message = SingleEntityExporter.export(currentEntity(), cfg.options, cfg.sizes);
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

        String typeId = "";
        ResourceLocation key = null;
        try {
            key = live.getType().getRegistryName();
        } catch (Throwable ignored) {
        }
        if (key != null) {
            typeId = key.toString();
        }
        fontRenderer.drawString(MeowArchiveStyle.clamp(fontRenderer, typeId, previewBox),
                previewX, previewY + previewBox + 3, MeowArchiveStyle.SUBTEXT_COLOR);
        String source = "来源：现场真实实体";
        fontRenderer.drawString(MeowArchiveStyle.clamp(fontRenderer, source, previewBox), previewX,
                previewY + previewBox + 12, MeowArchiveStyle.SUBTEXT_COLOR);
        fontRenderer.drawString("拖动预览可调整偏移", previewX, previewY + previewBox + 21,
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
            ExporterLog.LOG.warn("单实体预览渲染为空，稍后重试：{}", entity.getClass().getName());
        }
        if (previewFailures >= 40) {
            message = "预览渲染失败（详见日志）";
            return true;
        }
        message = "预览渲染中…";
        return false;
    }

    @Override
    public boolean mouseClicked(double dmx, double dmy, int mouseButton) {
        int mouseX = (int) dmx;
        int mouseY = (int) dmy;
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
        SingleEntityConfig.save();
        preview.close();
        super.onGuiClosed();
    }
}
