package io.github.zgxhzhr.meowarchive.exporter.client;

import io.github.zgxhzhr.meowarchive.exporter.SingleEntityPicker;
import io.github.zgxhzhr.meowarchive.exporter.gui.ExporterScreen;
import cpw.mods.fml.relauncher.Side;
import cpw.mods.fml.relauncher.SideOnly;
import net.minecraft.client.Minecraft;
import net.minecraft.command.CommandBase;
import net.minecraft.command.ICommandSender;
import net.minecraft.command.WrongUsageException;
import net.minecraft.util.ChatComponentText;

import java.util.ArrayList;
import java.util.List;

/**
 * 客户端命令 /meowarchive：打开导出界面。
 */
@SideOnly(Side.CLIENT)
public final class CommandMeowArchive extends CommandBase {

    @Override
    public String getCommandName() {
        return "meowarchive";
    }

    @Override
    public String getCommandUsage(ICommandSender sender) {
        return "/meowarchive [entity|block]";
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
            if (!SingleEntityPicker.openForCrosshair()) {
                sender.addChatMessage(new ChatComponentText("准星没有对准实体或方块"));
            }
            return;
        }
        Minecraft.getMinecraft().displayGuiScreen(new ExporterScreen());
    }

    @Override
    public List addTabCompletionOptions(ICommandSender sender, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length <= 1) {
            out.add("entity");
            out.add("block");
        }
        return out;
    }

    @Override
    public boolean isUsernameIndex(String[] args, int index) {
        return false;
    }
}
