package io.github.zgxhzhr.meowarchive.exporter.gui;

import io.github.zgxhzhr.meowarchive.exporter.SelectionMode;
import io.github.zgxhzhr.meowarchive.exporter.structure.SelectionExportService;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.init.Blocks;
import net.minecraft.util.BlockPos;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 选区导出确认页（1.8.9 旧架构版）：显示选区尺寸、坐标与方块数，命名后导出。
 *
 * <p>只负责确认与命名；真正的读取与烘焙走 {@link SelectionExportService}。
 */
public class SelectionExportScreen extends GuiScreen {
    /** 方块计数上限，再大就只显示面积不逐个统计。 */
    private static final long COUNT_LIMIT = 1_000_000L;

    private final int[] a;
    private final int[] b;
    private GuiTextField nameBox;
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

    public SelectionExportScreen(int[] a, int[] b) {
        this.a = new int[]{a[0], a[1], a[2]};
        this.b = new int[]{b[0], b[1], b[2]};
    }

    @Override
    public void initGui() {
        minX = Math.min(a[0], b[0]);
        minY = Math.min(a[1], b[1]);
        minZ = Math.min(a[2], b[2]);
        maxX = Math.max(a[0], b[0]);
        maxY = Math.max(a[1], b[1]);
        maxZ = Math.max(a[2], b[2]);
        sx = maxX - minX + 1;
        sy = maxY - minY + 1;
        sz = maxZ - minZ + 1;
        countBlocks();

        panelW = Math.min(width - 20, 380);
        panelH = Math.min(height - 20, 226);
        panelX = (width - panelW) / 2;
        panelY = (height - panelH) / 2;

        nameBox = new GuiTextField(0, fontRendererObj, panelX + 12, panelY + 106, panelW - 24, 18);
        nameBox.setMaxStringLength(64);
        nameBox.setText("machine");
        // 打开界面就能直接改名：全部选中，输入即替换
        nameBox.setFocused(true);
        nameBox.setCursorPosition(0);
        nameBox.setSelectionPos(nameBox.getText().length());

        int gap = 8;
        int buttonsY = panelY + panelH - 28;
        int cancelW = 72;
        int backW = 88;
        int exportW = Math.max(88, panelW - 24 - cancelW - backW - gap * 2);
        buttonList.add(new WoodButton(1, panelX + 12, buttonsY, exportW, 20,
                "导出选区", new Runnable() {
            @Override
            public void run() {
                export();
            }
        }));
        buttonList.add(new WoodButton(2, panelX + 12 + exportW + gap, buttonsY, backW, 20,
                "重新选择", new Runnable() {
            @Override
            public void run() {
                repick();
            }
        }));
        buttonList.add(new WoodButton(3, panelX + panelW - 12 - cancelW, buttonsY, cancelW, 20,
                "取消", new Runnable() {
            @Override
            public void run() {
                cancel();
            }
        }));
    }

    /** 统计非空气方块：给“这块到底是不是空选区”一个直接判断。 */
    private void countBlocks() {
        long volume = (long) sx * sy * sz;
        Minecraft mc = Minecraft.getMinecraft();
        if (volume > COUNT_LIMIT || mc == null || mc.theWorld == null) {
            return;
        }
        Map<String, Integer> names = new HashMap<>();
        int count = 0;
        for (int y = minY; y <= maxY; y++) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    IBlockState state = mc.theWorld.getBlockState(new BlockPos(x, y, z));
                    if (state == null || state.getBlock() == Blocks.air) {
                        continue;
                    }
                    count++;
                    String label = state.getBlock().getLocalizedName();
                    Integer old = names.get(label);
                    names.put(label, old == null ? 1 : old + 1);
                }
            }
        }
        nonAir = count;
        // 列一下里面都是些什么：选错位置时（比如整块都是草）一眼就能看出来
        StringBuilder sb = new StringBuilder();
        List<Map.Entry<String, Integer>> entries = new ArrayList<>(names.entrySet());
        entries.sort(new java.util.Comparator<Map.Entry<String, Integer>>() {
            @Override
            public int compare(Map.Entry<String, Integer> left, Map.Entry<String, Integer> right) {
                return Integer.compare(right.getValue(), left.getValue());
            }
        });
        for (int i = 0; i < entries.size() && i < 4; i++) {
            Map.Entry<String, Integer> entry = entries.get(i);
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            sb.append(entry.getKey()).append('×').append(entry.getValue());
        }
        if (entries.size() > 4) {
            sb.append(" 等 ").append(entries.size()).append(" 种");
        }
        summary = sb.toString();
    }

    private void export() {
        String name = nameBox == null ? "" : nameBox.getText().trim();
        if (name.isEmpty()) {
            error = "请先填写导出名称";
            return;
        }
        String err = SelectionExportService.get().start(name,
                a[0], a[1], a[2], b[0], b[1], b[2]);
        if (err != null) {
            error = err;
            return;
        }
        SelectionMode.end();
        Minecraft.getMinecraft().displayGuiScreen(null);
    }

    /** 回到世界继续选点（保留选区模式，清掉原来的两个角点）。 */
    private void repick() {
        SelectionMode.clearCorners();
        Minecraft.getMinecraft().displayGuiScreen(null);
    }

    private void cancel() {
        SelectionMode.end();
        Minecraft.getMinecraft().displayGuiScreen(null);
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        MeowArchiveStyle.fill(0, 0, width, height, MeowArchiveStyle.SCREEN_BG);
        // 面板底必须先铺：铺在 super.drawScreen 之后会把按钮和输入框整个盖住。
        MeowArchiveStyle.panel(panelX, panelY, panelW, panelH);
        super.drawScreen(mouseX, mouseY, partialTicks);

        MeowArchiveStyle.centered(fontRendererObj, "选区导出 · 多方块机器",
                panelX + panelW / 2, panelY + 10, MeowArchiveStyle.HEADER_COLOR);

        int textX = panelX + 12;
        int y = panelY + 30;
        fontRendererObj.drawString("尺寸：" + sx + " × " + sy + " × " + sz
                + "（" + (long) sx * sy * sz + " 格）", textX, y, MeowArchiveStyle.TEXT_COLOR, false);
        fontRendererObj.drawString("范围：" + minX + ", " + minY + ", " + minZ
                + "  →  " + maxX + ", " + maxY + ", " + maxZ,
                textX, y + 12, MeowArchiveStyle.SUBTEXT_COLOR, false);
        String count = nonAir < 0
                ? "非空气方块：未统计（选区过大）"
                : "非空气方块：" + nonAir + (nonAir == 0 ? "（整块选区都是空气，导出会是空的）" : "");
        fontRendererObj.drawString(MeowArchiveStyle.clamp(fontRendererObj, count, panelW - 24),
                textX, y + 24, nonAir == 0 ? MeowArchiveStyle.DANGER : MeowArchiveStyle.SUBTEXT_COLOR, false);
        fontRendererObj.drawString("导出后会读取当前世界里的选区区域并烘焙模型",
                textX, y + 40, MeowArchiveStyle.SUBTEXT_COLOR, false);
        if (!summary.isEmpty()) {
            fontRendererObj.drawString(
                    MeowArchiveStyle.clamp(fontRendererObj, "内容：" + summary, panelW - 24),
                    textX, y + 52, MeowArchiveStyle.ACCENT, false);
        }
        fontRendererObj.drawString("名称", textX, panelY + 94, MeowArchiveStyle.SUBTEXT_COLOR, false);
        if (nameBox != null) {
            nameBox.drawTextBox();
        }

        if (!error.isEmpty()) {
            fontRendererObj.drawString(MeowArchiveStyle.clamp(fontRendererObj, error, panelW - 24),
                    textX, panelY + panelH - 44, MeowArchiveStyle.DANGER, false);
        }
    }

    @Override
    protected void mouseClicked(int mouseX, int mouseY, int mouseButton) throws java.io.IOException {
        if (nameBox != null) {
            // 点完看焦点是否落在输入框上：落在输入框就吞掉点击，不触发下方按钮
            nameBox.mouseClicked(mouseX, mouseY, mouseButton);
            if (nameBox.isFocused()) {
                return;
            }
        }
        super.mouseClicked(mouseX, mouseY, mouseButton);
    }

    @Override
    protected void keyTyped(char typedChar, int keyCode) throws java.io.IOException {
        // Esc 等同取消：退出选区模式，恢复中键拾取与右键使用
        if (keyCode == 1) {
            cancel();
            return;
        }
        // 输入名字时直接回车导出
        if (keyCode == 28 || keyCode == 156) {
            export();
            return;
        }
        if (nameBox != null && nameBox.textboxKeyTyped(typedChar, keyCode)) {
            return;
        }
        super.keyTyped(typedChar, keyCode);
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }

    @Override
    public void onGuiClosed() {
        // 界面通过按钮关闭时已自行处理选区模式，这里只清空输入焦点
        if (nameBox != null) {
            nameBox.setFocused(false);
        }
        super.onGuiClosed();
    }
}
