package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import net.minecraft.block.state.IBlockState;
import net.minecraft.client.Minecraft;
import net.minecraft.util.ChatComponentText;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.World;

import javax.imageio.ImageIO;
import java.io.BufferedWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

/**
 * 选区（多方块机器）导出（1.8.9 旧架构版）：从当前客户端已加载的世界读取选中区域，
 * 烘焙模型后落 HTML。旧版没有服务端线程隔离，读取与烘焙都在客户端 tick 中完成。
 *
 * <p>最终 jsonl 放在 {@code <输出目录>/多方块结构_<自定义名称>.jsonl}，
 * 预览 HTML/JSON/图集分离放在 {@code <输出目录>/多方块结构_<自定义名称>/}。
 */
public final class SelectionExportService {
    private static final SelectionExportService INSTANCE = new SelectionExportService();
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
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
    private StructureData data;
    /** 用户起的名字：直接当文件名和显示名，允许中文。 */
    private String name = "";
    /** 由名字派生的 ASCII 路径，只用于 registerName。 */
    private String idPath = "machine";
    private String message = "";
    private long startedAt;
    private Path output;
    /** 选区在真实世界里的最小角。 */
    private int originX;
    private int originY;
    private int originZ;
    private int sizeX;
    private int sizeY;
    private int sizeZ;
    /** 是否把选区里的实体一起采进 structure.json。 */
    private boolean includeEntities = true;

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

    /** 粗略进度：读取阶段 30%，烘焙阶段 70%，供 HUD 画进度条。 */
    public synchronized double progressFraction() {
        if (phase == Phase.CAPTURE) {
            return 0.3;
        }
        if (phase == Phase.BUILD) {
            return 0.7;
        }
        return 1.0;
    }

    /** 启动一次选区导出；返回错误信息，成功返回 null。 */
    public synchronized String start(String rawName,
                                     int x1, int y1, int z1, int x2, int y2, int z2) {
        return start(rawName, x1, y1, z1, x2, y2, z2, true);
    }

    /** 启动一次选区导出，可指定是否包含实体；返回错误信息，成功返回 null。 */
    public synchronized String start(String rawName,
                                     int x1, int y1, int z1, int x2, int y2, int z2,
                                     boolean includeEntities) {
        if (phase != Phase.IDLE) {
            return "已有选区导出在运行";
        }
        this.includeEntities = includeEntities;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null || mc.thePlayer == null) {
            return "请先进入一个世界";
        }
        originX = Math.min(x1, x2);
        originY = Math.min(y1, y2);
        originZ = Math.min(z1, z2);
        sizeX = Math.abs(x1 - x2) + 1;
        sizeY = Math.abs(y1 - y2) + 1;
        sizeZ = Math.abs(z1 - z2) + 1;
        if ((long) sizeX * sizeY * sizeZ > MAX_VOLUME) {
            return "选区过大（" + sizeX + "×" + sizeY + "×" + sizeZ + "）";
        }
        name = displayName(rawName);
        idPath = sanitize(rawName);
        output = ExporterConfig.get().outputPath();
        startedAt = System.currentTimeMillis();
        message = "正在读取选区 " + sizeX + "×" + sizeY + "×" + sizeZ + "…";
        data = null;
        phase = Phase.CAPTURE;
        ExporterLog.LOG.info("选区导出开始：{} {}x{}x{} @ {}, {}, {}", name, sizeX, sizeY, sizeZ,
                originX, originY, originZ);
        return null;
    }

    /** 客户端每个 tick 推进：读取真实世界区域 → 烘焙 → 落盘。 */
    public synchronized void tick() {
        if (phase == Phase.IDLE) {
            return;
        }
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.theWorld == null) {
            fail("世界已退出，选区导出中止");
            return;
        }
        if (phase == Phase.CAPTURE) {
            try {
                World world = mc.theWorld;
                ResourceLocation id = new ResourceLocation(NAMESPACE, idPath);
                data = StructureCapture.captureRegion(world, id, originX, originY, originZ,
                        sizeX, sizeY, sizeZ, false, includeEntities);
                phase = Phase.BUILD;
                message = "正在烘焙模型…";
            } catch (Throwable t) {
                fail("选区读取失败：" + rootMessage(t));
            }
            return;
        }
        if (phase == Phase.BUILD) {
            try {
                write();
            } catch (Throwable t) {
                ExporterLog.LOG.error("选区导出写入失败", t);
                fail("选区导出失败：" + rootMessage(t));
            }
        }
    }

    private void write() throws Exception {
        StructureData snapshot = data;
        data = null;
        if (snapshot == null) {
            phase = Phase.IDLE;
            return;
        }
        Path dir = output.resolve(PREFIX + name);
        Files.createDirectories(dir);
        Path html = dir.resolve(name + ".html");
        StructureModelBuilder.Result result = StructureModelBuilder.build(snapshot,
                originX, originY, originZ);
        StructureHtmlWriter.write(html, dir.resolve(name + ".json"), result);
        ImageIO.write(result.atlas, "png", dir.resolve(name + "_atlas.png").toFile());
        writeSummaryLine(snapshot, result);
        message = "选区已导出：" + snapshot.sizeX + "×" + snapshot.sizeY + "×" + snapshot.sizeZ
                + " · " + snapshot.nonAirCount + " 方块"
                + (snapshot.entities.isEmpty() ? "" : " · " + snapshot.entities.size() + " 实体")
                + " → " + html;
        ExporterLog.LOG.info("选区导出完成：{}（{} ms）", html, System.currentTimeMillis() - startedAt);
        phase = Phase.IDLE;
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && mc.thePlayer != null) {
            try {
                mc.thePlayer.addChatMessage(new ChatComponentText(message));
                String hint = borderHint(snapshot);
                if (hint != null) {
                    mc.thePlayer.addChatMessage(new ChatComponentText(hint));
                }
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 选框外紧贴方块时的提示。
     */
    private String borderHint(StructureData snapshot) {
        if (snapshot.borderCount <= 0 || snapshot.borderFaces.isEmpty()) {
            return null;
        }
        StringBuilder faces = new StringBuilder();
        for (int face : snapshot.borderFaces) {
            String label;
            switch (face) {
                case 0:
                    label = "西";
                    break;
                case 1:
                    label = "东";
                    break;
                case 2:
                    label = "下";
                    break;
                case 3:
                    label = "上";
                    break;
                case 4:
                    label = "北";
                    break;
                default:
                    label = "南";
                    break;
            }
            if (faces.indexOf(label) < 0) {
                faces.append(faces.length() == 0 ? "" : "/").append(label);
            }
        }
        StringBuilder names = new StringBuilder();
        for (IBlockState state : snapshot.borderStates) {
            if (names.length() > 0) {
                names.append("、");
            }
            names.append(state.getBlock().getLocalizedName());
        }
        return "提示：选框" + faces + "侧紧贴 " + snapshot.borderCount + " 个框外方块（" + names
                + "），机器外观可能不完整——需要的话把选区向" + faces + "各扩一格再导一次";
    }

    /** 写最终 jsonl：每个多方块结构独立一个文件，和物品/方块产物同级，kind 用 machine 区分。 */
    private void writeSummaryLine(StructureData snapshot, StructureModelBuilder.Result result) {
        try {
            Path file = output.resolve(PREFIX + name + ".jsonl");
            Files.createDirectories(file.getParent());
            JsonObject line = new JsonObject();
            line.addProperty("name", name);
            line.addProperty("Englishname", name);
            line.addProperty("registerName", snapshot.id.toString());
            line.addProperty("kind", "machine");
            line.addProperty("kindName", "多方块机器");
            line.addProperty(io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.FIELD, io.github.zgxhzhr.meowarchive.exporter.ExporterVersion.VERSION);
            line.add("structure", result.json);
            try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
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
        ExporterLog.LOG.warn(text);
        Minecraft mc = Minecraft.getMinecraft();
        if (mc != null && mc.thePlayer != null) {
            try {
                mc.thePlayer.addChatMessage(new ChatComponentText(text));
            } catch (Throwable ignored) {
            }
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
