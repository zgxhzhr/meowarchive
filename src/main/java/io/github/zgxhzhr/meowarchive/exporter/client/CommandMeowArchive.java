package io.github.zgxhzhr.meowarchive.exporter.client;

import io.github.zgxhzhr.meowarchive.exporter.SelectionMode;
import io.github.zgxhzhr.meowarchive.exporter.SingleEntityPicker;
import io.github.zgxhzhr.meowarchive.exporter.gui.ExporterScreen;
import io.github.zgxhzhr.meowarchive.exporter.structure.StructureExportService;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.fml.relauncher.SideOnly;
import net.minecraft.client.Minecraft;
import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.WrongUsageException;
import net.minecraft.util.ChatComponentText;

import java.util.ArrayList;
import java.util.List;

/**
 * 客户端命令 /meowarchive：打开导出界面；/meowarchive entity：对准实体打开单实体渲染界面；
 * /meowarchive selection：进入选区模式；/meowarchive structure [biome|dimension] <命名空间>：直接导出结构/群系/维度。
 */
@SideOnly(Side.CLIENT)
public final class CommandMeowArchive extends CommandBase {

    @Override
    public String getCommandName() {
        return "meowarchive";
    }

    @Override
    public String getCommandUsage(ICommandSender sender) {
        return "/meowarchive [entity|block|selection|structure [biome|dimension] <命名空间>]";
    }

    @Override
    public int getRequiredPermissionLevel() {
        return 0;
    }

    @Override
    public void processCommand(ICommandSender sender, String[] args) throws WrongUsageException {
        if (Minecraft.getMinecraft().thePlayer == null) {
            sender.addChatMessage(new ChatComponentText("请先进入一个世界"));
            return;
        }
        if (args.length > 0
                && ("entity".equalsIgnoreCase(args[0]) || "block".equalsIgnoreCase(args[0]))) {
            // 方块优先于实体，命中什么就打开对应的预览界面
            if (!SingleEntityPicker.openForCrosshair()) {
                sender.addChatMessage(new ChatComponentText("准星没有对准实体或方块"));
            }
            return;
        }
        if (args.length > 0 && "selection".equalsIgnoreCase(args[0])) {
            SelectionMode.begin();
            Minecraft.getMinecraft().displayGuiScreen(null);
            return;
        }
        if (args.length > 0 && "structure".equalsIgnoreCase(args[0])) {
            startStructure(sender, args);
            return;
        }
        Minecraft.getMinecraft().displayGuiScreen(new ExporterScreen());
    }

    /** /meowarchive structure [biome|dimension] <命名空间>：在主线程启动导出并回执。 */
    private void startStructure(final ICommandSender sender, String[] args) {
        final StructureExportService.Job job;
        final String namespace;
        if (args.length < 2) {
            sender.addChatMessage(new ChatComponentText(
                    "用法：/meowarchive structure [biome|dimension] <命名空间>"));
            return;
        }
        if ("biome".equalsIgnoreCase(args[1])) {
            job = StructureExportService.Job.BIOME;
            namespace = args.length >= 3 ? args[2] : "";
        } else if ("dimension".equalsIgnoreCase(args[1])) {
            job = StructureExportService.Job.DIMENSION;
            namespace = args.length >= 3 ? args[2] : "";
        } else {
            job = StructureExportService.Job.STRUCTURE;
            namespace = args[1];
        }
        if (namespace.trim().isEmpty()) {
            sender.addChatMessage(new ChatComponentText(
                    "用法：/meowarchive structure [biome|dimension] <命名空间>"));
            return;
        }
        final Minecraft mc = Minecraft.getMinecraft();
        // 老版本没有调用器，不能从命令线程直接开导出，切回客户端主线程
        mc.addScheduledTask(new Runnable() {
            @Override
            public void run() {
                String error = StructureExportService.get().start(job, namespace);
                sender.addChatMessage(new ChatComponentText(error == null
                        ? "已开始" + job.label + "导出：" + namespace : error));
            }
        });
    }

    @Override
    public List addTabCompletionOptions(ICommandSender sender, String[] args,
                                        net.minecraft.util.BlockPos pos) {
        List<String> out = new ArrayList<>();
        if (args.length <= 1) {
            out.add("entity");
            out.add("block");
            out.add("selection");
            out.add("structure");
        } else if (args.length == 2 && "structure".equalsIgnoreCase(args[0])) {
            out.add("biome");
            out.add("dimension");
        }
        return out;
    }

    @Override
    public boolean isUsernameIndex(String[] args, int index) {
        return false;
    }
}
