package io.github.zgxhzhr.meowarchive.exporter.render;

import io.github.zgxhzhr.meowarchive.exporter.render.BlockEntityModelCapture.Quad;
import net.minecraft.client.model.CowModel;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.SlimeModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class LegacyEntityModelsTest {
    private static final ResourceLocation TEXTURE = new ResourceLocation("example", "textures/entity/custom.png");

    private static final class CustomModel extends EntityModel<Entity> {
        private final ModelPart pivot = new ModelPart(this);
        private final ModelPart[] children = {new ModelPart(this, 0, 0), new ModelPart(this, 0, 0)};

        CustomModel() {
            pivot.setPos(0, 24, 0);
            pivot.yRot = (float) Math.PI / 2;
            for (ModelPart child : children) {
                child.setPos(8, 0, 0);
                child.addBox(0, -4, 0, 4, 4, 4);
                pivot.addChild(child);
            }
            children[1].visible = false;
        }
    }

    private static List<Quad> mesh(EntityModel<?> model, float yaw, float scale) throws Exception {
        List<Quad> quads = new ArrayList<>();
        LegacyEntityModels.append(quads, model, TEXTURE, yaw, scale, new float[]{1, 1, 1});
        return quads;
    }

    @Test
    void usesCustomTextureAndAppliesParentAndBodyRotationOnce() throws Exception {
        CustomModel model = new CustomModel();
        List<Quad> quads = mesh(model, 90, 1);
        assertEquals(6, quads.size());
        for (Quad q : quads) {
            assertEquals(TEXTURE, q.texture);
            for (int i = 0; i < 12; i += 3) {
                assertTrue(q.xyz[i] >= -0.751F && q.xyz[i] <= -0.499F);
                assertTrue(q.xyz[i + 1] >= 0 && q.xyz[i + 1] <= 0.25F);
                assertTrue(Math.abs(q.xyz[i + 2]) <= 0.251F);
            }
        }
        model.pivot.visible = false;
        assertTrue(mesh(model, 0, 1).isEmpty());
    }

    @Test
    void discardsSupersededPartsAndKeepsScaleRelativeToFeet() throws Exception {
        CowModel<?> cow = new CowModel<>();
        cow.setupAnim(null, 0, 0, 0, 0, 0, 1 / 16F);
        assertEquals(54, mesh(cow, 0, 1).size());
        List<Quad> shell = mesh(new SlimeModel<>(0), 0, 4);
        assertEquals(6, shell.size());
        assertTrue(shell.stream().anyMatch(q -> q.xyz[1] == 0 && q.r < 0.8F));
        assertTrue(shell.stream().anyMatch(q -> q.xyz[1] == 2 && q.r == 1));
    }
}
