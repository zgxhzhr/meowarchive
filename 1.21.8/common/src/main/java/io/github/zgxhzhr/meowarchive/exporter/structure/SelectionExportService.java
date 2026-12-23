package io.github.zgxhzhr.meowarchive.exporter.structure;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import io.github.zgxhzhr.meowarchive.exporter.gui.ExportHud;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;

import javax.imageio.ImageIO;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;

/**
 * 选区（多方块机器）导出：服务端线程读真实存档区域 → 客户端烘焙模型 → 落 HTML。
 *
 * <p>和 {@link StructureExportService} 的差别只在数据来源：不枚举注册表、不往虚空维度放置，
 * 直接读玩家所在维度里选中的那块区域，因此模组多方块机器、组合模型都能原样导出。
 * 最终 jsonl 放在 {@code <输出目录>/多方块结构_<自定义名称>.jsonl}（与物品/方块产物同级），
 * 预览 HTML/JSON/图集分离放在 {@code <输出目录>/多方块结构_<自定义名称>/}。
 */
public final class SelectionExportService {
    private static final SelectionExportService INSTANCE = new SelectionExportService();
    private static final com.google.gson.Gson GSON =
            new com.google.gson.GsonBuilder().disableHtmlEscaping().create();
    /** 和结构导出同量级的上限，防止误选整个区块群把内存打爆。 */
    private static final long MAX_VOLUME = 6_000_000L;
    /** 选区没有命名空间归属，统一放在这个伪命名空间下。 */
    private static final String NAMESPACE = "selection";
    /** 多方块产物统一使用的前缀：最终 jsonl 与预览目录都按这个命名。 */
    private static final String PREFIX = "多方块结构_";

    private enum Phase {
        IDLE, CAPTURE, BUILD
    }

    private Phase phase = Phase.IDLE;
    private CompletableFuture<StructureData> future;
    private StructureData data;
    /** 异步烘焙中的快照；回调靠它识别自己是否已被新一轮顶掉。 */
    private StructureData writingSnapshot;
    private boolean writing;
    /** 用户起的名字：直接当文件名和显示名，允许中文。 */
    private String name = "";
    /** 由名字派生的 ASCII 路径，只用于 registerName（ResourceLocation 只接受 ASCII）。 */
    private String idPath = "machine";
    private String message = "";
    private long startedAt;
    private Path output;
    /** 选区在真实世界里的最小角，录制真实方块实体时用来还原世界坐标。 */
    private BlockPos origin = BlockPos.ZERO;

    private SelectionExportService() {
    }

    public static SelectionExportService get() {
        return INSTANCE;
    }

    public synchronized boolean isRunning() {
        return phase != Phase.IDLE;
    }

    public synchronized String message() {
        return message;
    }

    /** 启动一次选区导出；返回错误信息，成功返回 null。包含选区内的实体。 */
    public synchronized String start(String rawName, BlockPos a, BlockPos b) {
        return start(rawName, a, b, true);
    }

    /** @param includeEntities 是否把选区内的非玩家实体一并写入导出结果 */
    public synchronized String start(String rawName, BlockPos a, BlockPos b,
                                     boolean includeEntities) {
        if (phase != Phase.IDLE) {
            return "已有选区导出在运行";
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) {
            return "请先进入一个世界";
        }
        MinecraftServer server = mc.getSingleplayerServer();
        if (server == null) {
            return "选区导出需要单人游戏";
        }
        ServerLevel level = server.getLevel(mc.player.level().dimension());
        if (level == null) {
            return "当前维度不可用";
        }
        int minX = Math.min(a.getX(), b.getX());
        int minY = Math.min(a.getY(), b.getY());
        int minZ = Math.min(a.getZ(), b.getZ());
        int sx = Math.abs(a.getX() - b.getX()) + 1;
        int sy = Math.abs(a.getY() - b.getY()) + 1;
        int sz = Math.abs(a.getZ() - b.getZ()) + 1;
        if ((long) sx * sy * sz > MAX_VOLUME) {
            return "选区过大（" + sx + "×" + sy + "×" + sz + "）";
        }
        name = displayName(rawName);
        idPath = sanitize(rawName);
        output = ExporterConfig.get().outputPath();
        startedAt = System.currentTimeMillis();
        message = "正在读取选区 " + sx + "×" + sy + "×" + sz + "…";
        BlockPos origin = new BlockPos(minX, minY, minZ);
        this.origin = origin;
        data = null;
        writing = false;
        writingSnapshot = null;
        ResourceLocation id = ResourceLocation.fromNamespaceAndPath(NAMESPACE, idPath);
        future = server.submit(() -> StructureCapture.captureRegion(
                level, id, origin, sx, sy, sz, includeEntities));
        phase = Phase.CAPTURE;
        ExporterLog.LOG.info("选区导出开始：{} {}x{}x{} @ {}", name, sx, sy, sz, origin);
        return null;
    }

    /** 客户端每个 tick 检查服务端读取是否完成；烘焙要等渲染阶段。 */
    public synchronized void tick() {
        if (phase != Phase.CAPTURE || future == null) {
            return;
        }
        if (!future.isDone()) {
            return;
        }
        try {
            data = future.join();
            future = null;
            phase = Phase.BUILD;
            message = "正在烘焙模型…";
        } catch (Throwable t) {
            future = null;
            fail("选区读取失败：" + rootMessage(t));
        }
    }

    /** 方块实体录制必须在渲染阶段做（和结构导出一致）。 */
    public synchronized void onHudRender(GuiGraphics graphics) {
        if (phase == Phase.BUILD) {
            startWrite();
        }
        if (phase == Phase.IDLE || Minecraft.getInstance().screen != null || graphics == null) {
            return;
        }
        ExportHud.draw(graphics, 10, 10, 320, "选区导出：" + name,
                phase == Phase.BUILD ? 0.8 : 0.4, message);
    }

    private void startWrite() {
        if (writing) {
            return;
        }
        StructureData snapshot = data;
        data = null;
        if (snapshot == null) {
            phase = Phase.IDLE;
            return;
        }
        writing = true;
        writingSnapshot = snapshot;
        // 1.21.5 起模型烘焙需要异步离屏渲染，结果在后续帧回调里到达
        StructureModelBuilder.build(snapshot, origin, result -> {
            if (writingSnapshot != snapshot) {
                return;
            }
            writing = false;
            writingSnapshot = null;
            if (result == null) {
                fail("选区导出失败：模型烘焙失败");
                return;
            }
            try {
                Path dir = output.resolve(PREFIX + name);
                Files.createDirectories(dir);
                Path html = dir.resolve(name + ".html");
                StructureHtmlWriter.write(html, dir.resolve(name + ".json"), result);
                ImageIO.write(result.atlas, "png", dir.resolve(name + "_atlas.png").toFile());
                writeSummaryLine(snapshot, result);
                message = "选区已导出：" + snapshot.sizeX + "×" + snapshot.sizeY + "×" + snapshot.sizeZ
                        + " · " + snapshot.nonAirCount + " 方块 → " + html;
                ExporterLog.LOG.info("选区导出完成：{}（{} ms）", html,
                        System.currentTimeMillis() - startedAt);
                phase = Phase.IDLE;
                Minecraft mc = Minecraft.getInstance();
                if (mc.player != null) {
                    mc.player.displayClientMessage(Component.literal(message), false);
                    String hint = borderHint(snapshot);
                    if (hint != null) {
                        mc.player.displayClientMessage(Component.literal(hint), false);
                    }
                }
            } catch (Throwable t) {
                ExporterLog.LOG.error("选区导出写入失败", t);
                fail("选区导出失败：" + rootMessage(t));
            }
        });
    }

    /**
     * 选框外紧贴方块时的提示。
     *
     * <p>多方块机器常有一圈部件伸到选框外（顶盖、管道、接口），导出结果只含框内部分；
     * 用户看不出来是「没选中」还是「没导出来」，所以这里明确说清方向。
     */
    private String borderHint(StructureData snapshot) {
        if (snapshot.borderCount <= 0 || snapshot.borderFaces.isEmpty()) {
            return null;
        }
        StringBuilder faces = new StringBuilder();
        for (int face : snapshot.borderFaces) {
            String label = switch (face) {
                case 0 -> "西";
                case 1 -> "东";
                case 2 -> "下";
                case 3 -> "上";
                case 4 -> "北";
                default -> "南";
            };
            if (faces.indexOf(label) < 0) {
                faces.append(faces.isEmpty() ? "" : "/").append(label);
            }
        }
        StringBuilder names = new StringBuilder();
        for (BlockState state : snapshot.borderStates) {
            if (names.length() > 0) {
                names.append("、");
            }
            names.append(state.getBlock().getName().getString());
        }
        return "提示：选框" + faces + "侧紧贴 " + snapshot.borderCount + " 个框外方块（" + names
                + "），机器外观可能不完整——需要的话把选区向" + faces + "各扩一格再导一次";
    }

    /** 写最终 jsonl：每个多方块结构独立一个文件，和物品/方块产物同级，kind 用 machine 区分。 */
    private void writeSummaryLine(StructureData snapshot, StructureModelBuilder.Result result) {
        try {
            Path file = output.resolve(PREFIX + name + ".jsonl");
            Files.createDirectories(file.getParent());
            com.google.gson.JsonObject line = new com.google.gson.JsonObject();
            line.addProperty("name", name);
            line.addProperty("Englishname", name);
            line.addProperty("registerName", snapshot.id.toString());
            line.addProperty("kind", "machine");
            line.addProperty("kindName", "多方块机器");
            line.addProperty(io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.FIELD, io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.VERSION);
            line.add("structure", result.json);
            try (java.io.BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
                GSON.toJson(line, writer);
                writer.write('\n');
            }
        } catch (Exception e) {
            ExporterLog.LOG.warn("多方块结构 jsonl 写入失败 {}: {}", name, e.toString());
        }
    }

    private void fail(String text) {
        message = text;
        phase = Phase.IDLE;
        data = null;
        writing = false;
        writingSnapshot = null;
        ExporterLog.LOG.warn(text);
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) {
            mc.player.displayClientMessage(Component.literal(text), false);
        }
    }

    /** 用户给的显示名：允许中文，只把文件系统非法字符换成下划线。 */
    private static String displayName(String raw) {
        String text = raw == null ? "" : raw.trim();
        StringBuilder sb = new StringBuilder();
        for (char c : text.toCharArray()) {
            if (c < 0x20 || c == '/' || c == '\\' || c == ':' || c == '*'
                    || c == '?' || c == '"' || c == '<' || c == '>' || c == '|') {
                sb.append('_');
            } else {
                sb.append(c);
            }
        }
        String cleaned = sb.toString().trim().replaceAll("^_+|_+$", "");
        return cleaned.isEmpty() ? "machine" : cleaned;
    }

    /** 名称要能当 ResourceLocation 路径：只留小写字母、数字与 _ - . 。 */
    private static String sanitize(String raw) {
        StringBuilder sb = new StringBuilder();
        String text = raw == null ? "" : raw.toLowerCase(Locale.ROOT);
        for (char c : text.toCharArray()) {
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || c == '_' || c == '-' || c == '.') {
                sb.append(c);
            } else if (c == ' ' || c == '/' || c == '\\') {
                sb.append('_');
            }
        }
        String cleaned = sb.toString().replaceAll("^_+|_+$", "");
        return cleaned.isEmpty() ? "machine" : cleaned;
    }

    private static String rootMessage(Throwable t) {
        Throwable cause = t;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause.getMessage() == null ? cause.toString() : cause.getMessage();
    }
}
