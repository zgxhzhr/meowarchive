package io.github.zgxhzhr.meowarchive.exporter;

import io.github.zgxhzhr.meowarchive.exporter.client.ClientEvents;
import io.github.zgxhzhr.meowarchive.exporter.client.CommandMeowArchive;
import io.github.zgxhzhr.meowarchive.exporter.render.EntityCapture;
import io.github.zgxhzhr.meowarchive.exporter.render.VoidEntityCapture;
import io.github.zgxhzhr.meowarchive.exporter.world.VoidDimension;
import cpw.mods.fml.common.Mod;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.event.FMLPreInitializationEvent;
import net.minecraftforge.client.ClientCommandHandler;

/**
 * 客户端专用的内容导出器。只注册一个物品、一个客户端命令与若干客户端事件，
 * 不参与服务端逻辑。
 */
@Mod(modid = MeowArchive.MOD_ID, name = "Meow Archive Exporter", version = "1.0.0",
        acceptableRemoteVersions = "*")
public final class MeowArchive {
    public static final String MOD_ID = "meowarchive";

    @Mod.Instance(MOD_ID)
    public static MeowArchive INSTANCE;

    @Mod.EventHandler
    public void preInit(FMLPreInitializationEvent event) {
        ModItems.register();
        // 客户端与服务端都要认识这个维度；拍摄后端只在客户端安装
        VoidDimension.register();
        if (event.getSide().isClient()) {
            EntityCapture.install(VoidEntityCapture.INSTANCE);
        }
        ClientEvents.register();
    }

    @Mod.EventHandler
    public void init(FMLInitializationEvent event) {
        ClientCommandHandler.instance.registerCommand(new CommandMeowArchive());
    }
}
