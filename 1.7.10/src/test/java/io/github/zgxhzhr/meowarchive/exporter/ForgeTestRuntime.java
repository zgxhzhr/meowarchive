package io.github.zgxhzhr.meowarchive.exporter;

import cpw.mods.fml.common.Loader;
import cpw.mods.fml.relauncher.FMLRelaunchLog;
import cpw.mods.fml.relauncher.Side;
import net.minecraft.init.Bootstrap;
import net.minecraft.launchwrapper.LaunchClassLoader;
import java.io.File;
import java.io.PrintStream;
import java.net.URLClassLoader;
import java.util.Collections;

public final class ForgeTestRuntime {
    private ForgeTestRuntime() {}

    public static void run(Class<?> testClass, String method) throws Exception {
        // 旧版 FML 依赖 LaunchClassLoader，隔离每次测试的游戏注册表。
        URLClassLoader parent = (URLClassLoader) testClass.getClassLoader();
        PrintStream out = System.out, err = System.err;
        try (LaunchClassLoader loader = new LaunchClassLoader(parent.getURLs())) {
            loader.addClassLoaderExclusion("org.junit.");
            loader.loadClass(testClass.getName()).getMethod(method).invoke(null);
        } finally {
            System.setOut(out);
            System.setErr(err);
        }
    }

    public static void bootstrap() throws Exception {
        java.lang.reflect.Field side = FMLRelaunchLog.class.getDeclaredField("side");
        side.setAccessible(true);
        side.set(null, Side.CLIENT);
        Loader.injectData("7", "10", "99", "99", "1.7.10", "stable", new File("."), Collections.emptyList());
        Bootstrap.func_151354_b();
    }
}
