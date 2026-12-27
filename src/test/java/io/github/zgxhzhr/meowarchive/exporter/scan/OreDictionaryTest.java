package io.github.zgxhzhr.meowarchive.exporter.scan;

import cpw.mods.fml.common.Loader;
import cpw.mods.fml.relauncher.FMLRelaunchLog;
import cpw.mods.fml.relauncher.Side;
import net.minecraft.init.Bootstrap;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.launchwrapper.LaunchClassLoader;
import net.minecraftforge.oredict.OreDictionary;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.io.PrintStream;
import java.net.URLClassLoader;
import java.util.Collections;

import static org.junit.jupiter.api.Assertions.*;

public class OreDictionaryTest {
    @Test
    void matchesMetadataAndWildcardsWithoutDroppingShortNames() throws Exception {
        // 旧版 FML 依赖 LaunchClassLoader，同时隔离测试注册的矿辞。
        URLClassLoader parent = (URLClassLoader) getClass().getClassLoader();
        PrintStream out = System.out, err = System.err;
        try (LaunchClassLoader loader = new LaunchClassLoader(parent.getURLs())) {
            loader.addClassLoaderExclusion("org.junit.");
            loader.loadClass(getClass().getName()).getMethod("verifyOres").invoke(null);
        } finally {
            System.setOut(out);
            System.setErr(err);
        }
    }

    public static void verifyOres() throws Exception {
        java.lang.reflect.Field side = FMLRelaunchLog.class.getDeclaredField("side");
        side.setAccessible(true);
        side.set(null, Side.CLIENT);
        Loader.injectData("7", "10", "99", "99", "1.7.10", "stable", new File("."), Collections.emptyList());
        Bootstrap.func_151354_b();
        ItemStack red = new ItemStack(Items.dye, 1, 1);
        ItemStack blue = new ItemStack(Items.dye, 1, 4);
        OreDictionary.registerOre("testColorRed", red);
        assertTrue(RegistryScanner.oreDictNames(red).contains("testColorRed"));
        OreDictionary.registerOre("testColor", new ItemStack(Items.dye, 1, OreDictionary.WILDCARD_VALUE));
        OreDictionary.registerOre("testColorBlue", blue);
        OreDictionary.registerOre("testColor", red);
        String redTags = RegistryScanner.oreDictNames(red);
        String blueTags = RegistryScanner.oreDictNames(blue);
        assertTrue(redTags.contains("testColor,testColorRed"), redTags);
        assertEquals(redTags.indexOf("testColor,"), redTags.lastIndexOf("testColor,"));
        assertFalse(redTags.contains("testColorBlue"), redTags);
        assertTrue(blueTags.contains("testColor,testColorBlue"), blueTags);
        assertFalse(blueTags.contains("testColorRed"), blueTags);
    }
}
