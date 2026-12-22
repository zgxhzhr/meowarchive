package io.github.zgxhzhr.meowarchive.exporter.client;

import io.github.zgxhzhr.meowarchive.exporter.gui.ExporterScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.command.CommandBase;
import net.minecraft.command.CommandException;
import net.minecraft.command.ICommandSender;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.text.TextComponentString;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;

import javax.annotation.Nullable;
import java.util.Collections;
import java.util.List;

/**
 * 客户端命令 /meowarchive：打开导出界面。
 */
@SideOnly(Side.CLIENT)
public final class CommandMeowArchive extends CommandBase {

    @Override
    public String getName() {
        return "meowarchive";
    }

    @Override
    public String getUsage(ICommandSender sender) {
        return "/meowarchive";
    }

    @Override
    public int getRequiredPermissionLevel() {
        return 0;
    }

    @Override
    public void execute(MinecraftServer server, ICommandSender sender, String[] args) throws CommandException {
        Minecraft.getMinecraft().addScheduledTask(() -> {
            if (Minecraft.getMinecraft().player == null) {
                sender.sendMessage(new TextComponentString("请先进入一个世界"));
                return;
            }
            if (args.length > 0 && "entity".equalsIgnoreCase(args[0])) {
                io.github.zgxhzhr.meowarchive.exporter.SingleEntityPicker.openForCrosshair();
                return;
            }
            if (args.length > 0 && "selection".equalsIgnoreCase(args[0])) {
                io.github.zgxhzhr.meowarchive.exporter.SelectionMode.begin();
                Minecraft.getMinecraft().displayGuiScreen(null);
                return;
            }
            if (args.length > 0 && "structure".equalsIgnoreCase(args[0])) {
                io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService.Job job =
                        io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService.Job.STRUCTURE;
                String ns = args.length > 1 ? args[1] : "";
                if ("biome".equalsIgnoreCase(ns) || "biomes".equalsIgnoreCase(ns)) {
                    job = io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService.Job.BIOME;
                    ns = args.length > 2 ? args[2] : "";
                } else if ("dimension".equalsIgnoreCase(ns) || "dimensions".equalsIgnoreCase(ns)) {
                    job = io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService.Job.DIMENSION;
                    ns = args.length > 2 ? args[2] : "";
                }
                if (ns == null || ns.isEmpty()) {
                    sender.sendMessage(new TextComponentString(
                            "用法：/meowarchive structure [biome|dimension] <命名空间>"));
                    return;
                }
                String err = io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService.get()
                        .start(job, ns);
                sender.sendMessage(new TextComponentString(err == null
                        ? "已开始" + job.label + "导出：" + ns : err));
                return;
            }
            Minecraft.getMinecraft().displayGuiScreen(new ExporterScreen());
        });
    }

    @Override
    public List<String> getTabCompletions(MinecraftServer server, ICommandSender sender, String[] args,
                                         @Nullable BlockPos targetPos) {
        if (args.length == 1) {
            return getListOfStringsMatchingLastWord(args, "entity", "selection", "structure");
        }
        if (args.length == 2 && "structure".equalsIgnoreCase(args[0])) {
            return getListOfStringsMatchingLastWord(args, "biome", "dimension");
        }
        return Collections.emptyList();
    }

    @Override
    public boolean isUsernameIndex(String[] args, int index) {
        return false;
    }
}
