package io.github.zgxhzhr.meowarchive.exporter.gui;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.SelectionMode;
import io.github.zgxhzhr.meowarchive.exporter.client.ClientPlatform;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.core.DatapackItemExport;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportMode;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportRequest;
import io.github.zgxhzhr.meowarchive.exporter.core.ExportService;
import io.github.zgxhzhr.meowarchive.exporter.core.EntityRenderMode;
import io.github.zgxhzhr.meowarchive.exporter.core.ItemRenderMode;
import io.github.zgxhzhr.meowarchive.exporter.core.Target;
import io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi;
import io.github.zgxhzhr.meowarchive.exporter.structure.SelectionExportService;
import io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService;
import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.gui.GuiTextField;
import net.minecraft.fluid.Fluid;
import net.minecraft.util.registry.IRegistry;
import net.minecraftforge.registries.ForgeRegistries;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 导出主界面：命名空间、类型、尺寸、模式、进度。
 *
 * <p>视觉层级：纯色底 → 木色主面板 → 分区（命名空间 / 导出选项 / 状态 / 操作）。
 */
public final class ExporterScreen extends GuiScreen {
    private static final int ROW_H = 24;
    private static final int PAD = 14;
    private static final float BRIGHTNESS_MIN = 0.5F;
    private static final float BRIGHTNESS_MAX = 3.0F;

    private final List<NsEntry> namespaces = new ArrayList<>();
    /** 当前显示的行：模组行 + 展开后的命名空间子行。 */
    private final List<Row> rows = new ArrayList<>();
    /** 已展开的模组行（按归属方 key）。 */
    private final Set<String> expanded = new HashSet<>();
    private final Set<String> selected = new HashSet<>();
    /** 左侧面板的两个页签：false=命名空间（模组），true=数据包。 */
    private boolean datapackTab;
    private final List<String> dpIds = new ArrayList<>();
    private final List<String> dpLabels = new ArrayList<>();
    private final List<Integer> dpCounts = new ArrayList<>();
    private int dpScroll;
    private GuiTextField nsSearch;
    private ExportMode mode = ExportMode.FULL;
    private boolean items = true;
    private boolean entities = true;
    private boolean effects = true;
    private boolean fluids = true;
    private boolean structures;
    private boolean biomes;
    private boolean dimensions;
    private boolean size32 = true;
    private boolean size128 = true;
    private int scroll;
    private String message = "";
    private WoodButton modeButton;
    private WoodButton itemsButton;
    private WoodButton entitiesButton;
    private WoodButton effectsButton;
    private WoodButton fluidsButton;
    private WoodButton structuresButton;
    private WoodButton biomesButton;
    private WoodButton dimensionsButton;
    private WoodButton size32Button;
    private WoodButton size128Button;
    private WoodButton vanillaItemButton;
    private WoodButton offscreenItemButton;
    private WoodButton captureModeButton;
    private WoodButton offscreenModeButton;
    private WoodButton speedButton;
    private WoodButton qualityButton;
    private WoodButton cancelButton;
    private EntityRenderMode entityRenderMode = EntityRenderMode.CAPTURE;
    private ItemRenderMode itemRenderMode = ItemRenderMode.VANILLA;
    /** false = 速度优先（固定位置），true = 质量优先（每次换槽位）。 */
    private boolean voidQuality;
    private int itemModeLabelY;
    private int entityModeLabelY;
    private int entityHintY;
    private float iconBrightness = 1.0F;
    private boolean brightnessDragging;
    private int brightnessX;
    private int brightnessY;
    private int brightnessW;
    private int brightnessH;

    private int panelX;
    private int panelY;
    private int panelW;
    private int panelH;
    private int contentLeft;
    private int contentRight;
    private int contentTop;
    private int listX;
    private int listY;
    private int listW;
    private int listH;
    private int visibleRows;
    private int rightX;
    private int rightW;
    private int statusY;
    private int actionY;

    public ExporterScreen() {
    }

    @Override
    public void initGui() {
        this.buttons.clear();
        this.children.clear();
        namespaces.clear();
        dpIds.clear();
        dpLabels.clear();
        dpCounts.clear();
        dpScroll = 0;
        iconBrightness = ExporterConfig.get().iconBrightness;
        entityRenderMode = EntityRenderMode.byId(ExporterConfig.get().entityRenderMode);
        voidQuality = ExporterConfig.get().voidCaptureQuality;
        Set<String> contentNamespaces = contentNamespaces();
        List<String> domains = new ArrayList<>(contentNamespaces);
        java.util.Collections.sort(domains);
        // 一个模组可能注册多个命名空间，甚至在一个 jar 里打包多个模块（每个模块单独注册），
        // 按归属的模组源文件归并成一行，行内再列出具体命名空间。
        Map<String, NsEntry> groups = new LinkedHashMap<>();
        for (String domain : domains) {
            if (isHiddenNamespace(domain)) {
                continue;
            }
            ClientPlatform.NamespaceOwner owner = ClientPlatform.namespaceOwner(domain);
            String key = owner == null ? "ns:" + domain : "owner:" + owner.key;
            NsEntry entry = groups.get(key);
            if (entry == null) {
                entry = new NsEntry(key, owner == null ? domain : owner.name);
                groups.put(key, entry);
            }
            entry.ids.add(domain);
        }
        namespaces.addAll(groups.values());
        if (contentNamespaces.contains("minecraft")) {
            NsEntry vanilla = new NsEntry("minecraft", "Minecraft");
            vanilla.ids.add("minecraft");
            namespaces.add(0, vanilla);
        }
        if (selected.isEmpty() && !namespaces.isEmpty()) {
            selected.addAll(namespaces.get(0).ids);
        }

        // 自适应：屏幕 92% 宽 / 94% 高，并保证最小可用尺寸。
        // GUI 缩放 4 时可用宽度只有 ~317 单位，固定 560 会被裁掉。
        panelW = Math.min(width - 20, Math.max(280, (int) Math.round(width * 0.92)));
        panelH = Math.min(height - 20, Math.max(150, (int) Math.round(height * 0.94)));
        panelX = (width - panelW) / 2;
        panelY = (height - panelH) / 2;
        contentLeft = panelX + PAD;
        contentRight = panelX + panelW - PAD;
        contentTop = panelY + 32;

        rightW = Math.min(208, Math.max(150, (contentRight - contentLeft) / 2));
        rightX = contentRight - rightW;
        listX = contentLeft;
        listW = rightX - 12 - listX;
        listY = contentTop + 33;

        actionY = panelY + panelH - PAD - 20;
        statusY = actionY - 30;
        listH = Math.max(36, statusY - 8 - listY);
        visibleRows = Math.max(2, listH / ROW_H);

        nsSearch = new GuiTextField(0, fontRenderer, listX, contentTop + 13, listW, 16);
        nsSearch.setMaxStringLength(64);
        nsSearch.setFocused(true);
        refreshNamespaces();

        int y = contentTop + 13;
        modeButton = new WoodButton(1, rightX, y, rightW, 20, modeLabel(), () -> {
            if (mode == ExportMode.FULL) {
                mode = ExportMode.JSON_ONLY;
            } else if (mode == ExportMode.JSON_ONLY) {
                mode = ExportMode.ICONS_ONLY;
            } else {
                mode = ExportMode.FULL;
            }
            modeButton.setMessage(modeLabel());
        });
        addButton(modeButton);

        int half = (rightW - 8) / 2;
        // 配方导出入口占用一行；提供方未注册（未进世界）时整列不留空行
        int recipeRow = RecipeExportApi.available() ? 1 : 0;
        int rowShift = recipeRow * 25;
        if (recipeRow == 1) {
            addButton(new WoodButton(21, rightX, y + 25, rightW, 20, "导出配方", this::exportRecipes));
        }
        itemsButton = new WoodButton(2, rightX, y + 25 + rowShift, half, 20, "物品 / 方块", () -> {
            items = !items;
            itemsButton.setChecked(items);
        }).withCheckBox(items);
        addButton(itemsButton);
        entitiesButton = new WoodButton(3, rightX + rightW - half, y + 25 + rowShift, half, 20, "实体", () -> {
            entities = !entities;
            entitiesButton.setChecked(entities);
        }).withCheckBox(entities);
        addButton(entitiesButton);
        effectsButton = new WoodButton(4, rightX, y + 50 + rowShift, half, 20, "效果", () -> {
            effects = !effects;
            effectsButton.setChecked(effects);
        }).withCheckBox(effects);
        addButton(effectsButton);
        fluidsButton = new WoodButton(13, rightX + rightW - half, y + 50 + rowShift, half, 20, "流体", () -> {
            fluids = !fluids;
            fluidsButton.setChecked(fluids);
        }).withCheckBox(fluids);
        addButton(fluidsButton);

        size32Button = new WoodButton(5, rightX, y + 75 + rowShift, half, 20, "32×32", () -> {
            size32 = !size32;
            size32Button.setChecked(size32);
        }).withCheckBox(size32);
        addButton(size32Button);
        size128Button = new WoodButton(6, rightX + rightW - half, y + 75 + rowShift, half, 20, "128×128", () -> {
            size128 = !size128;
            size128Button.setChecked(size128);
        }).withCheckBox(size128);
        addButton(size128Button);

        addButton(new WoodButton(7, rightX, y + 100 + rowShift, rightW, 20, "单个图标…",
                () -> mc.displayGuiScreen(new TargetPickerScreen(this, pickerRequest()))));

        int resetW = 42;
        brightnessX = rightX;
        brightnessY = y + 125 + rowShift;
        brightnessW = rightW - resetW - 4;
        brightnessH = 20;
        addButton(new WoodButton(12, rightX + rightW - resetW, y + 125 + rowShift, resetW, 20, "默认", () -> {
            setIconBrightness(1.0F);
            ExporterConfig.save();
        }));

        // 物品渲染方式：二选一（单选），组标题画在按钮上方
        itemRenderMode = ItemRenderMode.byId(ExporterConfig.get().itemRenderMode);
        itemModeLabelY = y + 149 + rowShift;
        int itemModeY = y + 159 + rowShift;
        vanillaItemButton = new WoodButton(17, rightX, itemModeY, half, 20, ItemRenderMode.VANILLA.label, () -> {
            setItemRenderMode(ItemRenderMode.VANILLA);
        }).withCheckBox(itemRenderMode == ItemRenderMode.VANILLA);
        addButton(vanillaItemButton);
        offscreenItemButton = new WoodButton(18, rightX + rightW - half, itemModeY, half, 20,
                ItemRenderMode.OFFSCREEN.label, () -> {
            setItemRenderMode(ItemRenderMode.OFFSCREEN);
        }).withCheckBox(itemRenderMode == ItemRenderMode.OFFSCREEN);
        addButton(offscreenItemButton);

        // 实体渲染方式：二选一（单选），组标题画在按钮上方
        entityModeLabelY = y + 183 + rowShift;
        int entityModeY = y + 193 + rowShift;
        captureModeButton = new WoodButton(14, rightX, entityModeY, half, 20, "虚空拍照", () -> {
            setEntityRenderMode(EntityRenderMode.CAPTURE);
        }).withCheckBox(entityRenderMode == EntityRenderMode.CAPTURE);
        addButton(captureModeButton);
        offscreenModeButton = new WoodButton(15, rightX + rightW - half, entityModeY, half, 20, "离屏渲染", () -> {
            setEntityRenderMode(EntityRenderMode.OFFSCREEN);
        }).withCheckBox(entityRenderMode == EntityRenderMode.OFFSCREEN);
        addButton(offscreenModeButton);
        entityHintY = entityModeY + 23;

        // 虚空拍照位置：速度优先=固定位置（原行为），质量优先=每次换槽位
        int voidModeY = entityModeY + 33;
        speedButton = new WoodButton(19, rightX, voidModeY, half, 20, "速度优先", () -> {
            setVoidQuality(false);
        }).withCheckBox(!voidQuality);
        addButton(speedButton);
        qualityButton = new WoodButton(20, rightX + rightW - half, voidModeY, half, 20, "质量优先", () -> {
            setVoidQuality(true);
        }).withCheckBox(voidQuality);
        addButton(qualityButton);

        // 结构 / 群系 / 维度：三类内容导出，图标跑完依次执行
        int third = (rightW - 16) / 3;
        int structureY = voidModeY + 25;
        structuresButton = new WoodButton(22, rightX, structureY, third, 20, "结构", () -> {
            structures = !structures;
            structuresButton.setChecked(structures);
        }).withCheckBox(structures);
        addButton(structuresButton);
        biomesButton = new WoodButton(23, rightX + third + 8, structureY, third, 20, "群系", () -> {
            biomes = !biomes;
            biomesButton.setChecked(biomes);
        }).withCheckBox(biomes);
        addButton(biomesButton);
        dimensionsButton = new WoodButton(24, rightX + (third + 8) * 2, structureY, third, 20,
                "维度", () -> {
            dimensions = !dimensions;
            dimensionsButton.setChecked(dimensions);
        }).withCheckBox(dimensions);
        addButton(dimensionsButton);

        // 选区导出：进游戏用喵呜机中键点两个角点，导出那块区域（多方块机器）
        addButton(new WoodButton(25, contentRight - 96, panelY + 7, 96, 15, "选区导出…", () -> {
            SelectionMode.begin();
            mc.displayGuiScreen(null);
        }));

        int gap = 8;
        int closeW = 72;
        int openW = 92;
        int cancelW = 80;
        int startW = Math.max(80, contentRight - contentLeft - closeW - openW - cancelW - gap * 3);
        addButton(new WoodButton(8, contentLeft, actionY, startW, 20, "开始导出", this::start));
        cancelButton = new WoodButton(16, contentLeft + startW + gap, actionY, cancelW, 20, "中断导出",
                this::cancelExport);
        addButton(cancelButton);
        addButton(new WoodButton(9, contentLeft + startW + cancelW + gap * 2, actionY, openW, 20, "打开目录",
                this::openOutput));
        addButton(new WoodButton(10, contentRight - closeW, actionY, closeW, 20, "关闭",
                () -> mc.displayGuiScreen(null)));
    }

    private static boolean isHiddenNamespace(String id) {
        return "minecraft".equals(id) || "java".equals(id) || "forge".equals(id)
                || "fml".equals(id) || "mcp".equals(id) || "fabric".equals(id);
    }

    /** 切换物品渲染方式（互斥单选），并立刻写入配置。 */
    private void setItemRenderMode(ItemRenderMode renderMode) {
        itemRenderMode = renderMode;
        ExporterConfig.get().itemRenderMode = renderMode.id;
        ExporterConfig.save();
        if (vanillaItemButton != null) {
            vanillaItemButton.setChecked(renderMode == ItemRenderMode.VANILLA);
        }
        if (offscreenItemButton != null) {
            offscreenItemButton.setChecked(renderMode == ItemRenderMode.OFFSCREEN);
        }
    }


    private void setEntityRenderMode(EntityRenderMode renderMode) {
        entityRenderMode = renderMode;
        ExporterConfig.get().entityRenderMode = renderMode.id;
        ExporterConfig.save();
        if (captureModeButton != null) {
            captureModeButton.setChecked(renderMode == EntityRenderMode.CAPTURE);
        }
        if (offscreenModeButton != null) {
            offscreenModeButton.setChecked(renderMode == EntityRenderMode.OFFSCREEN);
        }
    }

    /** 切换虚空拍照位置策略（互斥单选），并立刻写入配置。 */
    private void setVoidQuality(boolean quality) {
        voidQuality = quality;
        ExporterConfig.get().voidCaptureQuality = quality;
        ExporterConfig.save();
        if (speedButton != null) {
            speedButton.setChecked(!quality);
        }
        if (qualityButton != null) {
            qualityButton.setChecked(quality);
        }
    }

    /**
     * 导出配方：只针对当前选中的第一个命名空间，且要求已进入世界。
     * 本版本没有槽位几何与 GUI 底图，产物只有 {@code <ns>_recipes.json}。
     */
    private void exportRecipes() {
        if (selected.isEmpty()) {
            message = "至少选择一个命名空间";
            return;
        }
        String namespace = selected.iterator().next();
        // 导出前模组检查：只提示不阻断（本版本没有联动模组选择页，无法要求玩家先移除）
        List<String> extra = RecipeExportApi.extraMods(namespace,
                java.util.Collections.<String>emptyList(), ClientPlatform.loadedModIds());
        if (!extra.isEmpty()) {
            ExporterLog.LOG.warn("检测到目标之外已安装的模组：{}（配方导出继续）", extra);
        }
        String result = RecipeExportApi.start(namespace);
        message = result == null ? "配方导出不可用：没有可用的提供方" : result;
        if (!extra.isEmpty()) {
            message += "（另有目标之外的模组：" + String.join(", ", extra) + "）";
        }
    }

    private void cancelExport() {
        boolean structure = StructureExportService.get().isRunning();
        boolean selection = SelectionExportService.get().isRunning();
        if (!ExportService.get().isRunning() && !structure && !selection) {
            message = "当前没有进行中的导出";
            return;
        }
        if (ExportService.get().isRunning()) {
            ExportService.get().cancel();
        }
        if (structure) {
            StructureExportService.get().cancel();
        }
        message = "正在中断导出…";
    }

    private void start() {
        if (ExportService.get().isRunning() || StructureExportService.get().isRunning()) {
            message = "已有任务在运行";
            return;
        }
        if (selected.isEmpty()) {
            message = "至少选择一个命名空间";
            return;
        }
        if (!items && !entities && !effects && !fluids
                && !structures && !biomes && !dimensions) {
            message = "至少选择一种类型";
            return;
        }
        message = "";
        ExporterConfig.save();
        List<StructureExportService.Job> jobs = new ArrayList<>();
        if (structures) {
            jobs.add(StructureExportService.Job.STRUCTURE);
        }
        if (biomes) {
            jobs.add(StructureExportService.Job.BIOME);
        }
        if (dimensions) {
            jobs.add(StructureExportService.Job.DIMENSION);
        }
        if (!jobs.isEmpty()) {
            // 图标导出还在跑时会排队，跑完再依次开始
            StructureExportService.get().queueAfterIcons(selected, jobs);
        }
        if (items || entities || effects || fluids) {
            String err = ExportService.get().start(baseRequest(mode));
            if (err != null) {
                message = err;
            }
        }
    }

    private ExportRequest baseRequest(ExportMode exportMode) {
        ExportRequest request = new ExportRequest(exportMode);
        request.entityRenderMode = entityRenderMode;
        request.itemRenderMode = itemRenderMode;
        request.namespaces.addAll(selected);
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

    /**
     * 单个导出的选择器需要浏览全部命名空间与类型，不能沿用主界面当前的勾选，
     * 否则只能看到默认选中的那一个命名空间。
     */
    private ExportRequest pickerRequest() {
        ExportRequest request = new ExportRequest(ExportMode.SINGLE_ICON);
        request.entityRenderMode = entityRenderMode;
        request.itemRenderMode = itemRenderMode;
        for (NsEntry entry : namespaces) {
            request.namespaces.addAll(entry.ids);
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

    private void openOutput() {
        Path path = ExporterConfig.get().outputPath();
        try {
            if (java.awt.Desktop.isDesktopSupported()) {
                java.awt.Desktop.getDesktop().open(path.toFile());
            } else {
                message = "当前系统不支持打开目录：" + path;
            }
        } catch (Throwable e) {
            message = "无法打开目录：" + e.getMessage();
        }
    }

    private String modeLabel() {
        return "模式：" + mode.label;
    }

    private Set<String> contentNamespaces() {
        Set<String> out = new HashSet<>();
        for (net.minecraft.util.ResourceLocation id : ForgeRegistries.ITEMS.getKeys()) {
            out.add(id.getNamespace());
        }
        for (net.minecraft.util.ResourceLocation id : ForgeRegistries.POTIONS.getKeys()) {
            out.add(id.getNamespace());
        }
        for (net.minecraft.util.ResourceLocation id : ForgeRegistries.ENTITIES.getKeys()) {
            out.add(id.getNamespace());
        }
        for (Object element : (Iterable<?>) IRegistry.field_212619_h) {
            net.minecraft.util.ResourceLocation id = IRegistry.field_212619_h.getKey((Fluid) element);
            if (id != null) {
                out.add(id.getNamespace());
            }
        }
        return out;
    }

    @Override
    public void render(int mouseX, int mouseY, float partialTicks) {
        MeowArchiveStyle.fill(0, 0, width, height, MeowArchiveStyle.SCREEN_BG);
        MeowArchiveStyle.panel(panelX, panelY, panelW, panelH);

        MeowArchiveStyle.centered(fontRenderer, "喵呜档案导出器", width / 2, panelY + 9,
                MeowArchiveStyle.HEADER_COLOR);
        MeowArchiveStyle.separator(panelX + 10, panelX + panelW - 10, panelY + 25);

        // 分区标题：两个页签，切换下方列表内容
        String tabNs = "命名空间";
        String tabDp = "数据包";
        int tabDpX = listX + fontRenderer.getStringWidth(tabNs) + 16;
        fontRenderer.drawString(tabNs, listX, contentTop,
                datapackTab ? MeowArchiveStyle.SUBTEXT_COLOR : MeowArchiveStyle.HEADER_COLOR);
        fontRenderer.drawString(tabDp, tabDpX, contentTop,
                datapackTab ? MeowArchiveStyle.HEADER_COLOR : MeowArchiveStyle.SUBTEXT_COLOR);
        // 选中页签下加一条高亮线
        int lineX = datapackTab ? tabDpX : listX;
        int lineW = fontRenderer.getStringWidth(datapackTab ? tabDp : tabNs);
        MeowArchiveStyle.fill(lineX, contentTop + 10, lineX + lineW, contentTop + 11,
                MeowArchiveStyle.HEADER_COLOR);
        String count;
        if (!datapackTab) {
            count = "已选 " + selected.size() + " · " + rows.size() + " 行 / "
                    + namespaces.size() + " 组";
        } else {
            count = dpIds.size() + " 个数据包";
        }
        fontRenderer.drawString(count, listX + listW - fontRenderer.getStringWidth(count), contentTop,
                MeowArchiveStyle.SUBTEXT_COLOR);
        fontRenderer.drawString("导出选项", rightX, contentTop, MeowArchiveStyle.HEADER_COLOR);

        nsSearch.drawTextField(mouseX, mouseY, partialTicks);
        if (nsSearch.getText().isEmpty()) {
            fontRenderer.drawString("搜索命名空间名或 id", listX + 4, contentTop + 17,
                    MeowArchiveStyle.SUBTEXT_COLOR);
        }
        renderList(mouseX, mouseY);
        renderStatus();
        renderBrightnessSlider(mouseX, mouseY);
        // 渲染方式的分组标题与提示：物品、实体各自一组，效果不理想时可以切换
        fontRenderer.drawString(MeowArchiveStyle.clamp(fontRenderer, "物品", rightW),
                rightX, itemModeLabelY, MeowArchiveStyle.SUBTEXT_COLOR);
        fontRenderer.drawString(MeowArchiveStyle.clamp(fontRenderer, "实体", rightW),
                rightX, entityModeLabelY, MeowArchiveStyle.SUBTEXT_COLOR);
        fontRenderer.drawString(MeowArchiveStyle.clamp(fontRenderer,
                "虚空拍照（仅实体）", rightW),
                rightX, entityHintY, MeowArchiveStyle.SUBTEXT_COLOR);

        super.render(mouseX, mouseY, partialTicks);
    }

    /** 图标亮度滑条：上行标签与数值，下行轨道与手柄。 */
    private void renderBrightnessSlider(int mouseX, int mouseY) {
        boolean hovered = MeowArchiveStyle.inRect(brightnessX, brightnessY, brightnessW, brightnessH,
                mouseX, mouseY);
        MeowArchiveStyle.fill(brightnessX, brightnessY, brightnessX + brightnessW,
                brightnessY + brightnessH,
                hovered || brightnessDragging ? MeowArchiveStyle.BUTTON_BG_HOVER : MeowArchiveStyle.BUTTON_BG);
        MeowArchiveStyle.outline(brightnessX, brightnessY, brightnessW, brightnessH,
                MeowArchiveStyle.PANEL_BORDER);

        fontRenderer.drawString("图标亮度", brightnessX + 6, brightnessY + 4,
                MeowArchiveStyle.TEXT_COLOR);
        String value = String.format(Locale.ROOT, "%.2f×", iconBrightness);
        fontRenderer.drawString(value, brightnessX + brightnessW - 6 - fontRenderer.getStringWidth(value),
                brightnessY + 4, MeowArchiveStyle.ACCENT);

        int trackX = brightnessX + 6;
        int trackW = brightnessW - 12;
        int trackY = brightnessY + 14;
        MeowArchiveStyle.fill(trackX, trackY, trackX + trackW, trackY + 2, 0x40FFFFFF);
        float progress = (iconBrightness - BRIGHTNESS_MIN) / (BRIGHTNESS_MAX - BRIGHTNESS_MIN);
        int handleX = trackX + Math.round(progress * trackW);
        MeowArchiveStyle.fill(handleX - 2, trackY - 2, handleX + 2, trackY + 4,
                MeowArchiveStyle.ACCENT);
        MeowArchiveStyle.outline(handleX - 3, trackY - 3, 7, 8, MeowArchiveStyle.PANEL_BORDER);
    }

    private void updateIconBrightness(double mouseX) {
        int trackX = brightnessX + 6;
        int trackW = brightnessW - 12;
        float progress = (float) Math.max(0.0D, Math.min(1.0D, (mouseX - trackX) / trackW));
        setIconBrightness(BRIGHTNESS_MIN + progress * (BRIGHTNESS_MAX - BRIGHTNESS_MIN));
    }

    /** 写回内存值（量化到 0.01），关闭界面或开始导出时再落盘。 */
    private void setIconBrightness(float value) {
        float clamped = Math.max(BRIGHTNESS_MIN, Math.min(BRIGHTNESS_MAX, value));
        iconBrightness = Math.round(clamped * 100.0F) / 100.0F;
        ExporterConfig.get().iconBrightness = iconBrightness;
    }

    private void renderList(int mouseX, int mouseY) {
        if (datapackTab) {
            renderDatapackList(mouseX, mouseY);
            return;
        }
        MeowArchiveStyle.fill(listX, listY, listX + listW, listY + listH, MeowArchiveStyle.LIST_BG);
        MeowArchiveStyle.outline(listX, listY, listW, listH, 0x558B5A2B);

        if (rows.isEmpty()) {
            fontRenderer.drawString(namespaces.isEmpty() ? "没有可导出的命名空间" : "没有匹配的命名空间",
                    listX + 8, listY + 8, MeowArchiveStyle.SUBTEXT_COLOR);
            return;
        }

        MeowArchiveStyle.enableScissor(mc, listX, listY, listW, listH);
        for (int row = 0; row < visibleRows; row++) {
            int idx = scroll + row;
            if (idx >= rows.size()) {
                break;
            }
            Row item = rows.get(idx);
            NsEntry entry = item.group;
            int rowY = listY + row * ROW_H;
            boolean on = item.child == null
                    ? !entry.ids.isEmpty() && selected.containsAll(entry.ids)
                    : selected.contains(item.child);
            boolean hover = MeowArchiveStyle.inRect(listX, rowY, listW, ROW_H, mouseX, mouseY);
            if (on) {
                MeowArchiveStyle.fill(listX, rowY, listX + listW, rowY + ROW_H - 1,
                        MeowArchiveStyle.ROW_SELECTED);
            } else if (hover) {
                MeowArchiveStyle.fill(listX, rowY, listX + listW, rowY + ROW_H - 1,
                        MeowArchiveStyle.ROW_HOVER);
            }
            MeowArchiveStyle.checkBox(listX + 6, rowY + 7, on);
            boolean arrow = item.child == null && entry.ids.size() > 1;
            int indent = item.child == null ? 0 : 12;
            int textLeft = listX + 6 + MeowArchiveStyle.checkSize() + 6 + indent;
            int textW = listX + listW - 6 - textLeft - (arrow ? 14 : 0);
            if (item.child == null) {
                fontRenderer.drawString(MeowArchiveStyle.clamp(fontRenderer, entry.title(), textW),
                        textLeft, rowY + 3, on ? MeowArchiveStyle.ACCENT : MeowArchiveStyle.TEXT_COLOR);
                fontRenderer.drawString(MeowArchiveStyle.clamp(fontRenderer, entry.subtitle(), textW),
                        textLeft, rowY + 13, MeowArchiveStyle.SUBTEXT_COLOR);
                if (arrow) {
                    // 右侧三角只作展开指示，点击整个模组行的非复选框区域都能展开/收起
                    drawArrow(listX + listW - 15, rowY + 9, expanded.contains(entry.key));
                }
            } else {
                fontRenderer.drawString(MeowArchiveStyle.clamp(fontRenderer, item.child, textW),
                        textLeft, rowY + 7, on ? MeowArchiveStyle.ACCENT : MeowArchiveStyle.TEXT_COLOR);
            }
        }
        MeowArchiveStyle.disableScissor();

        int contentH = rows.size() * ROW_H;
        if (contentH > listH) {
            int trackH = listH - 4;
            int thumbH = Math.max(16, trackH * listH / contentH);
            int maxScroll = contentH - listH;
            int progress = Math.min(trackH - thumbH,
                    (int) ((long) scroll * (trackH - thumbH) / Math.max(1, maxScroll)));
            int barX = listX + listW - 7;
            // 轨道 + 加粗滑块（原来 2px 半透明，小窗口下几乎看不见）
            MeowArchiveStyle.fill(barX, listY + 2, barX + 5, listY + 2 + trackH, 0x40000000);
            MeowArchiveStyle.fill(barX, listY + 2 + progress, barX + 5,
                    listY + 2 + progress + thumbH, 0xCCFFFFFF);
        }
    }

    /** 数据包页签：一行一个数据包，右侧显示可导出物品数，点一行即开始导出。 */
    private void renderDatapackList(int mouseX, int mouseY) {
        MeowArchiveStyle.fill(listX, listY, listX + listW, listY + listH, MeowArchiveStyle.LIST_BG);
        MeowArchiveStyle.outline(listX, listY, listW, listH, 0x558B5A2B);
        if (dpIds.isEmpty()) {
            fontRenderer.drawString("没有发现数据包", listX + 8, listY + 8,
                    MeowArchiveStyle.SUBTEXT_COLOR);
            return;
        }
        MeowArchiveStyle.enableScissor(mc, listX, listY, listW, listH);
        int shown = Math.max(1, listH / ROW_H);
        dpScroll = Math.max(0, Math.min(dpScroll, Math.max(0, dpIds.size() - shown)));
        for (int row = 0; row < shown; row++) {
            int idx = dpScroll + row;
            if (idx >= dpIds.size()) {
                break;
            }
            int rowY = listY + row * ROW_H;
            if (MeowArchiveStyle.inRect(listX, rowY, listW, ROW_H, mouseX, mouseY)) {
                MeowArchiveStyle.fill(listX, rowY, listX + listW, rowY + ROW_H - 1,
                        MeowArchiveStyle.ROW_HOVER);
            }
            fontRenderer.drawString(MeowArchiveStyle.clamp(fontRenderer, dpLabels.get(idx),
                    listW - 110), listX + 8, rowY + 5, MeowArchiveStyle.TEXT_COLOR);
            String n = dpCounts.get(idx) + " 个物品";
            fontRenderer.drawString(n, listX + listW - fontRenderer.getStringWidth(n) - 14,
                    rowY + 5, MeowArchiveStyle.SUBTEXT_COLOR);
        }
        MeowArchiveStyle.disableScissor();

        int contentH = dpIds.size() * ROW_H;
        if (contentH > listH) {
            int trackH = listH - 4;
            int thumbH = Math.max(16, trackH * listH / contentH);
            int maxScroll = contentH - listH;
            int progress = Math.min(trackH - thumbH,
                    (int) ((long) dpScroll * (trackH - thumbH) / Math.max(1, maxScroll)));
            int barX = listX + listW - 7;
            MeowArchiveStyle.fill(barX, listY + 2, barX + 5, listY + 2 + trackH, 0x40000000);
            MeowArchiveStyle.fill(barX, listY + 2 + progress, barX + 5,
                    listY + 2 + progress + thumbH, 0xCCFFFFFF);
        }
    }

    /** 展开箭头：展开时朝下，收起时朝右。 */
    private void drawArrow(int x, int y, boolean open) {
        int color = MeowArchiveStyle.SUBTEXT_COLOR;
        for (int i = 0; i < 3; i++) {
            if (open) {
                MeowArchiveStyle.fill(x + i, y + i, x + 7 - i, y + i + 1, color);
            } else {
                MeowArchiveStyle.fill(x + i, y + i, x + i + 1, y + 7 - i, color);
            }
        }
    }

    private void renderStatus() {
        ExportService service = ExportService.get();
        StructureExportService structure = StructureExportService.get();
        if (!service.isRunning() && structure.isRunning()) {
            double fraction = structure.progressFraction();
            ExportHud.draw(fontRenderer, contentLeft, statusY, contentRight - contentLeft,
                    "导出中：" + structure.currentLabel(), fraction,
                    ExportHud.detail(structure.done(), structure.total(), fraction,
                            structure.phaseText()));
            return;
        }
        if (!service.isRunning() && SelectionExportService.get().isRunning()) {
            SelectionExportService selection = SelectionExportService.get();
            ExportHud.draw(fontRenderer, contentLeft, statusY, contentRight - contentLeft,
                    "选区导出中", selection.progressFraction(), selection.message());
            return;
        }
        if (service.isRunning()) {
            String label = MeowArchiveStyle.clamp(fontRenderer, "导出中：" + service.currentLabel(),
                    contentRight - contentLeft);
            fontRenderer.drawString(label, contentLeft, statusY, MeowArchiveStyle.ACCENT);
            int barW = contentRight - contentLeft;
            MeowArchiveStyle.fill(contentLeft, statusY + 11, contentLeft + barW, statusY + 17, 0x66000000);
            // 用精确浮点比例画进度条，避免只按条目数取整导致长时间停在 0%
            double fraction = service.progressFraction();
            int filled = (int) (barW * fraction);
            MeowArchiveStyle.fill(contentLeft, statusY + 11, contentLeft + filled, statusY + 17,
                    0xFFD0A060);
            String detail = service.done() + " / " + service.total()
                    + "  " + String.format(Locale.ROOT, "%.2f%%", fraction * 100.0);
            List<String> log = service.recentLog();
            if (!log.isEmpty()) {
                detail += " · " + log.get(log.size() - 1);
            }
            fontRenderer.drawString(MeowArchiveStyle.clamp(fontRenderer, detail,
                    contentRight - contentLeft), contentLeft, statusY + 20,
                    MeowArchiveStyle.SUBTEXT_COLOR);
            return;
        }
        String line;
        int color;
        if (!message.isEmpty()) {
            line = message;
            color = MeowArchiveStyle.ACCENT;
        } else if (!service.error().isEmpty()) {
            line = service.error();
            color = MeowArchiveStyle.DANGER;
        } else if (!service.lastResult().isEmpty()) {
            line = service.lastResult();
            color = MeowArchiveStyle.ACCENT;
        } else {
            line = "就绪";
            color = MeowArchiveStyle.SUBTEXT_COLOR;
        }
        fontRenderer.drawString(MeowArchiveStyle.clamp(fontRenderer, line, contentRight - contentLeft),
                contentLeft, statusY, color);
        fontRenderer.drawString(MeowArchiveStyle.clamp(fontRenderer,
                "输出：" + ExporterConfig.get().outputPath(), contentRight - contentLeft),
                contentLeft, statusY + 11, MeowArchiveStyle.SUBTEXT_COLOR);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int mouseButton) {
        // 页签点击（列表标题行）
        if (mouseButton == 0 && mouseY >= contentTop - 3 && mouseY <= contentTop + 12) {
            String tabNs = "命名空间";
            int tabDpX = listX + fontRenderer.getStringWidth(tabNs) + 16;
            if (mouseX >= listX && mouseX <= listX + fontRenderer.getStringWidth(tabNs) + 6) {
                datapackTab = false;
                return true;
            }
            if (mouseX >= tabDpX - 6
                    && mouseX <= tabDpX + fontRenderer.getStringWidth("数据包") + 6) {
                if (!datapackTab) {
                    buildDatapackEntries();
                }
                datapackTab = true;
                return true;
            }
        }
        // 数据包页签：点一行即开始导出
        if (datapackTab && MeowArchiveStyle.inRect(listX, listY, listW, listH, mouseX, mouseY)) {
            int idx = dpScroll + (int) ((mouseY - listY) / ROW_H);
            if (idx >= 0 && idx < dpIds.size()) {
                if (ExportService.get().isRunning()) {
                    message = "已有任务在运行";
                } else {
                    ExporterConfig.save();
                    String err = DatapackItemExport.start(dpIds.get(idx));
                    message = err == null ? ("数据包导出已开始：" + dpIds.get(idx)) : err;
                }
            }
            return true;
        }
        if (nsSearch.mouseClicked(mouseX, mouseY, mouseButton)) {
            return true;
        }
        if (mouseButton == 0 && MeowArchiveStyle.inRect(brightnessX, brightnessY, brightnessW,
                brightnessH, mouseX, mouseY)) {
            brightnessDragging = true;
            updateIconBrightness(mouseX);
            return true;
        }
        if (mouseButton == 0 && MeowArchiveStyle.inRect(listX, listY, listW, listH, mouseX, mouseY)) {
            int row = (int) ((mouseY - listY) / ROW_H);
            int idx = scroll + row;
            if (idx < rows.size()) {
                Row item = rows.get(idx);
                NsEntry entry = item.group;
                // 复选框只负责勾选；模组行点其它地方展开 / 收起
                boolean onBox = mouseX < listX + 8 + MeowArchiveStyle.checkSize();
                if (!onBox && item.child == null && entry.ids.size() > 1) {
                    if (!expanded.remove(entry.key)) {
                        expanded.add(entry.key);
                    }
                    refreshNamespaces();
                    return true;
                }
                if (item.child == null) {
                    // 整组一起勾选/取消，避免同一模组的命名空间被拆散
                    if (selected.containsAll(entry.ids)) {
                        selected.removeAll(entry.ids);
                    } else {
                        selected.addAll(entry.ids);
                    }
                } else if (!selected.remove(item.child)) {
                    selected.add(item.child);
                }
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, mouseButton);
    }

    @Override
    public boolean mouseDragged(double mouseX, double mouseY, int button, double dragX, double dragY) {
        if (brightnessDragging) {
            updateIconBrightness(mouseX);
            return true;
        }
        return super.mouseDragged(mouseX, mouseY, button, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(double mouseX, double mouseY, int button) {
        if (brightnessDragging) {
            brightnessDragging = false;
            ExporterConfig.save();
        }
        return super.mouseReleased(mouseX, mouseY, button);
    }

    @Override
    public void onGuiClosed() {
        ExporterConfig.save();
        super.onGuiClosed();
    }

    @Override
    public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (nsSearch.keyPressed(keyCode, scanCode, modifiers)) {
            refreshNamespaces();
            return true;
        }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }

    @Override
    public boolean charTyped(char codePoint, int modifiers) {
        if (nsSearch.charTyped(codePoint, modifiers)) {
            refreshNamespaces();
            return true;
        }
        return super.charTyped(codePoint, modifiers);
    }

    @Override
    public boolean mouseScrolled(double delta) {
        if (datapackTab) {
            int shown = Math.max(1, listH / ROW_H);
            if (delta != 0 && dpIds.size() > shown) {
                dpScroll = Math.max(0, Math.min(dpIds.size() - shown,
                        dpScroll - (int) Math.signum(delta)));
                return true;
            }
            return false;
        }
        if (delta != 0 && rows.size() > visibleRows) {
            scroll = Math.max(0, Math.min(rows.size() - visibleRows,
                    scroll - (int) Math.signum(delta)));
            return true;
        }
        return false;
    }

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }

    private void refreshNamespaces() {
        String query = nsSearch == null ? "" : nsSearch.getText().trim().toLowerCase(Locale.ROOT);
        rows.clear();
        for (NsEntry entry : namespaces) {
            boolean nameHit = entry.name.toLowerCase(Locale.ROOT).contains(query);
            List<String> hits = new ArrayList<>();
            for (String id : entry.ids) {
                if (query.isEmpty() || nameHit || id.toLowerCase(Locale.ROOT).contains(query)) {
                    hits.add(id);
                }
            }
            if (hits.isEmpty()) {
                continue;
            }
            rows.add(new Row(entry, null));
            // 搜索时自动展开命中的子项，方便直接勾选单个命名空间
            boolean open = (!query.isEmpty() || expanded.contains(entry.key))
                    && entry.ids.size() > 1;
            if (open) {
                for (String id : hits) {
                    rows.add(new Row(entry, id));
                }
            }
        }
        int maxScroll = Math.max(0, rows.size() - visibleRows);
        scroll = Math.min(scroll, maxScroll);
    }

    /** 预先算好数据包页签的内容：命名空间 + 显示名 + 可导出物品数，按数量降序。 */
    private void buildDatapackEntries() {
        dpIds.clear();
        dpLabels.clear();
        dpCounts.clear();
        dpScroll = 0;
        DatapackItemExport.Snapshot snapshot;
        try {
            snapshot = DatapackItemExport.snapshot();
        } catch (Throwable t) {
            ExporterLog.LOG.debug("读取数据包列表失败: {}", t.toString());
            return;
        }
        for (String ns : snapshot.namespaces) {
            dpIds.add(ns);
            dpCounts.add(snapshot.count(ns));
            dpLabels.add(datapackLabel(ns));
        }
    }

    /** 数据包行显示为「模组名 (ns)」；归属方取不到时只显示命名空间。 */
    private String datapackLabel(String ns) {
        String name = ns;
        try {
            ClientPlatform.NamespaceOwner owner = ClientPlatform.namespaceOwner(ns);
            if (owner != null && owner.name != null && !owner.name.isEmpty()) {
                name = owner.name;
            }
        } catch (Throwable ignored) {
            // 归属解析失败就用命名空间本身
        }
        return name.equals(ns) ? ns : name + " (" + ns + ")";
    }

    /** 列表中的一行：child 为 null 是模组行，否则是展开出来的命名空间子行。 */
    private static final class Row {
        final NsEntry group;
        final String child;

        Row(NsEntry group, String child) {
            this.group = group;
            this.child = child;
        }
    }

    /** 一个归属方（模组 jar）下的同源命名空间。 */
    private static final class NsEntry {
        final String key;
        final String name;
        final List<String> ids = new ArrayList<>();

        NsEntry(String key, String name) {
            this.key = key;
            this.name = name;
        }

        String title() {
            return ids.size() > 1 ? name + " · " + ids.size() + " 个命名空间" : name;
        }

        String subtitle() {
            return String.join(", ", ids);
        }
    }
}
