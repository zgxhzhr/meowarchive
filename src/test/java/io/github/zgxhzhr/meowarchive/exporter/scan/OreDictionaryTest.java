package io.github.zgxhzhr.meowarchive.exporter.scan;

import io.github.zgxhzhr.meowarchive.exporter.ForgeTestRuntime;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraftforge.oredict.OreDictionary;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class OreDictionaryTest {
    @Test
    void matchesMetadataAndWildcardsWithoutDroppingShortNames() throws Exception {
        ForgeTestRuntime.run(getClass(), "verifyOres");
    }

    public static void verifyOres() throws Exception {
        ForgeTestRuntime.bootstrap();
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
