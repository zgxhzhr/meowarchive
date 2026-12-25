package io.github.zgxhzhr.meowarchive.exporter.gui;

import com.mojang.blaze3d.platform.InputConstants;
import io.github.zgxhzhr.meowarchive.exporter.SelectionMode;
import io.github.zgxhzhr.meowarchive.exporter.structure.SelectionExportService;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;

/**
 * 选区导出确认页：显示选区尺寸、坐标与方块数，命名后导出。
 *
 * <p>只负责确认与命名；真正的读取与烘焙走 {@link SelectionExportService}。
 */
public class SelectionExportScreen extends Screen {
    /** 方块计数上限，再大就只显示面积不逐个统计。 */
    private static final long COUNT_LIMIT = 1_000_000L;

    private final BlockPos a;
    private final BlockPos b;
    private EditBox nameBox;
    private String error = "";

    private int panelX;
    private int panelY;
    private int panelW;
    private int panelH;

    private int minX;
    private int minY;
    private int minZ;
    private int maxX;
    private int maxY;
    private int maxZ;
    private int sx;
    private int sy;
    private int sz;
    /** 非空气方块数，-1 表示体积太大没有统计。 */
    private int nonAir = -1;
    /** 选区里的主要方块，选错位置时用来一眼发现。 */
    private String summary = "";
    /** 是否把选区里的非玩家实体一并写入导出结果（默认包含）。 */
    private boolean includeEntities = true;
    private WoodButton entityToggle;
    /** 选区内实体数，-1 表示选区过大没有统计。 */
    private int entityCount = -1;

    public SelectionExportScreen(BlockPos a, BlockPos b) {
        super(Component.literal("选区导出"));
        this.a = a;
        this.b = b;
    }

    @Override
    protected void init() {
        minX = Math.min(a.getX(), b.getX());
        minY = Math.min(a.getY(), b.getY());
        minZ = Math.min(a.getZ(), b.getZ());
        maxX = Math.max(a.getX(), b.getX());
        maxY = Math.max(a.getY(), b.getY());
        maxZ = Math.max(a.getZ(), b.getZ());
        sx = maxX - minX + 1;
        sy = maxY - minY + 1;
        sz = maxZ - minZ + 1;
        countBlocks();
        countEntities();

        panelW = Math.min(width - 20, 380);
        panelH = Math.min(height - 20, 226);
        panelX = (width - panelW) / 2;
        panelY = (height - panelH) / 2;

        nameBox = addRenderableWidget(new EditBox(font, panelX + 12, panelY + 106,
                panelW - 24, 18, Component.literal("名称")));
        nameBox.setMaxLength(64);
        nameBox.setValue("machine");
        nameBox.setHint(Component.literal("给这个选区起个名字（支持中文）"));
        // 打开界面就能直接改名：全部选中，输入即替换
        nameBox.setFocused(true);
        nameBox.setCursorPosition(0);
        nameBox.setHighlightPos(nameBox.getValue().length());

        entityToggle = addRenderableWidget(new WoodButton(panelX + 12, panelY + 130,
                Math.min(140, panelW - 24), 18, Component.literal("包含实体"), () -> {
            includeEntities = !includeEntities;
            entityToggle.setChecked(includeEntities);
        }).withCheckBox(includeEntities));

        int gap = 8;
        int buttonsY = panelY + panelH - 28;
        int cancelW = 72;
        int backW = 88;
        int exportW = Math.max(88, panelW - 24 - cancelW - backW - gap * 2);
        addRenderableWidget(new WoodButton(panelX + 12, buttonsY, exportW, 20,
                Component.literal("导出选区"), this::export));
        addRenderableWidget(new WoodButton(panelX + 12 + exportW + gap, buttonsY, backW, 20,
                Component.literal("重新选择"), this::repick));
        addRenderableWidget(new WoodButton(panelX + panelW - 12 - cancelW, buttonsY, cancelW, 20,
                Component.literal("取消"), this::cancel));
    }

    /** 统计非空气方块：给“这块到底是不是空选区”一个直接判断。 */
    private void countBlocks() {
        long volume = (long) sx * sy * sz;
        if (volume > COUNT_LIMIT || Minecraft.getInstance().level == null) {
            return;
        }
        java.util.Map<String, Integer> names = new java.util.HashMap<>();
        int count = 0;
        for (int y = minY; y <= maxY; y++) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    var state = Minecraft.getInstance().level.getBlockState(new BlockPos(x, y, z));
                    if (state.isAir()) {
                        continue;
                    }
                    count++;
                    names.merge(state.getBlock().getName().getString(), 1, Integer::sum);
                }
            }
        }
        nonAir = count;
        // 列一下里面都是些什么：选错位置时（比如整块都是草）一眼就能看出来
        StringBuilder sb = new StringBuilder();
        names.entrySet().stream()
                .sorted(java.util.Map.Entry.<String, Integer>comparingByValue().reversed())
                .limit(4)
                .forEach(e -> {
                    if (sb.length() > 0) {
                        sb.append(" · ");
                    }
                    sb.append(e.getKey()).append('×').append(e.getValue());
                });
        if (names.size() > 4) {
            sb.append(" 等 ").append(names.size()).append(" 种");
        }
        summary = sb.toString();
    }

    /** 统计选区内的非玩家实体，用来提示导出会不会带上它们。 */
    private void countEntities() {
        long volume = (long) sx * sy * sz;
        Minecraft mc = Minecraft.getInstance();
        if (volume > COUNT_LIMIT || mc.level == null) {
            return;
        }
        try {
            net.minecraft.world.phys.AABB box = new net.minecraft.world.phys.AABB(
                    minX, minY, minZ, maxX + 1, maxY + 1, maxZ + 1);
            entityCount = mc.level.getEntities((net.minecraft.world.entity.Entity) null, box,
                    e -> !(e instanceof net.minecraft.world.entity.player.Player)).size();
        } catch (Throwable ignored) {
            entityCount = -1;
        }
    }

    private void export() {
        String name = nameBox == null ? "" : nameBox.getValue().trim();
        if (name.isEmpty()) {
            error = "请先填写导出名称";
            return;
        }
        String err = SelectionExportService.get().start(name, a, b, includeEntities);
        if (err != null) {
            error = err;
            return;
        }
        SelectionMode.end();
        Minecraft.getInstance().gui.setScreen(null);
    }

    /** 回到世界继续选点（保留选区模式，清掉原来的两个角点）。 */
    private void repick() {
        SelectionMode.clearCorners();
        Minecraft.getInstance().gui.setScreen(null);
    }

    private void cancel() {
        SelectionMode.end();
        Minecraft.getInstance().gui.setScreen(null);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        int mouseX = graphics.mouseX();
        int mouseY = graphics.mouseY();
        graphics.fill(0, 0, width, height, MeowArchiveStyle.SCREEN_BG);
        // 面板底必须先铺：铺在 super.render 之后会把按钮和输入框整个盖住。
        MeowArchiveStyle.panel(graphics, panelX, panelY, panelW, panelH);
        super.extractRenderState(graphics);

        MeowArchiveStyle.centered(graphics, font, "选区导出 · 多方块机器",
                panelX + panelW / 2, panelY + 10, MeowArchiveStyle.HEADER_COLOR);

        int textX = panelX + 12;
        int y = panelY + 30;
        graphics.text(font, "尺寸：" + sx + " × " + sy + " × " + sz
                + "（" + (long) sx * sy * sz + " 格）", textX, y, MeowArchiveStyle.TEXT_COLOR, false);
        graphics.text(font, "范围：" + minX + ", " + minY + ", " + minZ
                + "  →  " + maxX + ", " + maxY + ", " + maxZ,
                textX, y + 12, MeowArchiveStyle.SUBTEXT_COLOR, false);
        String count = nonAir < 0
                ? "非空气方块：未统计（选区过大）"
                : "非空气方块：" + nonAir + (nonAir == 0 ? "（整块选区都是空气，导出会是空的）" : "");
        graphics.text(font, MeowArchiveStyle.clamp(font, count, panelW - 24),
                textX, y + 24, nonAir == 0 ? MeowArchiveStyle.DANGER : MeowArchiveStyle.SUBTEXT_COLOR, false);
        graphics.text(font, "导出后会读入真实存档区域，组合模型与方块实体按实际渲染烘焙",
                textX, y + 40, MeowArchiveStyle.SUBTEXT_COLOR, false);
        if (!summary.isEmpty()) {
            graphics.text(font, MeowArchiveStyle.clamp(font, "内容：" + summary, panelW - 24),
                    textX, y + 52, MeowArchiveStyle.ACCENT, false);
        }
        graphics.text(font, "名称", textX, panelY + 94, MeowArchiveStyle.SUBTEXT_COLOR, false);
        String entText = entityCount < 0
                ? "选区内实体：未统计（选区过大）"
                : "选区内实体：" + entityCount + " 个"
                        + (includeEntities ? "（导出时包含）" : "（导出时不包含）");
        graphics.text(font, MeowArchiveStyle.clamp(font, entText, panelW - 24),
                textX, panelY + 152, MeowArchiveStyle.SUBTEXT_COLOR, false);

        if (!error.isEmpty()) {
            graphics.text(font, MeowArchiveStyle.clamp(font, error, panelW - 24),
                    textX, panelY + panelH - 44, MeowArchiveStyle.DANGER, false);
        }
    }

    @Override
    public boolean keyPressed(net.minecraft.client.input.KeyEvent event) {
        // 输入名字时直接回车导出
        if (event.key() == InputConstants.KEY_RETURN
                || event.key() == 335) {
            export();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void onClose() {
        // Esc / 关闭等同取消：退出选区模式，恢复中键拾取与右键使用
        cancel();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
