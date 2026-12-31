package io.github.zgxhzhr.meowarchive.exporter.structure;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TerrainSurveyTest {
    @Test void surfaceEvidenceWinsOverAirPocket() {
        assertFalse(TerrainSurvey.searchCave(false,false,true,0,64,122));
        assertFalse(TerrainSurvey.searchCave(false,false,false,60,15,88));
        assertTrue(TerrainSurvey.searchCave(false,false,false,4,20,142));
        assertFalse(TerrainSurvey.searchCave(false,true,false,0,15,88));
        assertFalse(TerrainSurvey.searchCave(false,false,false,0,64,63));
        assertTrue(TerrainSurvey.searchCave(false,false,false,0,-24,87));
        assertTrue(TerrainSurvey.searchCave(true,true,false,0,60,128));
    }

    @Test void undergroundBiomeSamplesItsOwnLayerInsteadOfTheSurface() {
        // 地表群系：选址点不低于地表，仍按列高抽样。
        assertEquals(120,TerrainSurvey.probeY(false,150,95,100,120,23,230));
        // twilightforest:underground 的实测值：sampleY=-5、地表 32、窗口 -9..86。
        // 旧逻辑固定按列高 40 抽样，目标群系在地表层不出现，覆盖率恒为 0。
        assertEquals(-5,TerrainSurvey.probeY(false,32,-5,32,40,-9,86));
        // 洞穴视角用洞穴中心；越界的选址高度夹到采集窗口。
        assertEquals(20,TerrainSurvey.probeY(true,20,-5,32,40,-9,86));
        assertEquals(-9,TerrainSurvey.probeY(false,32,-100,32,40,-9,86));
    }

    @Test void protectsForestCanopiesAndRootsAcrossValleys() {
        var forest=TerrainSurvey.surfaceWindow(-64,320,60,152,256);
        assertTrue(forest.bottom()<=60 && forest.bottom()+forest.height()>=152);
        var plains=TerrainSurvey.surfaceWindow(-64,320,64,91,256);
        assertEquals(96,plains.height());
        assertTrue(plains.bottom()+plains.height()>=91+4);
        assertEquals(256,TerrainSurvey.surfaceWindow(-64,320,-64,319,256).height());
        assertEquals(128,TerrainSurvey.surfaceWindow(-64,320,-64,319,512).height());
    }

    @Test void wildlifeIsBudgetedByRegion() {
        assertEquals(40,TerrainWildlife.budget(256,0));
        assertEquals(16,TerrainWildlife.budget(256,24));
        assertEquals(0,TerrainWildlife.budget(256,100));
        assertEquals(48,TerrainWildlife.budget(1024,0));
    }

    @Test void motionKeepsShadingVariantsOfWaterloggedBlocks() {
        TestRegistries.vanilla();
        var data=new StructureData(net.minecraft.resources.ResourceLocation.parse("test:water"),1,1,1);
        data.states.add(net.minecraft.world.level.block.Blocks.WATER.defaultBlockState());
        var motion=new StructureMotion();
        motion.shapes(new FluidView(data));
        motion.fluid("water",0,-1,1,2);
        motion.alias(0,1);
        motion.alias(0,1);
        var model=new JsonObject();
        motion.write(model,i->new JsonArray());
        var result=model.getAsJsonObject("motion");
        assertEquals(2,result.getAsJsonArray("shapes").size());
        assertEquals(-1,result.getAsJsonObject("fluids").getAsJsonObject("water").getAsJsonObject("levels").get("1").getAsInt());
    }
}
