package io.github.zgxhzhr.meowarchive.exporter.client;

import io.github.zgxhzhr.meowarchive.exporter.SingleEntityPicker;
import io.github.zgxhzhr.meowarchive.exporter.gui.ExporterScreen;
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
        return "/meowarchive [entity]";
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
        if (args.length > 0 && "entity".equalsIgnoreCase(args[0])) {
            SingleEntityPicker.openForCrosshair();
            return;
        }
        Minecraft.getMinecraft().displayGuiScreen(new ExporterScreen());
    }

    @Override
    public List addTabCompletionOptions(ICommandSender sender, String[] args,
                                        net.minecraft.util.BlockPos pos) {
        List<String> out = new ArrayList<>();
        if (args.length == 1 && "entity".startsWith(args[0].toLowerCase(java.util.Locale.ROOT))) {
            out.add("entity");
        }
        return out;
    }

    @Override
    public boolean isUsernameIndex(String[] args, int index) {
        return false;
    }
}
