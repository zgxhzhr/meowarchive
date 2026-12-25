package io.github.zgxhzhr.meowarchive.exporter.gui;

import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.DatapackItemExport;
import io.github.zgxhzhr.meowarchive.exporter.core.EntityRenderMode;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportMode;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportRequest;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportService;
import io.github.zgxhzhr.meowarchive.exporter.core.ItemRenderMode;
import io.github.zgxhzhr.meowarchive.exporter.core.Target;
import io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Util;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.network.chat.Component;
import com.mojang.blaze3d.platform.InputConstants;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 新版导出主界面（靛蓝制服）：统一来源列表 + 可滚动选项卡 + 响应式虚拟画布。
 *
 * <p>所有控件由本类自绘并统一走同一套布局 / 命中检测坐标，不再依赖原版控件的固定坐标，
 * 因此不会出现滚动条错位、热区重叠或「界面高度不足」。虚拟画布最小 320×180，
 * 实际窗口更小时整体等比缩放；来源列表与选项区各自独立滚动。
 */
public final class ExporterScreen extends Screen {
    private static final String RESTRICTED_TIP = "由于喵呜机大手限制，相关功能暂不可用";
    private static final int ROW_STEP = 30;
    private static final int ROW_H = 28;
    private static final int LIST_PAD = 2;
    private static final int SB_GUTTER = 9;

    // ---------------------------------------------------------------- 状态
    private SourceCatalog.Data catalog;
    private final List<Row> rows = new ArrayList<>();
    private final Set<String> expanded = new java.util.HashSet<>();
    private final Set<String> selected = new java.util.HashSet<>();

    private String search = "";
    private int caret;
    private boolean searchFocused;
    private float nsScroll;
    private float optScroll;
    private int narrowTab; // 0 = 来源，1 = 选项
    private String dragScroll; // "ns" / "opt"
    private int dragOffset;
    private boolean draggingSlider;
    private float brightness = 1.0F;

    private ExportMode mode = ExportMode.FULL;
    private boolean items = true;
    private boolean entities = true;
    private boolean effects = true;
    private boolean fluids = true;
    private boolean structures = false;
    private boolean biomes = false;
    private boolean dimensions = false;
    private boolean size32 = true;
    private boolean size128 = true;
    private ItemRenderMode itemRenderMode = ItemRenderMode.VANILLA;
    private EntityRenderMode entityRenderMode = EntityRenderMode.CAPTURE;
    private boolean voidQuality;
    private String message = "";
    private long messageAt;

    // ---------------------------------------------------------------- 虚拟画布与布局
    private float vscale = 1.0F;
    private int vw;
    private int vh;
    private Layout L = new Layout();

    // ---------------------------------------------------------------- 可点击区域
    private final List<OptControl> controls = new ArrayList<>();
    private final List<UiCard> cards = new ArrayList<>();
    private final List<UiText> texts = new ArrayList<>();
    private final List<UiLine> lines = new ArrayList<>();
    private float optContentH;
    private String hoverTip = "";

    public ExporterScreen() {
        super(Component.translatable("screen.meowarchive.exporter"));
    }

    @Override
    protected void init() {
        if (catalog == null) {
            catalog = SourceCatalog.build();
            selected.clear();
            // 不再默认勾选 Minecraft 本体，由使用者自行选择要导出的来源
        }
        itemRenderMode = ItemRenderMode.byId(ExporterConfig.get().itemRenderMode);
        entityRenderMode = EntityRenderMode.byId(ExporterConfig.get().entityRenderMode);
        voidQuality = ExporterConfig.get().voidCaptureQuality;
        brightness = ExporterConfig.get().iconBrightness;
        if (brightness <= 0.0F) {
            brightness = 1.0F;
        }
        prepareCanvas();
        computeLayout();
        refreshRows();
    }

    private void prepareCanvas() {
        vscale = 1.0F;
        if (width < 320 || height < 180) {
            vscale = Math.max(0.01F, Math.min(width / 320.0F, height / 180.0F));
            vw = (int) Math.ceil(width / vscale);
            vh = (int) Math.ceil(height / vscale);
        } else {
            vw = width;
            vh = height;
        }
    }

    private int tw(String text) {
        return font.width(text);
    }

    private static int clampInt(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static float clampFloat(float v, float lo, float hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private void computeLayout() {
        Layout l = new Layout();
        l.vw = vw;
        l.vh = vh;
        int margin = (vw < 340 || vh < 210) ? 4 : 6;
        l.panelW = Math.max(120, Math.min(vw - 2 * margin, 980));
        l.panelH = Math.max(80, Math.min(vh - 2 * margin, 680));
        l.panelX = (vw - l.panelW) / 2;
        l.panelY = (vh - l.panelH) / 2;
        l.pad = vw < 340 ? 8 : 10;
        l.compact = l.panelH < 190 || l.panelW < 300;
        l.headerH = l.compact ? 20 : 22;
        l.headerY = l.panelY + 6;

        int selW = Math.max(60, tw("选区导出…") + 16);
        int selH = l.compact ? 14 : 16;
        l.titleX = l.panelX + l.pad;
        l.titleY = l.headerY;
        l.titleW = Math.max(10, l.panelW - l.pad * 2 - selW - 8);
        l.titleH = l.headerH;
        l.selection = new Rect(l.panelX + l.panelW - l.pad - selW,
                l.headerY + (l.headerH - selH) / 2, selW, selH);

        l.bodyX = l.panelX + l.pad;
        l.bodyW = l.panelW - l.pad * 2;

        int btnH = l.compact ? 18 : 20;
        int gap = 6;
        int rowGap = 4;
        String[] labels = {"开始导出", "中断导出", "打开目录", "关闭"};
        int[] mins = l.compact ? new int[]{70, 62, 60, 42} : new int[]{78, 68, 66, 46};
        String[] acts = {"start", "cancel", "open", "close"};
        int[] xs = new int[4];
        int[] ys = new int[4];
        int[] ws = new int[4];
        int row = 0;
        int cursor = 0;
        for (int i = 0; i < labels.length; i++) {
            int bw = Math.min(l.bodyW, Math.max(mins[i], tw(labels[i]) + 16));
            if (cursor > 0 && cursor + bw > l.bodyW) {
                row++;
                cursor = 0;
            }
            xs[i] = l.bodyX + cursor;
            ys[i] = row * (btnH + rowGap);
            ws[i] = bw;
            cursor += bw + gap;
        }
        if (row == 0) {
            xs[3] = l.bodyX + l.bodyW - ws[3];
        }
        l.actionRows = row + 1;
        int actionH = l.actionRows * btnH + (l.actionRows - 1) * rowGap;
        l.statusH = l.compact ? 13 : 28;
        int footerH = l.statusH + 5 + actionH;
        l.footerY = l.panelY + l.panelH - l.pad - footerH;
        l.separatorY = l.footerY - 4;
        for (int i = 0; i < labels.length; i++) {
            l.actions[i] = new Rect(xs[i], l.footerY + l.statusH + 5 + ys[i], ws[i], btnH);
        }
        l.actionLabels = labels;
        l.actionActs = acts;

        l.bodyTop = l.panelY + 6 + l.headerH + 4;
        l.bodyBottom = l.footerY - 6;
        l.bodyH = Math.max(10, l.bodyBottom - l.bodyTop);
        l.narrow = l.bodyW < 360;
        if (l.narrow) {
            int tabH = 18;
            int segW = clampInt((l.bodyW - 4) / 2, 40, 110);
            l.tabNs = new Rect(l.bodyX, l.bodyTop, segW, tabH);
            l.tabOpt = new Rect(l.bodyX + segW + 4, l.bodyTop, segW, tabH);
            int contentTop = l.bodyTop + tabH + 4;
            int contentH = Math.max(8, l.bodyH - tabH - 4);
            if (narrowTab == 1) {
                l.inspRect = new Rect(l.bodyX, contentTop, l.bodyW, contentH);
            } else {
                l.sideRect = new Rect(l.bodyX, contentTop, l.bodyW, contentH);
            }
        } else {
            int gap2 = 8;
            int inspW = clampInt(Math.round(l.bodyW * 0.44F), 208, 300);
            l.sideRect = new Rect(l.bodyX, l.bodyTop, l.bodyW - gap2 - inspW, l.bodyH);
            l.inspRect = new Rect(l.bodyX + l.sideRect.w + gap2, l.bodyTop, inspW, l.bodyH);
        }
        if (l.sideRect != null) {
            l.sideHeader = new Rect(l.sideRect.x, l.sideRect.y, l.sideRect.w, 16);
            l.searchRect = new Rect(l.sideRect.x, l.sideRect.y + 20, l.sideRect.w, 16);
            l.listRect = new Rect(l.sideRect.x, l.sideRect.y + 40, l.sideRect.w,
                    Math.max(8, l.sideRect.h - 40));
        }
        if (l.inspRect != null) {
            l.inspTitle = new Rect(l.inspRect.x, l.inspRect.y, l.inspRect.w, 16);
            l.vp = new Rect(l.inspRect.x, l.inspRect.y + 16, l.inspRect.w,
                    Math.max(8, l.inspRect.h - 16));
        }
        this.L = l;
    }

    // ---------------------------------------------------------------- 数据 / 搜索
    private void refreshRows() {
        rows.clear();
        String q = search == null ? "" : search.trim().toLowerCase(Locale.ROOT);
        if (catalog == null) {
            return;
        }
        for (SourceCatalog.Source src : catalog.sources) {
            StringBuilder hay = new StringBuilder();
            hay.append(src.name).append(' ');
            for (String id : src.ids) {
                hay.append(id).append(' ');
            }
            for (SourceCatalog.Part part : src.parts) {
                hay.append(SourceCatalog.originLabel(part.origin)).append(' ');
                for (String kind : part.kinds) {
                    hay.append(kind).append(' ');
                }
            }
            for (TagEntry tag : sourceTagEntries(src)) {
                hay.append(tag.label).append(' ');
            }
            if (!q.isEmpty() && !hay.toString().toLowerCase(Locale.ROOT).contains(q)) {
                continue;
            }
            rows.add(new Row(src, null));
            boolean open = (!q.isEmpty() || expanded.contains(src.key)) && src.ids.size() > 1;
            if (open) {
                for (String id : src.ids) {
                    rows.add(new Row(src, id));
                }
            }
        }
        float maxScroll = Math.max(0.0F, rows.size() * ROW_STEP + 4 - listH());
        nsScroll = Math.min(nsScroll, maxScroll);
        if (nsScroll < 0) {
            nsScroll = 0;
        }
    }

    private int listH() {
        return L.listRect == null ? 0 : L.listRect.h;
    }

    // ---------------------------------------------------------------- 渲染
    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        // 自绘纯色背景，不用原版模糊背景
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        prepareCanvas();
        computeLayout();
        buildControls();
        hoverTip = "";

        int vmX = Math.round(mouseX / vscale);
        int vmY = Math.round(mouseY / vscale);
        graphics.pose().pushMatrix();
        if (vscale != 1.0F) {
            graphics.pose().scale(vscale, vscale);
        }

        // 背景与主面板
        graphics.fill(0, 0, vw, vh, MeowArchiveStyle.SCREEN_BG);
        MeowArchiveStyle.panel(graphics, L.panelX, L.panelY, L.panelW, L.panelH);

        renderHeader(graphics, vmX, vmY);
        renderBody(graphics, vmX, vmY);
        renderFooter(graphics, vmX, vmY);

        if (!hoverTip.isEmpty()) {
            drawTooltip(graphics, hoverTip, vmX, vmY);
        }
        graphics.pose().popMatrix();
    }

    private void renderHeader(GuiGraphicsExtractor g, int mx, int my) {
        Layout l = L;
        int iconY = l.headerY + (l.headerH - 9) / 2;
        // 品牌标记：靛蓝圆角小方块，中间一点白
        MeowArchiveStyle.box(g, l.titleX, iconY, 9, 9, 2, MeowArchiveStyle.ACCENT,
                MeowArchiveStyle.PRIMARY_BORDER);
        g.fill(l.titleX + 4, iconY + 4, l.titleX + 5, iconY + 5, 0xFFFFFFFF);

        int titleY = l.headerY + (l.headerH - 12) / 2 + 1;
        int titleX = l.titleX + 13;
        int titleW = Math.max(10, l.titleX + l.titleW - titleX);
        g.text(font, "MeowArchive 导出器", titleX, titleY, MeowArchiveStyle.HEADER_COLOR, false);
        if (titleW > 150) {
            int w1 = font.width("MeowArchive 导出器");
            String versionName = "";
            try {
                versionName = net.minecraft.SharedConstants.getCurrentVersion().name();
            } catch (Throwable ignored) {
                // 取不到游戏版本时不显示后缀，避免写死错误版本号
            }
            if (!versionName.isEmpty()) {
                g.text(font, " · " + versionName, titleX + w1, titleY + 1,
                        MeowArchiveStyle.SUBTEXT_COLOR, false);
            }
        }
        drawButton(g, l.selection, "选区导出…", "disabled", false, mx, my,
                RESTRICTED_TIP);
        g.fill(l.panelX + l.pad, l.headerY + l.headerH + 1, l.panelX + l.panelW - l.pad,
                l.headerY + l.headerH + 2, MeowArchiveStyle.SEPARATOR);
    }

    private void renderBody(GuiGraphicsExtractor g, int mx, int my) {
        Layout l = L;
        if (l.narrow) {
            drawSegButton(g, l.tabNs, "来源", narrowTab == 0, mx, my, "合并后的来源列表");
            drawSegButton(g, l.tabOpt, "导出选项", narrowTab == 1, mx, my, "模式、内容、尺寸与渲染方式");
        }
        if (l.sideRect != null) {
            renderSidebar(g, mx, my);
        }
        if (l.inspRect != null) {
            renderInspector(g, mx, my);
        }
    }

    private void renderSidebar(GuiGraphicsExtractor g, int mx, int my) {
        Layout l = L;
        SourceCatalog.Data data = catalog;
        int selCount = selected.size();
        Set<String> packIds = new java.util.HashSet<>();
        for (SourceCatalog.Source src : data.sources) {
            for (SourceCatalog.Part part : src.parts) {
                if (part.origin.equals(SourceCatalog.ORIGIN_PACK)) {
                    packIds.addAll(src.ids);
                    break;
                }
            }
        }
        int packSel = 0;
        for (String id : selected) {
            if (packIds.contains(id)) {
                packSel++;
            }
        }
        int sideX = l.sideRect.x;
        int sideY = l.sideRect.y;
        int sideW = l.sideRect.w;
        int headW = tw("来源");
        g.text(font, "来源", sideX + 2, sideY + 3, MeowArchiveStyle.HEADER_COLOR, false);
        String rightText = packSel > 0 ? "已选 " + selCount + " · 数据包 " + packSel
                : "已选 " + selCount;
        if (headW + 8 + tw(rightText) > sideW) {
            rightText = "已选 " + selCount;
        }
        if (headW + 8 + tw(rightText) > sideW) {
            rightText = "";
        }
        if (!rightText.isEmpty()) {
            g.text(font, rightText, sideX + sideW - tw(rightText), sideY + 3,
                    MeowArchiveStyle.SUBTEXT_COLOR, false);
        }

        // 搜索框
        Rect sr = l.searchRect;
        boolean searchHover = MeowArchiveStyle.inRect(sr.x, sr.y, sr.w, sr.h, mx, my);
        if (searchHover) {
            hoverTip = "搜索来源名、命名空间、提供方或内容（如「结构」「数据包」）";
        }
        MeowArchiveStyle.box(g, sr.x, sr.y, sr.w, sr.h, 3, MeowArchiveStyle.INPUT_BG,
                searchFocused ? MeowArchiveStyle.ACCENT : MeowArchiveStyle.INPUT_BORDER);
        g.enableScissor(sr.x + 1, sr.y + 1, sr.x + sr.w - 1, sr.y + sr.h - 1);
        int textY = sr.y + 4;
        if (search.isEmpty()) {
            g.text(font, "搜索来源 / 命名空间 / 内容", sr.x + 5, textY,
                    MeowArchiveStyle.PLACEHOLDER, false);
        } else {
            g.text(font, MeowArchiveStyle.clamp(font, search, sr.w - 10), sr.x + 5, textY,
                    MeowArchiveStyle.TEXT_COLOR, false);
        }
        if (searchFocused && (Util.getMillis() / 500L) % 2 == 0) {
            int caretW = font.width(search.substring(0, Math.min(caret, search.length())));
            int cx = Math.min(sr.x + sr.w - 4, sr.x + 5 + caretW);
            g.fill(cx, sr.y + 3, cx + 1, sr.y + 13, MeowArchiveStyle.ACCENT);
        }
        g.disableScissor();

        // 列表
        Rect lr = l.listRect;
        MeowArchiveStyle.box(g, lr.x, lr.y, lr.w, lr.h, 4, MeowArchiveStyle.LIST_BG,
                MeowArchiveStyle.LIST_BORDER);
        if (rows.isEmpty()) {
            String empty = search.isEmpty() ? "没有可导出的来源" : "没有匹配的来源";
            int ex = lr.x + (lr.w - tw(empty)) / 2;
            g.text(font, empty, ex, lr.y + 8, MeowArchiveStyle.SUBTEXT_COLOR, false);
        } else {
            int rowX = lr.x + 2;
            int rowW = lr.w - SB_GUTTER - 4;
            g.enableScissor(lr.x + 1, lr.y + 1, lr.x + lr.w - 1, lr.y + lr.h - 1);
            for (int i = 0; i < rows.size(); i++) {
                int rowY = Math.round(lr.y + LIST_PAD + i * ROW_STEP - nsScroll);
                if (rowY > lr.y + lr.h || rowY + ROW_H < lr.y) {
                    continue;
                }
                Row row = rows.get(i);
                drawSourceRow(g, row, rowX, rowY, rowW, mx, my);
            }
            g.disableScissor();
        }
        // 滚动条
        ScrollInfo info = nsScrollInfo();
        renderScrollbar(g, info, "ns", mx, my);
    }

    private void drawSourceRow(GuiGraphicsExtractor g, Row row, int rowX, int rowY, int rowW,
                               int mx, int my) {
        SourceCatalog.Source src = row.group;
        boolean child = row.child != null;
        boolean all = !src.ids.isEmpty() && selected.containsAll(src.ids);
        boolean partial = !child && !all && anySelected(src.ids);
        boolean on = child ? selected.contains(row.child) : all;
        boolean hover = MeowArchiveStyle.inRect(rowX, rowY, rowW, ROW_H, mx, my)
                && MeowArchiveStyle.inRect(L.listRect.x, L.listRect.y, L.listRect.w, L.listRect.h, mx, my);
        int bg = on ? MeowArchiveStyle.ROW_SELECTED : (hover ? MeowArchiveStyle.LIST_BG : MeowArchiveStyle.LIST_BG);
        if (hover) {
            MeowArchiveStyle.fillRounded(g, rowX, rowY, rowW, ROW_H, 3,
                    on ? MeowArchiveStyle.ROW_SELECTED : MeowArchiveStyle.ROW_HOVER);
        } else if (on) {
            MeowArchiveStyle.fillRounded(g, rowX, rowY, rowW, ROW_H, 3, MeowArchiveStyle.ROW_SELECTED);
        }
        if (hover) {
            hoverTip = child ? src.name + " · " + row.child : src.tooltip();
        }
        int cbX = rowX + 4;
        MeowArchiveStyle.checkBox(g, cbX, rowY + (ROW_H - MeowArchiveStyle.checkSize()) / 2, on, partial);
        if (child) {
            int textX = cbX + MeowArchiveStyle.checkSize() + 12;
            g.text(font, MeowArchiveStyle.clamp(font, row.child, rowX + rowW - 4 - textX),
                    textX, rowY + (ROW_H - 9) / 2, on ? MeowArchiveStyle.ACCENT : MeowArchiveStyle.TEXT_COLOR, false);
            return;
        }
        boolean expandable = src.ids.size() > 1;
        int arrowW = expandable ? 12 : 0;
        int left = cbX + MeowArchiveStyle.checkSize() + 5;
        int textRight = rowX + rowW - 4 - arrowW;

        // 第一行：名称 + 提供方标签
        List<String> origins = src.origins();
        String originLabel;
        int originFg;
        int originBd;
        if (origins.size() == 1) {
            String o = origins.get(0);
            originLabel = SourceCatalog.originLabel(o);
            if (o.equals(SourceCatalog.ORIGIN_MOD)) {
                originFg = MeowArchiveStyle.TAG_MOD_FG;
                originBd = MeowArchiveStyle.TAG_MOD_BD;
            } else if (o.equals(SourceCatalog.ORIGIN_PACK)) {
                originFg = MeowArchiveStyle.TAG_PACK_FG;
                originBd = MeowArchiveStyle.TAG_PACK_BD;
            } else {
                originFg = MeowArchiveStyle.TAG_VANILLA_FG;
                originBd = MeowArchiveStyle.TAG_VANILLA_BD;
            }
        } else {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < origins.size(); i++) {
                if (i > 0) {
                    sb.append('+');
                }
                sb.append(SourceCatalog.originLabel(origins.get(i)));
            }
            originLabel = sb.toString();
            originFg = MeowArchiveStyle.TAG_MIXED_FG;
            originBd = MeowArchiveStyle.TAG_MIXED_BD;
        }
        int originW = tw(originLabel) + 6;
        int originX = textRight - originW;
        drawTag(g, originX, rowY + 2, originLabel, originFg, originBd, bg);
        int titleW = Math.max(8, originX - 4 - left);
        g.text(font, MeowArchiveStyle.clamp(font, src.name, titleW), left, rowY + 3,
                on ? MeowArchiveStyle.ACCENT : MeowArchiveStyle.TEXT_COLOR, false);

        // 第二行：命名空间 id + 按内容类型拆分的内容标签
        String ids = String.join(" · ", src.ids);
        List<TagEntry> tagEntries = sourceTagEntries(src);
        int subLeft = left;
        int subRight = rowX + rowW - 4;
        int textW = Math.max(20, subRight - subLeft);
        int budget = Math.max(20, Math.min(textW - 20, (int) Math.floor(textW * 0.6)));
        List<TagEntry> chosen = chooseTags(tagEntries, budget);
        int tagsW = 0;
        for (TagEntry tag : chosen) {
            tagsW += tw(tag.label) + 6 + 2;
        }
        if (tagsW > 0) {
            tagsW -= 2;
        }
        int tagX = subRight - tagsW;
        int idsW = Math.max(8, tagX - 4 - subLeft);
        g.text(font, MeowArchiveStyle.clamp(font, ids, idsW), subLeft, rowY + 15,
                MeowArchiveStyle.SUBTEXT_COLOR, false);
        int curX = tagX;
        for (TagEntry tag : chosen) {
            int w = tw(tag.label) + 6;
            drawTag(g, curX, rowY + 13, tag.label, tag.fg, tag.bd, bg);
            curX += w + 2;
        }

        if (expandable) {
            drawArrow(g, rowX + rowW - 10, rowY + (ROW_H - 7) / 2, expanded.contains(src.key),
                    on ? MeowArchiveStyle.ACCENT : MeowArchiveStyle.SUBTEXT_COLOR);
        }
    }

    private boolean anySelected(List<String> ids) {
        for (String id : ids) {
            if (selected.contains(id)) {
                return true;
            }
        }
        return false;
    }

    private void drawTag(GuiGraphicsExtractor g, int x, int y, String text, int fg, int bd, int bgFill) {
        int w = tw(text) + 6;
        MeowArchiveStyle.box(g, x, y, w, 11, 2, bgFill, bd);
        g.text(font, text, x + 3, y + 1, fg, false);
    }

    private void drawArrow(GuiGraphicsExtractor g, int x, int y, boolean open, int color) {
        for (int i = 0; i < 3; i++) {
            if (open) {
                g.fill(x + i, y + i, x + 7 - i, y + i + 1, color);
            } else {
                g.fill(x + i, y + i, x + i + 1, y + 7 - i, color);
            }
        }
    }

    // ---------------------------------------------------------------- 选项区
    private void renderInspector(GuiGraphicsExtractor g, int mx, int my) {
        Layout l = L;
        int ix = l.inspRect.x;
        int iy = l.inspRect.y;
        g.text(font, "导出选项", ix, iy + 3, MeowArchiveStyle.HEADER_COLOR, false);
        Rect vp = l.vp;
        int sx = vp.x - Math.round(optScroll);
        int sy = vp.y - Math.round(optScroll);
        // 视口内内容
        g.enableScissor(vp.x, vp.y, vp.x + vp.w, vp.y + vp.h);
        for (UiCard card : cards) {
            int cy = vp.y + card.y - Math.round(optScroll);
            if (cy > vp.y + vp.h || cy + card.h < vp.y) {
                continue;
            }
            MeowArchiveStyle.box(g, vp.x + card.x, cy, card.w, card.h, 4,
                    MeowArchiveStyle.PANEL2_BG, MeowArchiveStyle.CARD_BORDER);
            g.text(font, card.title, vp.x + 8, cy + 6, MeowArchiveStyle.ACCENT, false);
            if (card.meta != null && !card.meta.isEmpty()) {
                g.text(font, card.meta, vp.x + card.w - 8 - tw(card.meta), cy + 6,
                        MeowArchiveStyle.MUTED_COLOR, false);
            }
        }
        for (UiLine line : lines) {
            int ly = vp.y + line.y - Math.round(optScroll);
            g.fill(vp.x + line.x1, ly, vp.x + line.x2, ly + 1, line.color);
        }
        for (UiText text : texts) {
            int tx = vp.x + text.x;
            int ty = vp.y + text.y - Math.round(optScroll);
            if (ty > vp.y + vp.h + 2 || ty + 12 < vp.y) {
                continue;
            }
            int color = text.color;
            if (text.right) {
                g.text(font, MeowArchiveStyle.clamp(font, text.text, text.maxW),
                        tx + text.maxW - Math.min(text.maxW, tw(text.text)), ty, color, false);
            } else {
                g.text(font, MeowArchiveStyle.clamp(font, text.text, text.maxW),
                        tx, ty, color, false);
            }
        }
        for (OptControl c : controls) {
            int cx = vp.x + c.x;
            int cy = vp.y + c.y - Math.round(optScroll);
            if (cy > vp.y + vp.h || cy + c.h < vp.y) {
                continue;
            }
            boolean hover = MeowArchiveStyle.inRect(vp.x, vp.y, vp.w, vp.h, mx, my)
                    && MeowArchiveStyle.inRect(cx, cy, c.w, c.h, mx, my);
            if (hover && c.tip != null && !c.tip.isEmpty()) {
                hoverTip = c.tip;
            }
            if (c.type == OptControl.SLIDER) {
                drawSlider(g, cx, cy, c.w, c.h, c.value, c.min, c.max, hover || draggingSlider);
                continue;
            }
            if (c.type == OptControl.CHIP) {
                drawChip(g, cx, cy, c.w, c.h, c.text, c.on, hover, c.disabled);
            } else if (c.type == OptControl.SEG) {
                drawSegButton(g, new Rect(cx, cy, c.w, c.h), c.text, c.on, mx, my, null);
            } else {
                boolean disabled = "off".equals(c.style) || c.on;
                String style = c.style == null ? "" : c.style;
                if (disabled && ("primary-off".equals(style) || "danger-off".equals(style))) {
                    style = "ghost";
                }
                drawButton(g, new Rect(cx, cy, c.w, c.h), c.text, style, false, mx, my, null);
            }
        }
        g.disableScissor();
        // 滚动条
        ScrollInfo info = optScrollInfo();
        renderScrollbar(g, info, "opt", mx, my);
    }

    private void drawChip(GuiGraphicsExtractor g, int x, int y, int w, int h, String label,
                          boolean on, boolean hover, boolean disabled) {
        int fill = disabled ? MeowArchiveStyle.BUTTON_BG
                : (on ? MeowArchiveStyle.CHECKED_BG : (hover ? MeowArchiveStyle.BUTTON_BG_HOVER : MeowArchiveStyle.BUTTON_BG));
        int border = disabled ? MeowArchiveStyle.BUTTON_BORDER
                : (on ? MeowArchiveStyle.CHECKED_BORDER : (hover ? MeowArchiveStyle.ACCENT_SOFT : MeowArchiveStyle.BUTTON_BORDER));
        MeowArchiveStyle.box(g, x, y, w, h, 3, fill, border);
        int cbX = x + 5;
        MeowArchiveStyle.checkBox(g, cbX, y + (h - 9) / 2, on && !disabled);
        int tx = cbX + 9 + 4;
        int maxW = x + w - 4 - tx;
        g.text(font, MeowArchiveStyle.clamp(font, label, maxW), tx, y + (h - 9) / 2,
                (disabled ? MeowArchiveStyle.SUBTEXT_COLOR : (on ? MeowArchiveStyle.ACCENT : MeowArchiveStyle.TEXT_COLOR)), false);
    }

    private void drawSegButton(GuiGraphicsExtractor g, Rect r, String label, boolean on,
                               int mx, int my, String tip) {
        boolean hover = MeowArchiveStyle.inRect(r.x, r.y, r.w, r.h, mx, my);
        if (hover && tip != null) {
            hoverTip = tip;
        }
        int fill = on ? MeowArchiveStyle.SEG_ON_BG
                : (hover ? MeowArchiveStyle.BUTTON_BG_HOVER : MeowArchiveStyle.SEG_BG);
        int border = on ? MeowArchiveStyle.SEG_ON_BORDER
                : (hover ? MeowArchiveStyle.ACCENT_SOFT : MeowArchiveStyle.TRACK_BORDER);
        int color = on ? MeowArchiveStyle.SEG_ON_TEXT : MeowArchiveStyle.TEXT_COLOR;
        MeowArchiveStyle.box(g, r.x, r.y, r.w, r.h, 3, fill, border);
        String text = MeowArchiveStyle.clamp(font, label, r.w - 6);
        g.text(font, text, r.x + (r.w - tw(text)) / 2, r.y + (r.h - 9) / 2, color, false);
    }

    private void drawButton(GuiGraphicsExtractor g, Rect r, String label, String style,
                            boolean selected, int mx, int my, String tip) {
        boolean hover = MeowArchiveStyle.inRect(r.x, r.y, r.w, r.h, mx, my);
        if (hover && tip != null) {
            hoverTip = tip;
        }
        int fill;
        int border;
        int color;
        if ("primary".equals(style)) {
            fill = hover ? MeowArchiveStyle.PRIMARY_BG_HOVER : MeowArchiveStyle.PRIMARY_BG;
            border = MeowArchiveStyle.PRIMARY_BORDER;
            color = MeowArchiveStyle.PRIMARY_TEXT;
        } else if ("danger".equals(style)) {
            fill = hover ? MeowArchiveStyle.BUTTON_BG_HOVER : MeowArchiveStyle.BUTTON_BG;
            border = hover ? MeowArchiveStyle.ACCENT_SOFT : MeowArchiveStyle.BUTTON_BORDER;
            color = MeowArchiveStyle.DANGER;
        } else if ("disabled".equals(style)) {
            fill = MeowArchiveStyle.BUTTON_BG;
            border = MeowArchiveStyle.BUTTON_BORDER;
            color = MeowArchiveStyle.SUBTEXT_COLOR;
        } else if ("ghost".equals(style)) {
            fill = hover ? MeowArchiveStyle.BUTTON_BG_HOVER : MeowArchiveStyle.BUTTON_BG;
            border = hover ? MeowArchiveStyle.ACCENT_SOFT : MeowArchiveStyle.BUTTON_BORDER;
            color = MeowArchiveStyle.TEXT_COLOR;
        } else {
            fill = selected ? MeowArchiveStyle.CHECKED_BG
                    : (hover ? MeowArchiveStyle.BUTTON_BG_HOVER : MeowArchiveStyle.BUTTON_BG);
            border = selected ? MeowArchiveStyle.CHECKED_BORDER
                    : (hover ? MeowArchiveStyle.ACCENT_SOFT : MeowArchiveStyle.BUTTON_BORDER);
            color = MeowArchiveStyle.TEXT_COLOR;
        }
        int radius = r.h <= 16 ? 2 : 3;
        MeowArchiveStyle.box(g, r.x, r.y, r.w, r.h, radius, fill, border);
        String text = MeowArchiveStyle.clamp(font, label, r.w - 6);
        g.text(font, text, r.x + (r.w - tw(text)) / 2, r.y + (r.h - 9) / 2, color, false);
    }

    private void drawSlider(GuiGraphicsExtractor g, int x, int y, int w, int h, float value,
                            float min, float max, boolean hot) {
        int trackY = y + (h - 6) / 2;
        MeowArchiveStyle.box(g, x, trackY, w, 6, 2, MeowArchiveStyle.TRACK_BG,
                MeowArchiveStyle.TRACK_BORDER);
        float t = max <= min ? 0.0F : clampFloat((value - min) / (max - min), 0.0F, 1.0F);
        int handleX = x + Math.round(t * (w - 5));
        if (handleX > x + 1) {
            g.fill(x + 1, trackY + 1, handleX + 1, trackY + 5, MeowArchiveStyle.ACCENT);
        }
        MeowArchiveStyle.box(g, handleX, y + (h - 14) / 2, 5, 14, 2,
                hot ? MeowArchiveStyle.PRIMARY_BG_HOVER : MeowArchiveStyle.ACCENT,
                MeowArchiveStyle.PRIMARY_BORDER);
    }

    private void renderScrollbar(GuiGraphicsExtractor g, ScrollInfo info, String key, int mx, int my) {
        if (!info.visible) {
            return;
        }
        boolean hoverTrack = MeowArchiveStyle.inRect(info.trackX, info.trackY, info.trackW,
                info.trackH, mx, my);
        boolean hoverThumb = MeowArchiveStyle.inRect(info.trackX, info.thumbY, info.trackW,
                info.thumbH, mx, my);
        boolean dragging = key.equals(dragScroll);
        MeowArchiveStyle.box(g, info.trackX, info.trackY, info.trackW, info.trackH, 2,
                MeowArchiveStyle.TRACK_BG, MeowArchiveStyle.TRACK_BORDER);
        if (hoverThumb || dragging) {
            hoverTip = "拖动滚动，或直接用滚轮";
        }
        int fill = (hoverThumb || dragging) ? MeowArchiveStyle.THUMB_HOVER : MeowArchiveStyle.THUMB;
        MeowArchiveStyle.fillRounded(g, info.trackX, info.thumbY, info.trackW, info.thumbH, 2, fill);
    }

    // ---------------------------------------------------------------- 底部状态与操作
    private void renderFooter(GuiGraphicsExtractor g, int mx, int my) {
        Layout l = L;
        int x = l.bodyX;
        int w = l.bodyW;
        g.fill(x, l.separatorY, x + w, l.separatorY + 1, MeowArchiveStyle.SEPARATOR);

        ExportService service = ExportService.get();
        StructureExportService structure = StructureExportService.get();
        boolean structRunning = structure.isRunning();
        boolean serviceRunning = service.isRunning();
        boolean structPending = !structRunning && structure.hasPending();
        boolean waitingPack = !serviceRunning && DatapackItemExport.hasPending();
        boolean job = structRunning || serviceRunning || waitingPack || structPending;

        String label;
        String detail = "";
        double fraction = 0.0;
        int labelColor = job ? MeowArchiveStyle.ACCENT : MeowArchiveStyle.TEXT_COLOR;
        if (structRunning) {
            fraction = structure.progressFraction();
            label = "导出中：" + structure.currentLabel();
            detail = ExportHud.detail(structure.done(), structure.total(), fraction,
                    structure.phaseText());
        } else if (serviceRunning) {
            fraction = service.progressFraction();
            label = "导出中：" + service.currentLabel();
            detail = service.done() + " / " + service.total() + "  "
                    + String.format(Locale.ROOT, "%.2f%%", fraction * 100.0);
            String phase = io.github.zgxhzhr.meowarchive.exporter.recipe.RecipeBatchExport
                    .phaseLabel();
            if (!phase.isEmpty()) {
                detail += "  · " + phase;
            }
            List<String> log = service.recentLog();
            if (!log.isEmpty()) {
                detail += " · " + log.get(log.size() - 1);
            }
        } else if (waitingPack) {
            label = "准备导出数据包物品…";
        } else if (structPending) {
            label = "准备导出结构 / 群系 / 维度…";
        } else {
            // 空闲态：在本地提示与两个导出服务的最新结果里取时间最新的一条
            String best = "";
            long bestAt = Long.MIN_VALUE;
            int bestColor = MeowArchiveStyle.SUBTEXT_COLOR;
            if (!message.isEmpty()) {
                best = message;
                bestAt = messageAt;
                bestColor = MeowArchiveStyle.ACCENT;
            }
            if (!service.error().isEmpty() && service.lastResultAt() >= bestAt) {
                best = service.error();
                bestAt = service.lastResultAt();
                bestColor = MeowArchiveStyle.DANGER;
            } else if (!service.lastResult().isEmpty() && service.lastResultAt() >= bestAt) {
                best = service.lastResult();
                bestAt = service.lastResultAt();
                bestColor = MeowArchiveStyle.ACCENT;
            }
            if (!structure.lastResult().isEmpty() && structure.lastResultAt() >= bestAt) {
                best = structure.lastResult();
                bestAt = structure.lastResultAt();
                bestColor = structure.lastResult().contains("失败") ? MeowArchiveStyle.DANGER
                        : MeowArchiveStyle.ACCENT;
            }
            if (!DatapackItemExport.queueError().isEmpty() && best.isEmpty()) {
                best = DatapackItemExport.queueError();
                bestColor = MeowArchiveStyle.DANGER;
            }
            if (best.isEmpty()) {
                best = "就绪 · 手持喵呜机中键点击实体可单独渲染";
                bestColor = MeowArchiveStyle.SUBTEXT_COLOR;
            }
            label = best;
            labelColor = bestColor;
            detail = "输出：" + ExporterConfig.get().outputPath();
        }

        int sy = l.footerY;
        if (l.compact) {
            String text = label + (job ? " " + String.format(Locale.ROOT, "%.1f%%", fraction * 100.0) : "");
            g.text(font, MeowArchiveStyle.clamp(font, text, w), x, sy, labelColor, false);
            if (job) {
                int trackY = sy + 11;
                g.fill(x, trackY, x + w, trackY + 2, MeowArchiveStyle.PROGRESS_TRACK);
                int fw = Math.round(w * clampFloat((float) fraction, 0.0F, 1.0F));
                if (fw > 0) {
                    g.fill(x, trackY, x + fw, trackY + 2, MeowArchiveStyle.ACCENT);
                }
            }
        } else if (job) {
            g.text(font, MeowArchiveStyle.clamp(font, label, w), x, sy,
                    MeowArchiveStyle.ACCENT, false);
            int trackY = sy + 12;
            MeowArchiveStyle.box(g, x, trackY, w, 6, 2, MeowArchiveStyle.PROGRESS_TRACK,
                    MeowArchiveStyle.TRACK_BORDER);
            int fw = Math.round((w - 2) * clampFloat((float) fraction, 0.0F, 1.0F));
            if (fw > 0) {
                MeowArchiveStyle.fillRounded(g, x + 1, trackY + 1, fw, 4, 1,
                        MeowArchiveStyle.ACCENT);
            }
            g.text(font, MeowArchiveStyle.clamp(font, detail, w), x, sy + 20,
                    MeowArchiveStyle.SUBTEXT_COLOR, false);
        } else {
            g.text(font, MeowArchiveStyle.clamp(font, label, w), x, sy, labelColor, false);
            g.text(font, MeowArchiveStyle.clamp(font, detail, w), x, sy + 12,
                    MeowArchiveStyle.SUBTEXT_COLOR, false);
        }

        for (int i = 0; i < l.actions.length; i++) {
            Rect r = l.actions[i];
            String act = l.actionActs[i];
            String style;
            String tip;
            boolean enabled = true;
            switch (act) {
                case "start" -> {
                    style = "primary";
                    enabled = !job;
                    tip = enabled ? "按当前选择开始导出" : "已有任务在运行";
                }
                case "cancel" -> {
                    style = "danger";
                    enabled = job;
                    tip = enabled ? "中断当前导出" : "当前没有进行中的导出";
                }
                case "open" -> {
                    style = "";
                    tip = "打开导出输出目录";
                }
                default -> {
                    style = "ghost";
                    tip = "关闭界面（Esc）";
                }
            }
            if (!enabled) {
                style = "ghost";
            }
            boolean hover = enabled && MeowArchiveStyle.inRect(r.x, r.y, r.w, r.h, mx, my);
            if (hover) {
                hoverTip = tip;
            }
            if (enabled) {
                drawButton(g, r, l.actionLabels[i], style, false, mx, my, null);
            } else {
                // 禁用态：淡色显示
                MeowArchiveStyle.box(g, r.x, r.y, r.w, r.h, 3, MeowArchiveStyle.PANEL2_BG,
                        MeowArchiveStyle.TRACK_BORDER);
                String text = MeowArchiveStyle.clamp(font, l.actionLabels[i], r.w - 6);
                g.text(font, text, r.x + (r.w - tw(text)) / 2, r.y + (r.h - 9) / 2,
                        MeowArchiveStyle.MUTED_COLOR, false);
            }
        }
    }

    private void drawTooltip(GuiGraphicsExtractor g, String tip, int mx, int my) {
        int maxW = Math.min(180, vw - 20);
        List<String> lines = wrapText(tip, maxW);
        int boxW = 8;
        for (String line : lines) {
            boxW = Math.max(boxW, font.width(line) + 8);
        }
        int boxH = lines.size() * 11 + 5;
        int bx = clampInt(mx + 8, 2, Math.max(2, vw - boxW - 2));
        int by = my + 10;
        if (by + boxH > vh - 2) {
            by = Math.max(2, my - boxH - 6);
        }
        MeowArchiveStyle.box(g, bx, by, boxW, boxH, 3, 0xF52C3557, 0xFF5668D4);
        for (int i = 0; i < lines.size(); i++) {
            g.text(font, lines.get(i), bx + 4, by + 3 + i * 11, 0xFFF4F6FF, false);
        }
    }

    private List<String> wrapText(String text, int maxW) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) {
            return out;
        }
        StringBuilder line = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\n') {
                out.add(line.toString());
                line.setLength(0);
                continue;
            }
            String next = line.toString() + c;
            if (font.width(next) > maxW && line.length() > 0) {
                out.add(line.toString());
                line.setLength(0);
            }
            line.append(c);
        }
        if (line.length() > 0) {
            out.add(line.toString());
        }
        return out;
    }

    // ---------------------------------------------------------------- 选项卡片构建
    private void buildControls() {
        controls.clear();
        cards.clear();
        texts.clear();
        lines.clear();
        Layout l = L;
        if (l.vp == null) {
            optContentH = 0;
            return;
        }
        int vpW = l.vp.w;
        int cardW = Math.max(60, vpW - 10);
        int innerX = 8;
        int innerW = Math.max(20, cardW - 16);
        int y = 0;
        int ctlH = 20;

        // 1. 导出模式
        {
            int c0 = controls.size(), t0 = texts.size(), l0 = lines.size();
            int bodyTop = 22;
            String[] labels = {"完整", "仅数据", "仅图标"};
            ExportMode[] modes = {ExportMode.FULL, ExportMode.JSON_ONLY, ExportMode.ICONS_ONLY};
            int segGap = 4;
            int base = Math.max(20, (innerW - segGap * 2) / 3);
            int curX = innerX;
            for (int i = 0; i < 3; i++) {
                int sw = i == 2 ? innerX + innerW - curX : base;
                final ExportMode target = modes[i];
                OptControl c = new OptControl();
                c.type = OptControl.SEG;
                c.x = curX;
                c.y = bodyTop;
                c.w = sw;
                c.h = ctlH;
                c.text = labels[i];
                c.on = mode == target;
                c.tip = target.label;
                c.action = () -> mode = target;
                controls.add(c);
                curX += sw + segGap;
            }
            String meta = modeShort(mode);
            int h = bodyTop + ctlH + 8;
            offsetFrom(c0, t0, l0, y);
            cards.add(new UiCard(0, y, cardW, h, "导出模式", meta));
            y += h + 6;
        }

        // 2. 导出内容 + 图标尺寸
        {
            int c0 = controls.size(), t0 = texts.size(), l0 = lines.size();
            String[][] defs = {
                    {"物品 / 方块", "items", "导出物品与方块图标"},
                    {"实体", "entities", "导出实体图标"},
                    {"效果", "effects", "导出状态效果图标"},
                    {"流体", "fluids", "导出流体图标"},
                    {"结构", "structures", "导出结构定义与模型；按来源区分模组或纯数据包，图标导完后自动接着导出"},
                    {"群系", "biomes", "导出群系定义 + 一块真实地形切片（2×2 区块）；按来源区分模组或纯数据包"},
                    {"维度", "dimensions", "导出维度定义 + 一块真实地形切片（2×2 区块）；按来源区分模组或纯数据包"}
            };
            int cols = innerW >= 300 ? 3 : (innerW >= 130 ? 2 : 1);
            int gap = 4;
            int cw = Math.max(20, (innerW - (cols - 1) * gap) / cols);
            int cur = 22;
            for (int i = 0; i < defs.length; i++) {
                int cx = innerX + (i % cols) * (cw + gap);
                int cy = cur + (i / cols) * 24;
                OptControl c = new OptControl();
                c.type = OptControl.CHIP;
                c.x = cx;
                c.y = cy;
                c.w = cw;
                c.h = ctlH;
                final String fieldKey = defs[i][1];
                c.text = defs[i][0];
                final boolean blocked = "structures".equals(fieldKey) || "biomes".equals(fieldKey) || "dimensions".equals(fieldKey);
                c.disabled = blocked;
                c.on = !blocked && fieldValue(fieldKey);
                c.tip = blocked ? RESTRICTED_TIP : defs[i][2];
                c.action = () -> toggleField(fieldKey);
                controls.add(c);
            }
            int chipRows = (defs.length + cols - 1) / cols;
            cur += chipRows * 24 + 1;
            texts.add(new UiText(innerX, cur, "图标尺寸", MeowArchiveStyle.SUBTEXT_COLOR, innerW, false));
            cur += 12;
            int sizeGap = 4;
            int scols = innerW >= 130 ? 2 : 1;
            int sw = Math.max(20, (innerW - (scols - 1) * sizeGap) / scols);
            String[][] sizes = {
                    {"32×32", "size32", "导出 32×32 小图标"},
                    {"128×128", "size128", "导出 128×128 大图标"}
            };
            int sizeStart = cur;
            for (int i = 0; i < sizes.length; i++) {
                int cx = innerX + (i % scols) * (sw + sizeGap);
                int cy = sizeStart + (i / scols) * 24;
                OptControl c = new OptControl();
                c.type = OptControl.CHIP;
                c.x = cx;
                c.y = cy;
                c.w = sw;
                c.h = ctlH;
                final String sizeKey = sizes[i][1];
                c.text = sizes[i][0];
                c.on = fieldValue(sizeKey);
                c.tip = sizes[i][2];
                c.action = () -> toggleField(sizeKey);
                controls.add(c);
            }
            int sizeRows = (sizes.length + scols - 1) / scols;
            cur = sizeStart + sizeRows * 24 - 2;
            List<String> originLines = new ArrayList<>();
            if (structures) {
                originLines.add("结构来源：" + originSummary(SourceCatalog.KIND_STRUCTURE));
            }
            if (biomes) {
                originLines.add("群系来源：" + originSummary(SourceCatalog.KIND_BIOME));
            }
            if (dimensions) {
                originLines.add("维度来源：" + originSummary(SourceCatalog.KIND_DIMENSION));
            }
            if (!originLines.isEmpty()) {
                lines.add(new UiLine(innerX, innerX + innerW, cur + 2, MeowArchiveStyle.LINE_COLOR));
                for (int i = 0; i < originLines.size(); i++) {
                    texts.add(new UiText(innerX, cur + 7 + i * 11, originLines.get(i),
                            MeowArchiveStyle.SUBTEXT_COLOR, innerW, false));
                }
                cur += 7 + originLines.size() * 11 + 2;
            }
            int picked = 0;
            for (int i = 0; i < defs.length; i++) {
                if (fieldValue(defs[i][1])) {
                    picked++;
                }
            }
            for (int i = 0; i < sizes.length; i++) {
                if (fieldValue(sizes[i][1])) {
                    picked++;
                }
            }
            int h = cur + 8;
            offsetFrom(c0, t0, l0, y);
            cards.add(new UiCard(0, y, cardW, h, "导出内容", "已选 " + picked + " 项"));
            y += h + 6;
        }

        // 3. 渲染方式
        {
            int c0 = controls.size(), t0 = texts.size(), l0 = lines.size();
            int cur = 22;
            texts.add(new UiText(innerX, cur, "物品图标", MeowArchiveStyle.SUBTEXT_COLOR, innerW, false));
            cur += 11;
            {
                int sw = Math.max(20, (innerW - 4) / 2);
                OptControl a = segControl(innerX, cur, sw, "线路一",
                        itemRenderMode == ItemRenderMode.VANILLA,
                        "物品：线路一 · 原版物品栏渲染，与游戏内一致",
                        () -> setItemRenderMode(ItemRenderMode.VANILLA));
                OptControl b = segControl(innerX + sw + 4, cur, innerW - sw - 4, "线路二",
                        itemRenderMode == ItemRenderMode.OFFSCREEN,
                        "物品：线路二 · 离屏自绘，3D 方块偏亮",
                        () -> setItemRenderMode(ItemRenderMode.OFFSCREEN));
                controls.add(a);
                controls.add(b);
            }
            cur += 24;
            texts.add(new UiText(innerX, cur, "实体图标", MeowArchiveStyle.SUBTEXT_COLOR, innerW, false));
            cur += 11;
            {
                int sw = Math.max(20, (innerW - 4) / 2);
                OptControl a = segControl(innerX, cur, sw, "离屏渲染",
                        entityRenderMode == EntityRenderMode.OFFSCREEN,
                        "实体：离屏渲染，速度快、不移动玩家",
                        () -> setEntityRenderMode(EntityRenderMode.OFFSCREEN));
                OptControl b = segControl(innerX + sw + 4, cur, innerW - sw - 4, "虚空生成",
                        entityRenderMode == EntityRenderMode.CAPTURE,
                        "实体：虚空维度真实生成后，用单实体导出逻辑渲染，会临时移动玩家",
                        () -> setEntityRenderMode(EntityRenderMode.CAPTURE));
                controls.add(a);
                controls.add(b);
            }
            cur += 25;
            texts.add(new UiText(innerX, cur, "图标亮度", MeowArchiveStyle.TEXT_COLOR,
                    Math.max(20, innerW - 44), false));
            String valueText = String.format(Locale.ROOT, "%.2f×", brightness);
            texts.add(new UiText(innerX + innerW - 44, cur, valueText,
                    MeowArchiveStyle.SUBTEXT_COLOR, 44, true));
            cur += 12;
            int resetW = 42;
            int sliderW = Math.max(20, innerW - resetW - 4);
            OptControl slider = new OptControl();
            slider.type = OptControl.SLIDER;
            slider.x = innerX;
            slider.y = cur;
            slider.w = sliderW;
            slider.h = 16;
            slider.min = 0.5F;
            slider.max = 3.0F;
            slider.value = brightness;
            slider.tip = "图标亮度 0.5× ~ 3.0×";
            controls.add(slider);
            OptControl reset = new OptControl();
            reset.type = OptControl.BUTTON;
            reset.x = innerX + innerW - resetW;
            reset.y = cur;
            reset.w = resetW;
            reset.h = 16;
            reset.text = "默认";
            reset.style = "ghost";
            reset.tip = "恢复默认亮度 1.00×";
            reset.action = () -> {
                brightness = 1.0F;
                ExporterConfig.get().iconBrightness = 1.0F;
                ExporterConfig.save();
            };
            controls.add(reset);
            cur += 20;
            texts.add(new UiText(innerX, cur, "虚空生成位置（仅实体）",
                    MeowArchiveStyle.SUBTEXT_COLOR, innerW, false));
            cur += 11;
            {
                int sw = Math.max(20, (innerW - 4) / 2);
                OptControl a = segControl(innerX, cur, sw, "速度优先", !voidQuality,
                        "固定位置，速度更快", () -> setVoidQuality(false));
                OptControl b = segControl(innerX + sw + 4, cur, innerW - sw - 4, "质量优先", voidQuality,
                        "每次换槽位，减少残留影响", () -> setVoidQuality(true));
                controls.add(a);
                controls.add(b);
            }
            cur += 20;
            int h = cur + 8;
            offsetFrom(c0, t0, l0, y);
            cards.add(new UiCard(0, y, cardW, h, "渲染方式", ""));
            y += h + 6;
        }

        // 4. 快捷工具
        {
            int c0 = controls.size(), t0 = texts.size(), l0 = lines.size();
            int cur = 22;
            OptControl pick = new OptControl();
            pick.type = OptControl.BUTTON;
            pick.x = innerX;
            pick.y = cur;
            pick.w = innerW;
            pick.h = ctlH;
            pick.text = "单个图标…";
            pick.style = "";
            pick.tip = "打开目标选择器，导出单个图标";
            pick.action = () -> Minecraft.getInstance().gui.setScreen(
                    new TargetPickerScreen(this, pickerRequest()));
            controls.add(pick);
            cur += 24;
            if (io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi.available()) {
                OptControl recipe = new OptControl();
                recipe.type = OptControl.BUTTON;
                recipe.x = innerX;
                recipe.y = cur;
                recipe.w = innerW;
                recipe.h = ctlH;
                recipe.text = "导出配方";
                recipe.style = "";
                recipe.tip = "选择联动模组后导出 JEI 配方与界面底图（需要配方提供方）";
                recipe.action = this::openRecipeScreen;
                controls.add(recipe);
                cur += 24;
            }
            int h = cur + 4;
            offsetFrom(c0, t0, l0, y);
            cards.add(new UiCard(0, y, cardW, h, "快捷工具", ""));
            y += h + 6;
        }

        optContentH = Math.max(0, y - 6);
        float maxScroll = Math.max(0.0F, optContentH - l.vp.h);
        optScroll = clampFloat(optScroll, 0.0F, maxScroll);
    }

    /** 卡片内的控件 / 文字 / 分隔线先按卡片内坐标构建，最后统一加上卡片顶部偏移。 */
    private void offsetFrom(int c0, int t0, int l0, int dy) {
        for (int i = c0; i < controls.size(); i++) {
            controls.get(i).y += dy;
        }
        for (int i = t0; i < texts.size(); i++) {
            texts.get(i).y += dy;
        }
        for (int i = l0; i < lines.size(); i++) {
            lines.get(i).y += dy;
        }
    }

    private OptControl segControl(int x, int y, int w, String text, boolean on, String tip,
                                  Runnable action) {
        OptControl c = new OptControl();
        c.type = OptControl.SEG;
        c.x = x;
        c.y = y;
        c.w = w;
        c.h = 20;
        c.text = text;
        c.on = on;
        c.tip = tip;
        c.action = action;
        return c;
    }

    private String modeShort(ExportMode m) {
        if (m == null) {
            return "完整";
        }
        return switch (m) {
            case FULL -> "完整";
            case JSON_ONLY -> "仅数据";
            case ICONS_ONLY -> "仅图标";
            default -> "完整";
        };
    }

    private boolean fieldValue(String field) {
        return switch (field) {
            case "items" -> items;
            case "entities" -> entities;
            case "effects" -> effects;
            case "fluids" -> fluids;
            case "structures" -> structures;
            case "biomes" -> biomes;
            case "dimensions" -> dimensions;
            case "size32" -> size32;
            case "size128" -> size128;
            default -> false;
        };
    }

    private void toggleField(String field) {
        if ("structures".equals(field) || "biomes".equals(field) || "dimensions".equals(field)) {
            return;
        }
        switch (field) {
            case "items" -> items = !items;
            case "entities" -> entities = !entities;
            case "effects" -> effects = !effects;
            case "fluids" -> fluids = !fluids;
            case "structures" -> structures = !structures;
            case "biomes" -> biomes = !biomes;
            case "dimensions" -> dimensions = !dimensions;
            case "size32" -> size32 = !size32;
            case "size128" -> size128 = !size128;
            default -> {
            }
        }
    }

    private String originSummary(String kind) {
        Set<String> seen = new java.util.HashSet<>();
        int vanilla = 0;
        int mod = 0;
        int pack = 0;
        for (String ns : selected) {
            SourceCatalog.Source src = catalog == null ? null : catalog.byNs.get(ns);
            if (src == null || !seen.add(src.key)) {
                continue;
            }
            boolean v = false;
            boolean m = false;
            boolean p = false;
            for (SourceCatalog.Part part : src.parts) {
                if (!part.kinds.contains(kind)) {
                    continue;
                }
                if (part.origin.equals(SourceCatalog.ORIGIN_PACK)) {
                    p = true;
                } else if (part.origin.equals(SourceCatalog.ORIGIN_VANILLA)) {
                    v = true;
                } else {
                    m = true;
                }
            }
            if (v) {
                vanilla++;
            }
            if (m) {
                mod++;
            }
            if (p) {
                pack++;
            }
        }
        List<String> parts = new ArrayList<>();
        if (vanilla > 0) {
            parts.add("原版 " + vanilla);
        }
        if (mod > 0) {
            parts.add("模组 " + mod);
        }
        if (pack > 0) {
            parts.add("数据包 " + pack);
        }
        return parts.isEmpty() ? "未选择" : String.join(" · ", parts);
    }

    /** 某个来源按内容类型拆分的标签：如 结构·模 / 结构·包 / 物品·模。 */
    private List<TagEntry> sourceTagEntries(SourceCatalog.Source src) {
        // 列表第二行只展示最关键的 4 类；实体 / 效果 / 流体仍在搜索与悬停提示里
        String[] order = {SourceCatalog.KIND_STRUCTURE, SourceCatalog.KIND_ITEM,
                SourceCatalog.KIND_BIOME, SourceCatalog.KIND_DIMENSION};
        Set<String> originSet = new java.util.LinkedHashSet<>();
        for (SourceCatalog.Part part : src.parts) {
            if (!part.kinds.isEmpty()) {
                originSet.add(part.origin);
            }
        }
        // 单一提供方（绝大多数模组 / 纯数据包）只写内容名；混装来源才在冒号后缀标明模/包
        boolean mixedOrigin = originSet.size() > 1;
        List<TagEntry> out = new ArrayList<>();
        for (String kind : order) {
            boolean v = false;
            boolean m = false;
            boolean p = false;
            for (SourceCatalog.Part part : src.parts) {
                if (!part.kinds.contains(kind)) {
                    continue;
                }
                if (part.origin.equals(SourceCatalog.ORIGIN_VANILLA)) {
                    v = true;
                } else if (part.origin.equals(SourceCatalog.ORIGIN_MOD)) {
                    m = true;
                } else {
                    p = true;
                }
            }
            if (!v && !m && !p) {
                continue;
            }
            StringBuilder suffix = new StringBuilder();
            if (v) {
                suffix.append(SourceCatalog.originAbbr(SourceCatalog.ORIGIN_VANILLA));
            }
            if (m) {
                suffix.append(SourceCatalog.originAbbr(SourceCatalog.ORIGIN_MOD));
            }
            if (p) {
                suffix.append(SourceCatalog.originAbbr(SourceCatalog.ORIGIN_PACK));
            }
            int fg;
            int bd;
            switch (kind) {
                case SourceCatalog.KIND_ITEM -> {
                    fg = MeowArchiveStyle.CTAG_ITEM_FG;
                    bd = MeowArchiveStyle.CTAG_ITEM_BD;
                }
                case SourceCatalog.KIND_STRUCTURE -> {
                    fg = MeowArchiveStyle.CTAG_STRUCT_FG;
                    bd = MeowArchiveStyle.CTAG_STRUCT_BD;
                }
                case SourceCatalog.KIND_BIOME -> {
                    fg = MeowArchiveStyle.CTAG_BIOME_FG;
                    bd = MeowArchiveStyle.CTAG_BIOME_BD;
                }
                case SourceCatalog.KIND_DIMENSION -> {
                    fg = MeowArchiveStyle.CTAG_DIM_FG;
                    bd = MeowArchiveStyle.CTAG_DIM_BD;
                }
                default -> {
                    fg = MeowArchiveStyle.CTAG_MORE_FG;
                    bd = MeowArchiveStyle.CTAG_MORE_BD;
                }
            }
            out.add(new TagEntry(mixedOrigin ? kind + "·" + suffix : kind, fg, bd));
        }
        return out;
    }

    private List<TagEntry> chooseTags(List<TagEntry> entries, int budget) {
        List<TagEntry> shown = new ArrayList<>();
        int used = 0;
        for (TagEntry entry : entries) {
            int w = tw(entry.label) + 6 + (shown.isEmpty() ? 0 : 2);
            if (used + w > budget) {
                break;
            }
            shown.add(entry);
            used += w;
        }
        int remain = entries.size() - shown.size();
        if (remain > 0) {
            String more = "+" + remain;
            int w = tw(more) + 6 + (shown.isEmpty() ? 0 : 2);
            if (used + w <= budget) {
                shown.add(new TagEntry(more, MeowArchiveStyle.CTAG_MORE_FG,
                        MeowArchiveStyle.CTAG_MORE_BD));
            } else if (shown.size() > 1) {
                shown.remove(shown.size() - 1);
            }
        }
        return shown;
    }

    // ---------------------------------------------------------------- 滚动条信息
    private ScrollInfo nsScrollInfo() {
        Rect lr = L.listRect;
        if (lr == null) {
            return new ScrollInfo();
        }
        ScrollInfo info = new ScrollInfo();
        int contentH = rows.size() * ROW_STEP + 4;
        if (contentH <= lr.h) {
            return info;
        }
        info.visible = true;
        info.maxScroll = contentH - lr.h;
        info.scroll = clampFloat(nsScroll, 0.0F, info.maxScroll);
        info.trackX = lr.x + lr.w - 7;
        info.trackY = lr.y + 2;
        info.trackW = 5;
        info.trackH = lr.h - 4;
        info.thumbH = Math.max(14, Math.min(info.trackH,
                Math.round(info.trackH * lr.h / (float) contentH)));
        float progress = info.maxScroll <= 0 ? 0.0F : info.scroll / info.maxScroll;
        info.thumbY = info.trackY + Math.round((info.trackH - info.thumbH) * progress);
        return info;
    }

    private ScrollInfo optScrollInfo() {
        Layout l = L;
        if (l.vp == null || l.vp.h <= 0) {
            return new ScrollInfo();
        }
        ScrollInfo info = new ScrollInfo();
        if (optContentH <= l.vp.h) {
            return info;
        }
        info.visible = true;
        info.maxScroll = optContentH - l.vp.h;
        info.scroll = clampFloat(optScroll, 0.0F, info.maxScroll);
        info.trackX = l.vp.x + l.vp.w - 7;
        info.trackY = l.vp.y;
        info.trackW = 5;
        info.trackH = l.vp.h;
        info.thumbH = Math.max(14, Math.min(info.trackH,
                Math.round(info.trackH * l.vp.h / Math.max(1.0F, optContentH))));
        float progress = info.maxScroll <= 0 ? 0.0F : info.scroll / info.maxScroll;
        info.thumbY = info.trackY + Math.round((info.trackH - info.thumbH) * progress);
        return info;
    }

    // ---------------------------------------------------------------- 输入
    private double toVX(double mouseX) {
        return mouseX / vscale;
    }

    private double toVY(double mouseY) {
        return mouseY / vscale;
    }

    private boolean isBusy() {
        return ExportService.get().isRunning() || StructureExportService.get().isRunning()
                || StructureExportService.get().hasPending() || DatapackItemExport.hasPending();
    }

    private void setMessage(String text) {
        message = text == null ? "" : text;
        messageAt = message.isEmpty() ? Long.MIN_VALUE : System.currentTimeMillis();
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        double mouseX = event.x();
        double mouseY = event.y();
        // 26.3 起使用 SDL 鼠标按键编号，左键为 1（GLFW 旧编号为 0）
        if (event.button() != 1) {
            return super.mouseClicked(event, doubleClick);
        }
        int mx = (int) Math.floor(toVX(mouseX));
        int my = (int) Math.floor(toVY(mouseY));
        prepareCanvas();
        computeLayout();
        buildControls();
        Layout l = L;
        if (clickRect(l.selection, mx, my)) {
            searchFocused = false;
            return true;
        }
        // 底部操作按钮
        for (int i = 0; i < l.actions.length; i++) {
            Rect r = l.actions[i];
            if (!clickRect(r, mx, my)) {
                continue;
            }
            searchFocused = false;
            switch (l.actionActs[i]) {
                case "start" -> {
                    if (!isBusy()) {
                        start();
                    }
                }
                case "cancel" -> cancelExport();
                case "open" -> openOutput();
                default -> onClose();
            }
            return true;
        }
        // 窄屏切换页签
        if (l.narrow) {
            if (clickRect(l.tabNs, mx, my)) {
                narrowTab = 0;
                searchFocused = false;
                return true;
            }
            if (clickRect(l.tabOpt, mx, my)) {
                narrowTab = 1;
                searchFocused = false;
                return true;
            }
        }
        // 搜索框
        if (l.searchRect != null && clickRect(l.searchRect, mx, my)) {
            searchFocused = true;
            caret = search.length();
            return true;
        }
        // 选项区滚动条 / 内容
        if (l.inspRect != null && clickRect(l.inspRect, mx, my)) {
            searchFocused = false;
            ScrollInfo info = optScrollInfo();
            if (info.visible && clickScrollbar(info, "opt", mx, my)) {
                return true;
            }
            if (clickRect(l.vp, mx, my)) {
                int relY = my - l.vp.y + Math.round(optScroll);
                for (int i = controls.size() - 1; i >= 0; i--) {
                    OptControl c = controls.get(i);
                    if (mx < l.vp.x + c.x || mx >= l.vp.x + c.x + c.w
                            || relY < c.y || relY >= c.y + c.h) {
                        continue;
                    }
                    if (c.type == OptControl.SLIDER) {
                        draggingSlider = true;
                        applySlider(mx);
                        return true;
                    }
                    if (c.action != null) {
                        c.action.run();
                        return true;
                    }
                }
            }
            return true;
        }
        // 来源列表
        if (l.sideRect != null && clickRect(l.sideRect, mx, my)) {
            searchFocused = false;
            ScrollInfo info = nsScrollInfo();
            if (info.visible && clickScrollbar(info, "ns", mx, my)) {
                return true;
            }
            Rect lr = l.listRect;
            if (clickRect(lr, mx, my) && !rows.isEmpty()) {
                int rowX = lr.x + 2;
                int rowW = lr.w - SB_GUTTER - 4;
                if (mx >= rowX && mx < rowX + rowW) {
                    float rel = (float) (my - lr.y - LIST_PAD + nsScroll);
                    int idx = (int) Math.floor(rel / ROW_STEP);
                    int rowTop = lr.y + LIST_PAD + idx * ROW_STEP - Math.round(nsScroll);
                    if (idx >= 0 && idx < rows.size()
                            && my >= rowTop && my < rowTop + ROW_H) {
                        if (handleRowClick(rows.get(idx), mx, rowX)) {
                            return true;
                        }
                    }
                }
            }
            return true;
        }
        searchFocused = false;
        return super.mouseClicked(event, doubleClick);
    }

    private boolean handleRowClick(Row row, int mx, int rowX) {
        SourceCatalog.Source src = row.group;
        if (row.child != null) {
            if (!selected.remove(row.child)) {
                selected.add(row.child);
            }
            return true;
        }
        boolean onBox = mx < rowX + 4 + MeowArchiveStyle.checkSize() + 2;
        if (!onBox && src.ids.size() > 1) {
            if (!expanded.remove(src.key)) {
                expanded.add(src.key);
            }
            refreshRows();
            return true;
        }
        if (selected.containsAll(src.ids)) {
            selected.removeAll(src.ids);
        } else {
            selected.addAll(src.ids);
        }
        return true;
    }

    private boolean clickRect(Rect r, int mx, int my) {
        return r != null && MeowArchiveStyle.inRect(r.x, r.y, r.w, r.h, mx, my);
    }

    private boolean clickScrollbar(ScrollInfo info, String key, int mx, int my) {
        if (!MeowArchiveStyle.inRect(info.trackX, info.trackY, info.trackW, info.trackH, mx, my)) {
            return false;
        }
        dragScroll = key;
        if (my >= info.thumbY && my < info.thumbY + info.thumbH) {
            dragOffset = my - info.thumbY;
        } else {
            dragOffset = info.thumbH / 2;
            updateScrollFromMouse(info, key, my);
        }
        return true;
    }

    private void updateScrollFromMouse(ScrollInfo info, String key, int my) {
        int travel = Math.max(1, info.trackH - info.thumbH);
        float fraction = clampFloat((my - info.trackY - dragOffset) / (float) travel, 0.0F, 1.0F);
        float value = fraction * info.maxScroll;
        if ("ns".equals(key)) {
            nsScroll = value;
        } else {
            optScroll = value;
        }
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        double mouseX = event.x();
        double mouseY = event.y();
        if (draggingSlider || dragScroll != null) {
            int mx = (int) Math.floor(toVX(mouseX));
            int my = (int) Math.floor(toVY(mouseY));
            if (draggingSlider) {
                applySlider(mx);
                return true;
            }
            if ("ns".equals(dragScroll)) {
                updateScrollFromMouse(nsScrollInfo(), "ns", my);
            } else {
                updateScrollFromMouse(optScrollInfo(), "opt", my);
            }
            return true;
        }
        return super.mouseDragged(event, dragX, dragY);
    }

    private void applySlider(int mx) {
        Layout l = L;
        if (l.vp == null) {
            return;
        }
        OptControl slider = null;
        for (OptControl c : controls) {
            if (c.type == OptControl.SLIDER) {
                slider = c;
                break;
            }
        }
        if (slider == null) {
            return;
        }
        double rel = (mx - (l.vp.x + slider.x) - 2.0) / Math.max(1.0, slider.w - 4.0);
        float t = clampFloat((float) rel, 0.0F, 1.0F);
        float value = clampFloat(slider.min + (slider.max - slider.min) * t,
                slider.min, slider.max);
        brightness = value;
        ExporterConfig.get().iconBrightness = value;
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (draggingSlider || dragScroll != null) {
            draggingSlider = false;
            dragScroll = null;
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        int mx = (int) Math.floor(toVX(mouseX));
        int my = (int) Math.floor(toVY(mouseY));
        prepareCanvas();
        computeLayout();
        if (L.sideRect != null && clickRect(L.listRect, mx, my)) {
            float max = Math.max(0.0F, rows.size() * ROW_STEP + 4 - L.listRect.h);
            nsScroll = clampFloat(nsScroll - (float) scrollY * 18.0F, 0.0F, max);
            return true;
        }
        if (L.vp != null && clickRect(L.inspRect, mx, my)) {
            buildControls();
            float max = Math.max(0.0F, optContentH - L.vp.h);
            optScroll = clampFloat(optScroll - (float) scrollY * 20.0F, 0.0F, max);
            return true;
        }
        return super.mouseScrolled(mouseX, mouseY, scrollX, scrollY);
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        int keyCode = event.key();
        int modifiers = event.modifiers();
        if (searchFocused) {
            switch (keyCode) {
                case InputConstants.KEY_ESCAPE, InputConstants.KEY_RETURN, 335 -> {
                    searchFocused = false;
                    return true;
                }
                case InputConstants.KEY_BACKSPACE -> {
                    if (caret > 0 && !search.isEmpty()) {
                        caret = Math.min(caret, search.length());
                        if (caret > 0) {
                            search = search.substring(0, caret - 1) + search.substring(caret);
                            caret--;
                        }
                        nsScroll = 0;
                        refreshRows();
                    }
                    return true;
                }
                case InputConstants.KEY_DELETE -> {
                    if (!search.isEmpty() && caret < search.length()) {
                        caret = Math.max(0, caret);
                        search = search.substring(0, caret) + search.substring(caret + 1);
                        nsScroll = 0;
                        refreshRows();
                    }
                    return true;
                }
                case InputConstants.KEY_LEFT -> {
                    caret = Math.max(0, Math.min(caret, search.length()) - 1);
                    return true;
                }
                case InputConstants.KEY_RIGHT -> {
                    caret = Math.min(search.length(), Math.min(caret, search.length()) + 1);
                    return true;
                }
                case InputConstants.KEY_HOME -> {
                    caret = 0;
                    return true;
                }
                case InputConstants.KEY_END -> {
                    caret = search.length();
                    return true;
                }
                case InputConstants.KEY_A -> {
                    if ((modifiers & InputConstants.MOD_CONTROL) != 0) {
                        search = "";
                        caret = 0;
                        nsScroll = 0;
                        refreshRows();
                        return true;
                    }
                }
                case InputConstants.KEY_V -> {
                    if ((modifiers & InputConstants.MOD_CONTROL) != 0) {
                        String clip = Minecraft.getInstance().keyboardHandler.getClipboard();
                        insertText(clip);
                        return true;
                    }
                }
                default -> {
                }
            }
        }
        if (keyCode == InputConstants.KEY_TAB && L.narrow) {
            narrowTab = narrowTab == 0 ? 1 : 0;
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean charTyped(CharacterEvent event) {
        char codePoint = (char) event.codepoint();
        if (searchFocused && codePoint >= 32 && codePoint != 127) {
            insertText(String.valueOf(codePoint));
            return true;
        }
        return super.charTyped(event);
    }

    private void insertText(String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        StringBuilder sb = new StringBuilder(search);
        caret = Math.max(0, Math.min(caret, sb.length()));
        int inserted = 0;
        for (int i = 0; i < text.length() && sb.length() < 64; i++) {
            char c = text.charAt(i);
            if (c >= 32 && c != 127) {
                sb.insert(caret, c);
                caret++;
                inserted++;
            }
        }
        search = sb.toString();
        if (inserted > 0) {
            nsScroll = 0;
            refreshRows();
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void onClose() {
        ExporterConfig.save();
        super.onClose();
    }

    // ---------------------------------------------------------------- 选项动作
    private void setItemRenderMode(ItemRenderMode next) {
        itemRenderMode = next;
        ExporterConfig.get().itemRenderMode = next.id;
        ExporterConfig.save();
    }

    private void setEntityRenderMode(EntityRenderMode next) {
        entityRenderMode = next;
        ExporterConfig.get().entityRenderMode = next.id;
        ExporterConfig.save();
    }

    private void setVoidQuality(boolean quality) {
        voidQuality = quality;
        ExporterConfig.get().voidCaptureQuality = quality;
        ExporterConfig.save();
    }

    private void openRecipeScreen() {
        String ns = null;
        for (String id : selected) {
            ns = id;
            break;
        }
        if (ns == null && catalog != null && !catalog.sources.isEmpty()) {
            SourceCatalog.Source first = catalog.sources.get(0);
            if (!first.ids.isEmpty()) {
                ns = first.ids.get(0);
            }
        }
        if (ns == null) {
            return;
        }
        List<String[]> mods = new ArrayList<>();
        if (catalog != null) {
            for (SourceCatalog.Source src : catalog.sources) {
                for (String id : src.ids) {
                    mods.add(new String[]{id, src.name});
                }
            }
        }
        Minecraft.getInstance().gui.setScreen(new LinkedModScreen(this, ns, mods));
    }

    private void cancelExport() {
        boolean service = ExportService.get().isRunning();
        boolean structureBusy = StructureExportService.get().isRunning()
                || StructureExportService.get().hasPending();
        boolean datapack = DatapackItemExport.hasPending();
        if (!service && !structureBusy && !datapack) {
            setMessage("当前没有进行中的导出");
            return;
        }
        boolean anyRunning = service || StructureExportService.get().isRunning();
        if (service) {
            ExportService.get().cancel();
        }
        if (structureBusy) {
            // 同时清掉排队中的结构 / 群系 / 维度任务，避免图标中断后它们又重新开始
            StructureExportService.get().cancel();
        }
        DatapackItemExport.clearQueue();
        if (anyRunning) {
            setMessage("正在中断导出…");
        } else {
            setMessage(structureBusy ? "已中断排队中的结构 / 群系 / 维度导出"
                    : "已中断排队中的数据包物品导出");
        }
    }

    private void openOutput() {
        Path path = ExporterConfig.get().outputPath();
        try {
            com.mojang.blaze3d.Blaze3D.openPath(path);
        } catch (Throwable e) {
            setMessage("无法打开目录：" + e.getMessage());
        }
    }

    private void start() {
        if (isBusy()) {
            setMessage("已有任务在运行");
            return;
        }
        if (selected.isEmpty()) {
            setMessage("至少选择一个来源");
            return;
        }
        if (!items && !entities && !effects && !fluids && !structures && !biomes && !dimensions) {
            setMessage("至少选择一种类型");
            return;
        }
        setMessage("");
        ExporterConfig.save();
        SourceCatalog.Data data = catalog;

        // 1. 结构 / 群系 / 维度：按来源实际是否提供该内容筛出对应命名空间后排队
        Map<StructureExportService.Job, List<String>> jobs = new LinkedHashMap<>();
        if (structures) {
            List<String> ns = selectedWithKind(data, SourceCatalog.KIND_STRUCTURE);
            if (!ns.isEmpty()) {
                jobs.put(StructureExportService.Job.STRUCTURE, ns);
            }
        }
        if (biomes) {
            List<String> ns = selectedWithKind(data, SourceCatalog.KIND_BIOME);
            if (!ns.isEmpty()) {
                jobs.put(StructureExportService.Job.BIOME, ns);
            }
        }
        if (dimensions) {
            List<String> ns = selectedWithKind(data, SourceCatalog.KIND_DIMENSION);
            if (!ns.isEmpty()) {
                jobs.put(StructureExportService.Job.DIMENSION, ns);
            }
        }
        if (!jobs.isEmpty()) {
            StructureExportService.get().queueAfterIcons(jobs);
        }

        // 2. 注册表图标：只把实际注册了对应内容的命名空间交给 ExportService
        Set<String> iconNs = new LinkedHashSet<>();
        if (items) {
            iconNs.addAll(selectedMatching(data.registryItems));
        }
        if (entities) {
            iconNs.addAll(selectedMatching(data.registryEntities));
        }
        if (effects) {
            iconNs.addAll(selectedMatching(data.registryEffects));
        }
        if (fluids) {
            iconNs.addAll(selectedMatching(data.registryFluids));
        }
        boolean started = false;
        if (!iconNs.isEmpty()) {
            String err = ExportService.get().start(baseRequest(iconNs));
            if (err != null) {
                setMessage(err);
            } else {
                started = true;
            }
        }

        // 3. 数据包虚拟物品：ExportService 正被图标占用时排队，空闲时立刻启动
        List<String> packNs = new ArrayList<>();
        if (items) {
            for (String ns : selected) {
                if (data.hasPackItems(ns)) {
                    packNs.add(ns);
                }
            }
        }
        if (!packNs.isEmpty()) {
            if (ExportService.get().isRunning()) {
                DatapackItemExport.queue(packNs);
                started = true;
            } else {
                List<String> remaining = new ArrayList<>(packNs);
                String first = remaining.remove(0);
                String err = DatapackItemExport.start(first);
                if (err != null) {
                    setMessage(err);
                } else {
                    started = true;
                    if (!remaining.isEmpty()) {
                        DatapackItemExport.queue(remaining);
                    }
                }
            }
        }
        if (!started && jobs.isEmpty() && message.isEmpty()) {
            setMessage("所选来源没有可导出的内容");
        }
    }

    private List<String> selectedWithKind(SourceCatalog.Data data, String kind) {
        List<String> out = new ArrayList<>();
        for (String ns : selected) {
            SourceCatalog.Source src = data.byNs.get(ns);
            if (src != null && src.hasKind(kind)) {
                out.add(ns);
            }
        }
        return out;
    }

    private Set<String> selectedMatching(Set<String> registryNs) {
        Set<String> out = new LinkedHashSet<>();
        for (String ns : selected) {
            if (registryNs.contains(ns)) {
                out.add(ns);
            }
        }
        return out;
    }

    private ExportRequest baseRequest(Set<String> namespaces) {
        ExportRequest request = new ExportRequest(mode);
        request.entityRenderMode = entityRenderMode;
        request.itemRenderMode = itemRenderMode;
        request.namespaces.addAll(namespaces);
        if (items) {
            request.kinds.add(Target.Kind.ITEM);
        }
        if (entities) {
            request.kinds.add(Target.Kind.ENTITY);
        }
        if (effects) {
            request.kinds.add(Target.Kind.EFFECT);
        }
        if (fluids) {
            request.kinds.add(Target.Kind.FLUID);
        }
        if (size32) {
            request.sizes.add(32);
        }
        if (size128) {
            request.sizes.add(128);
        }
        return request;
    }

    private ExportRequest pickerRequest() {
        ExportRequest request = new ExportRequest(ExportMode.SINGLE_ICON);
        request.entityRenderMode = entityRenderMode;
        request.itemRenderMode = itemRenderMode;
        if (catalog != null) {
            request.namespaces.addAll(catalog.namespaces);
        }
        request.kinds.add(Target.Kind.ITEM);
        request.kinds.add(Target.Kind.ENTITY);
        request.kinds.add(Target.Kind.EFFECT);
        request.kinds.add(Target.Kind.FLUID);
        if (size32) {
            request.sizes.add(32);
        }
        if (size128) {
            request.sizes.add(128);
        }
        return request;
    }

    // ---------------------------------------------------------------- 内部结构
    private static final class Row {
        final SourceCatalog.Source group;
        final String child;

        Row(SourceCatalog.Source group, String child) {
            this.group = group;
            this.child = child;
        }
    }

    private static final class TagEntry {
        final String label;
        final int fg;
        final int bd;

        TagEntry(String label, int fg, int bd) {
            this.label = label;
            this.fg = fg;
            this.bd = bd;
        }
    }

    private static final class OptControl {
        static final int BUTTON = 0;
        static final int SEG = 1;
        static final int CHIP = 2;
        static final int SLIDER = 3;

        int type;
        int x;
        int y;
        int w;
        int h;
        String text = "";
        String tip = "";
        String style = "";
        boolean on;
        boolean disabled;
        Runnable action;
        float value;
        float min;
        float max;
    }

    private static final class UiCard {
        final int x;
        final int y;
        final int w;
        final int h;
        final String title;
        final String meta;

        UiCard(int x, int y, int w, int h, String title, String meta) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
            this.title = title;
            this.meta = meta;
        }
    }

    private static final class UiText {
        final int x;
        int y;
        final String text;
        final int color;
        final int maxW;
        final boolean right;

        UiText(int x, int y, String text, int color, int maxW, boolean right) {
            this.x = x;
            this.y = y;
            this.text = text;
            this.color = color;
            this.maxW = maxW;
            this.right = right;
        }
    }

    private static final class UiLine {
        final int x1;
        final int x2;
        int y;
        final int color;

        UiLine(int x1, int x2, int y, int color) {
            this.x1 = x1;
            this.x2 = x2;
            this.y = y;
            this.color = color;
        }
    }

    private static final class Rect {
        final int x;
        final int y;
        final int w;
        final int h;

        Rect(int x, int y, int w, int h) {
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
        }
    }

    private static final class ScrollInfo {
        boolean visible;
        float maxScroll;
        float scroll;
        int trackX;
        int trackY;
        int trackW;
        int trackH;
        int thumbY;
        int thumbH;
    }

    private static final class Layout {
        int vw;
        int vh;
        int panelX;
        int panelY;
        int panelW;
        int panelH;
        int pad;
        boolean compact;
        int headerY;
        int headerH;
        int titleX;
        int titleY;
        int titleW;
        int titleH;
        Rect selection;
        int bodyX;
        int bodyTop;
        int bodyBottom;
        int bodyH;
        int bodyW;
        int footerY;
        int separatorY;
        int statusH;
        int actionRows;
        final Rect[] actions = new Rect[4];
        String[] actionLabels;
        String[] actionActs;
        boolean narrow;
        Rect tabNs;
        Rect tabOpt;
        Rect sideRect;
        Rect inspRect;
        Rect sideHeader;
        Rect searchRect;
        Rect listRect;
        Rect inspTitle;
        Rect vp;
    }
}
