package io.github.zgxhzhr.meowarchive.exporter.gui;

import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.core.SingleEntityConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.SingleEntityExporter;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityIconRenderer;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityRenderOptions;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.FontRenderer;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityCreature;
import net.minecraft.entity.EntityList;
import net.minecraft.entity.EntityLiving;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.World;
import net.minecraft.world.WorldServer;
import org.lwjgl.opengl.GL11;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 单实体渲染界面：左边实时预览，右边分页提供视角/外观/导出配置，底部一键出图。
 *
 * <p>入口：手持喵呜机中键点中实体；也可以用 /meowarchive entity 对准实体打开。
 */
@SideOnly(Side.CLIENT)
public final class EntityPreviewScreen extends GuiScreen {
    private static final int PAD = 12;
    /** 滑条行距：按可用高度在 18~24px 之间自适应。 */
    private int rowStep = 19;
    private static final int PREVIEW_TEX = 256;
    private static final String[] TABS = {"视角", "外观", "导出"};

    private final Entity live;
    private final SingleEntityConfig cfg;
    private final PreviewTexture preview = new PreviewTexture();
    private final List<RowSlider> sliders = new ArrayList<>();

    private Entity posed;
    private int tab;
    private boolean dirty = true;
    /** 按钮回调里不能改 buttonList（原版正在遍历），延到下一帧重建。 */
    private boolean needsRebuild;
    private int previewFailures;
    private boolean exportPending;
    private String message = "拖动右侧滑条调整，满意后点“导出 PNG”";

    private RowSlider offsetXSlider;
    private RowSlider offsetYSlider;
    private boolean draggingPreview;
    private int dragStartX;
    private int dragStartY;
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
        buttonList.clear();
        sliders.clear();
        offsetXSlider = null;
        offsetYSlider = null;
        int id = 1;

        // 工具行：直接作用于现场真实实体，与下面三个分页不是同级
        int toolW = (rightW - 8) / 2;
        buttonList.add(new WoodButton(id++, rightX, toolsY, toolW, 16, "清理生物AI", this::clearLiveAi));
        buttonList.add(new WoodButton(id++, rightX + toolW + 8, toolsY, toolW, 16,
                "复制生物NBT", this::copyEntityNbt));

        int tabW = (rightW - 8) / 3;
        for (int i = 0; i < TABS.length; i++) {
            final int index = i;
            String label = (tab == i ? "▸ " : "") + TABS[i];
            buttonList.add(new WoodButton(id++, rightX + i * (tabW + 4), tabsY, tabW, 14, label, () -> {
                tab = index;
                needsRebuild = true;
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
            addToggle(id++, y, "脚下阴影", cfg.options.shadow, on -> cfg.options.shadow = on, rightX, rightW);
            y += rowStep;
            buttonList.add(new WoodButton(id++, rightX, y, rightW, 18, "背景：" + backgroundLabel(), () -> {
                cycleBackground();
                needsRebuild = true;
            }));
        } else {
            int half = (rightW - 8) / 2;
            addToggle(id++, y, "32×32", cfg.sizes.contains(32), on -> toggleSize(32, on), rightX, half);
            addToggle(id++, y, "128×128", cfg.sizes.contains(128), on -> toggleSize(128, on),
                    rightX + rightW - half, half);
            addToggle(id++, y + rowStep, "256×256", cfg.sizes.contains(256),
                    on -> toggleSize(256, on), rightX, half);
            addToggle(id++, y + rowStep, "512×512", cfg.sizes.contains(512),
                    on -> toggleSize(512, on), rightX + rightW - half, half);
        }

        int gap = 6;
        int bw = Math.max(48, (panelW - PAD * 2 - gap * 2) / 3);
        buttonList.add(new WoodButton(id++, panelX + PAD, actionY, bw, 16, "导出 PNG", this::export));
        buttonList.add(new WoodButton(id++, panelX + PAD + bw + gap, actionY, bw, 16, "重置参数", this::reset));
        buttonList.add(new WoodButton(id++, panelX + PAD + (bw + gap) * 2, actionY, bw, 16, "关闭",
                () -> mc.displayGuiScreen(null)));
    }

    private RowSlider addRowSlider(int y, String label, float min, float max, float value,
                                   Function<Float, String> format, Consumer<Float> apply) {
        RowSlider slider = new RowSlider(rightX, y, rightW, label, min, max, value, format, v -> {
            apply.accept(v);
            dirty = true;
        });
        sliders.add(slider);
        return slider;
    }

    private void addToggle(int id, int y, String label, boolean on, Consumer<Boolean> apply,
                           int x, int w) {
        final boolean[] state = {on};
        final WoodButton[] holder = new WoodButton[1];
        WoodButton button = new WoodButton(id, x, y, w, 18, label, () -> {
            state[0] = !state[0];
            holder[0].setChecked(state[0]);
            apply.accept(state[0]);
            dirty = true;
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
        needsRebuild = true;
    }

    private String backgroundLabel() {
        if (cfg.options.transparent) {
            return "透明";
        }
        int background = cfg.options.background;
        if (background == 0xFFFFFFFF) {
            return "白色";
        }
        if (background == 0xFF282018) {
            return "木色";
        }
        if (background == 0xFF00FF00) {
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
        needsRebuild = true;
    }

    private void export() {
        if (exportPending) {
            return;
        }
        // 离屏渲染只能在渲染帧内做：这里只排队，等下一次绘制时再执行
        exportPending = true;
        message = "正在导出…";
    }

    /**
     * 单实体渲染统一走 A 方案：直接渲染世界里那只真实实体。
     * 它带着服务端同步来的真实状态（例如要等出场动画结束才显形的模型），
     * 代价是姿势受 AI 影响，需要固定姿势时先点“清理生物AI”。
     */
    private Entity currentEntity() {
        if (!live.isDead) {
            return live;
        }
        // 现场实体已被移除时才退回裸建，至少还能出一张默认姿势
        if (posed == null && mc != null && mc.theWorld != null) {
            try {
                posed = live.getClass().getConstructor(World.class).newInstance(mc.theWorld);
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
        MinecraftServer server = MinecraftServer.getServer();
        if (server == null) {
            message = "只能在单人/集成服务器里清理生物 AI";
            return;
        }
        // 1.7.10 的 MinecraftServer 没有统一的调度 API，直接改服务端那只实体的状态
        try {
            WorldServer level = server.worldServerForDimension(live.dimension);
            if (level != null) {
                for (Object obj : new ArrayList<>(level.loadedEntityList)) {
                    Entity entity = (Entity) obj;
                    if (live.getUniqueID().equals(entity.getUniqueID())) {
                        stopAi(entity);
                        break;
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        dirty = true;
        message = "已停用该生物的 AI 与目标";
    }

    /** 1.7.10 没有 NoAI 标记：清空 AI 任务表、目标与寻路，效果等价。 */
    private static void stopAi(Entity entity) {
        if (!(entity instanceof EntityLiving)) {
            return;
        }
        EntityLiving living = (EntityLiving) entity;
        if (living.tasks != null) {
            living.tasks.taskEntries.clear();
        }
        if (living.targetTasks != null) {
            living.targetTasks.taskEntries.clear();
        }
        if (entity instanceof EntityCreature) {
            ((EntityCreature) entity).setAttackTarget(null);
        }
        living.getNavigator().clearPathEntity();
        entity.motionX = 0.0D;
        entity.motionY = 0.0D;
        entity.motionZ = 0.0D;
    }

    /** 把现场实体的 NBT（SNBT 文本）复制到剪贴板，便于排查模型不显形之类的问题。 */
    private void copyEntityNbt() {
        try {
            NBTTagCompound tag = new NBTTagCompound();
            String id = EntityList.getEntityString(live);
            if (id != null && !id.isEmpty()) {
                tag.setString("id", id);
            }
            live.writeToNBT(tag);
            String snbt = tag.toString();
            setClipboardString(snbt);
            message = "已复制实体 NBT（" + snbt.length() + " 字符）";
        } catch (Throwable t) {
            message = "复制实体 NBT 失败：" + t;
        }
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        if (needsRebuild) {
            needsRebuild = false;
            buildWidgets();
        }
        MeowArchiveStyle.fill(0, 0, width, height, MeowArchiveStyle.SCREEN_BG);
        MeowArchiveStyle.panel(panelX, panelY, panelW, panelH);

        FontRenderer font = fontRendererObj;
        String title = "实体：" + MeowArchiveStyle.clamp(font, entityLabel(), panelW - 80);
        MeowArchiveStyle.centered(font, title, panelX + panelW / 2, panelY + 5,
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
            drawPreviewQuad();
        } else {
            MeowArchiveStyle.centered(font, "渲染中…", previewX + previewBox / 2,
                    previewY + previewBox / 2 - 4, MeowArchiveStyle.SUBTEXT_COLOR);
        }

        font.drawString(MeowArchiveStyle.clamp(font, entityTypeId(), previewBox),
                previewX, previewY + previewBox + 3, MeowArchiveStyle.SUBTEXT_COLOR, false);
        String source = "来源：现场真实实体";
        font.drawString(MeowArchiveStyle.clamp(font, source, previewBox), previewX,
                previewY + previewBox + 12, MeowArchiveStyle.SUBTEXT_COLOR, false);
        font.drawString("拖动预览可调整偏移", previewX, previewY + previewBox + 21,
                MeowArchiveStyle.SUBTEXT_COLOR, false);

        font.drawString(MeowArchiveStyle.clamp(font, message, panelW - PAD * 2),
                panelX + PAD, statusY, MeowArchiveStyle.ACCENT, false);

        for (RowSlider slider : sliders) {
            slider.draw(mc, mouseX, mouseY);
        }

        super.drawScreen(mouseX, mouseY, partialTicks);
    }

    /** 把动态贴图画成预览方块；贴图 v=0 对应图像首行（顶部）。 */
    private void drawPreviewQuad() {
        preview.bind();
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glEnable(GL11.GL_BLEND);
        GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
        GL11.glColor4f(1.0F, 1.0F, 1.0F, 1.0F);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glTexCoord2f(0.0F, 0.0F);
        GL11.glVertex2f(previewX, previewY);
        GL11.glTexCoord2f(0.0F, 1.0F);
        GL11.glVertex2f(previewX, previewY + previewBox);
        GL11.glTexCoord2f(1.0F, 1.0F);
        GL11.glVertex2f(previewX + previewBox, previewY + previewBox);
        GL11.glTexCoord2f(1.0F, 0.0F);
        GL11.glVertex2f(previewX + previewBox, previewY);
        GL11.glEnd();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, 0);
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
            ExporterLog.LOG.warn("单实体预览渲染为空，稍后重试：{}", entity.getClass().getName());
        }
        if (previewFailures >= 40) {
            message = "预览渲染失败（详见日志）";
            return true;
        }
        message = "预览渲染中…";
        return false;
    }

    private String entityLabel() {
        String key = entityTypeId();
        return key.isEmpty() ? live.getClass().getSimpleName() : key;
    }

    private String entityTypeId() {
        try {
            String key = EntityList.getEntityString(live);
            return key == null ? "" : key;
        } catch (Throwable e) {
            return "";
        }
    }

    @Override
    protected void mouseClicked(int mouseX, int mouseY, int mouseButton) {
        if (mouseButton == 0
                && MeowArchiveStyle.inRect(previewX, previewY, previewBox, previewBox, mouseX, mouseY)) {
            draggingPreview = true;
            dragStartX = mouseX;
            dragStartY = mouseY;
            dragStartOffsetX = cfg.options.offsetX;
            dragStartOffsetY = cfg.options.offsetY;
            return;
        }
        for (RowSlider slider : sliders) {
            if (slider.mousePressed(mouseX, mouseY)) {
                dirty = true;
                return;
            }
        }
        super.mouseClicked(mouseX, mouseY, mouseButton);
    }

    @Override
    protected void mouseClickMove(int mouseX, int mouseY, int clickedMouseButton, long timeSinceLastClick) {
        if (draggingPreview) {
            float box = Math.max(1, previewBox);
            float dx = (mouseX - dragStartX) / box;
            float dy = (mouseY - dragStartY) / box;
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
        for (RowSlider slider : sliders) {
            slider.mouseDragged(mouseX);
        }
        super.mouseClickMove(mouseX, mouseY, clickedMouseButton, timeSinceLastClick);
    }

    @Override
    protected void mouseMovedOrUp(int mouseX, int mouseY, int state) {
        if (state == 0 || state == -1) {
            draggingPreview = false;
            for (RowSlider slider : sliders) {
                slider.mouseReleased();
            }
        }
        super.mouseMovedOrUp(mouseX, mouseY, state);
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

    /** 木色风格滑条：上行标签+数值，下行轨道+手柄。 */
    private static final class RowSlider {
        private final int x;
        private final int y;
        private final int width;
        private final int height = 19;
        private final float min;
        private final float max;
        private final String label;
        private final Function<Float, String> format;
        private final Consumer<Float> onChange;
        private float value;
        private boolean dragging;

        RowSlider(int x, int y, int width, String label, float min, float max, float value,
                  Function<Float, String> format, Consumer<Float> onChange) {
            this.x = x;
            this.y = y;
            this.width = width;
            this.label = label;
            this.min = min;
            this.max = max;
            this.value = clamp(value, min, max);
            this.format = format;
            this.onChange = onChange;
        }

        void draw(Minecraft mc, int mouseX, int mouseY) {
            FontRenderer font = mc.fontRenderer;
            font.drawString(label, x, y, MeowArchiveStyle.TEXT_COLOR, false);
            String text = format.apply(value);
            font.drawString(text, x + width - font.getStringWidth(text), y,
                    MeowArchiveStyle.SUBTEXT_COLOR, false);

            int trackY = y + 10;
            int trackH = 5;
            MeowArchiveStyle.box(x, trackY, width, trackH, 2,
                    MeowArchiveStyle.TRACK_BG, MeowArchiveStyle.TRACK_BORDER);
            float t = (value - min) / (max - min);
            int handleX = x + Math.round(t * (width - 4));
            if (handleX > x + 1) {
                MeowArchiveStyle.fill(x + 1, trackY + 1, handleX + 1, trackY + trackH - 1,
                        MeowArchiveStyle.ACCENT);
            }
            boolean hovered = MeowArchiveStyle.inRect(x, y, width, height, mouseX, mouseY);
            MeowArchiveStyle.box(handleX - 1, trackY - 2, 4, trackH + 4, 2,
                    hovered || dragging ? MeowArchiveStyle.PRIMARY_BG_HOVER : MeowArchiveStyle.ACCENT,
                    MeowArchiveStyle.PRIMARY_BORDER);
        }

        boolean mousePressed(int mouseX, int mouseY) {
            if (!MeowArchiveStyle.inRect(x, y, width, height, mouseX, mouseY)) {
                return false;
            }
            dragging = true;
            applyMouse(mouseX);
            return true;
        }

        void mouseDragged(int mouseX) {
            if (dragging) {
                applyMouse(mouseX);
            }
        }

        void mouseReleased() {
            dragging = false;
        }

        void setValueSilently(float v) {
            value = clamp(v, min, max);
        }

        private void applyMouse(int mouseX) {
            float t = width <= 4 ? 0.0F : (mouseX - x - 2) / (float) (width - 4);
            t = Math.max(0.0F, Math.min(1.0F, t));
            float next = clamp(min + (max - min) * t, min, max);
            if (next != value) {
                value = next;
                onChange.accept(value);
            }
        }

        private static float clamp(float value, float min, float max) {
            return Math.max(min, Math.min(max, value));
        }
    }
}
