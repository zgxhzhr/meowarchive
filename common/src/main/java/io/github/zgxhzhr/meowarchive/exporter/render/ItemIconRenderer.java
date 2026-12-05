package io.github.zgxhzhr.meowarchive.exporter.render;

import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.ByteBufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexSorting;
import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import io.github.zgxhzhr.meowarchive.exporter.config.ExporterConfig;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix4f;
import org.lwjgl.opengl.GL11;
import org.lwjgl.system.MemoryUtil;

import java.awt.image.BufferedImage;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 物品 / 方块物品图标：GUI 阶段离屏渲染，走原版物品栏管线。
 */
public final class ItemIconRenderer {
    private ItemIconRenderer() {
    }

    public static BufferedImage render(ItemStack stack, int size) {
        Minecraft mc = Minecraft.getInstance();
        if (stack.isEmpty()) {
            return null;
        }
        TextureTarget target = null;
        ByteBuffer buffer = null;
        OrderedBufferSource iconBuffers = null;
        boolean wasPanoramic = false;
        try {
            target = new TextureTarget(size, size, true, Minecraft.ON_OSX);
            target.setClearColor(0.0F, 0.0F, 0.0F, 0.0F);
            target.clear(Minecraft.ON_OSX);
            target.bindWrite(true);

            RenderSystem.clearColor(0.0F, 0.0F, 0.0F, 0.0F);
            RenderSystem.clear(GL11.GL_COLOR_BUFFER_BIT | GL11.GL_DEPTH_BUFFER_BIT, Minecraft.ON_OSX);
            RenderSystem.enableBlend();
            RenderSystem.defaultBlendFunc();
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
            RenderSystem.setProjectionMatrix(
                    new Matrix4f().setOrtho(0.0F, size, size, 0.0F, 1000.0F, 21000.0F),
                    VertexSorting.ORTHOGRAPHIC_Z);

            // 自定义缓冲源：先画不透明层（脑），再按相反顺序画半透明层（盐水、玻璃），
            // 保证玻璃最后盖在内容物上。原版 BufferSource 是“切换类型就立刻 flush”，
            // 玻璃总是第一个画，会把内容物按深度剔除。
            iconBuffers = new OrderedBufferSource();
            // 半透明模型（例如玻璃罐）的 RenderType 带 TRANSLUCENT_TARGET：Fabulous 图形下
            // 它会把输出切到 levelRenderer 的半透明缓冲，之后的绘制和 glReadPixels 就落到主屏幕上了。
            // 全景模式会让 useShaderTransparency() 恒为 false，从而让这些输出状态不切缓冲。
            wasPanoramic = mc.gameRenderer.isPanoramicMode();
            mc.gameRenderer.setPanoramicMode(true);
            GuiGraphics graphics = new GuiGraphics(mc, iconBuffers);
            PoseStack pose = graphics.pose();
            pose.pushPose();
            // 1.21.1 的 GUI modelview 已由 GameRenderer 平移 -11000，这里不能再加
            pose.translate(size / 2.0F, size / 2.0F, 0.0F);
            pose.scale(size / 16.0F, size / 16.0F, 1.0F);
            // 不走 GuiGraphics.renderItem：它按模型的 gui_light 决定打光，
            // 3D 方块在 GUI 里只有 0.4~0.5 的亮度，导出到透明背景上明显偏暗。
            // 统一改用平面打光（三面亮度接近），并给 3D 模型补一点亮度。
            Lighting.setupForFlatItems();
            pose.translate(0.0F, 0.0F, 150.0F);
            pose.scale(16.0F, -16.0F, 16.0F);
            // 带附魔光效的物品，光效偏移随游戏时间变化，静态图标里就是随机噪点；导出统一去掉光效
            ItemStack iconStack = stack.copy();
            iconStack.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, false);
            var model = mc.getItemRenderer().getModel(iconStack, mc.level, mc.player, 0);
            if (model.isGui3d()) {
                RenderSystem.setShaderColor(1.3F, 1.3F, 1.3F, 1.0F);
            }
            mc.getItemRenderer().render(iconStack, ItemDisplayContext.GUI, false, pose,
                    iconBuffers, 15728880,
                    OverlayTexture.NO_OVERLAY, model);
            graphics.flush();
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
            pose.popPose();

            buffer = MemoryUtil.memAlloc(size * size * 4);
            GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 1);
            GL11.glReadPixels(0, 0, size, size, GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, buffer);

            BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
            byte[] row = new byte[size * 4];
            boolean any = false;
            // 不同显卡 / 驱动 / 光影环境下 GUI 光照结果会有差异，允许在配置里统一提亮。
            float brightness = ExporterConfig.get().iconBrightness;
            for (int y = 0; y < size; y++) {
                int srcRow = (size - 1 - y) * size * 4;
                buffer.position(srcRow);
                buffer.get(row);
                for (int x = 0; x < size; x++) {
                    int r = row[x * 4] & 0xFF;
                    int g = row[x * 4 + 1] & 0xFF;
                    int b = row[x * 4 + 2] & 0xFF;
                    int a = row[x * 4 + 3] & 0xFF;
                    // 透明背景上按 SRC_ALPHA 混合得到的是预乘颜色（颜色已被 alpha 压暗），
                    // 直接写成 PNG 会发黑；这里还原成直通 alpha。
                    if (a > 0 && a < 255) {
                        r = Math.min(255, (r * 255 + a / 2) / a);
                        g = Math.min(255, (g * 255 + a / 2) / a);
                        b = Math.min(255, (b * 255 + a / 2) / a);
                    }
                    if (brightness != 1.0F && a > 0) {
                        r = Math.min(255, Math.round(r * brightness));
                        g = Math.min(255, Math.round(g * brightness));
                        b = Math.min(255, Math.round(b * brightness));
                    }
                    if (a > 8) {
                        any = true;
                    }
                    image.setRGB(x, y, (a << 24) | (r << 16) | (g << 8) | b);
                }
            }
            return any ? image : null;
        } catch (Throwable t) {
            ExporterLog.LOG.error("物品渲染异常: " + stack.getItem(), t);
            return null;
        } finally {
            if (buffer != null) {
                MemoryUtil.memFree(buffer);
            }
            Minecraft.getInstance().gameRenderer.setPanoramicMode(wasPanoramic);
            if (iconBuffers != null) {
                iconBuffers.endBatch();
                iconBuffers.close();
            }
            if (target != null) {
                target.unbindWrite();
                target.destroyBuffers();
            }
            Minecraft main = Minecraft.getInstance();
            main.getMainRenderTarget().bindWrite(true);
            RenderSystem.setProjectionMatrix(
                    new Matrix4f().setOrtho(0.0F,
                            main.getWindow().getGuiScaledWidth(),
                            main.getWindow().getGuiScaledHeight(),
                            0.0F, 1000.0F, 21000.0F),
                    VertexSorting.ORTHOGRAPHIC_Z);
            RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        }
    }

    /**
     * 把各 RenderType 的顶点先各自攒着，flush 时先画不透明层，再逆序画半透明层。
     * 容器类物品（玻璃罐）的玻璃通常最先提交，原版缓冲会立刻画掉它，
     * 进而把后画的脑子/盐水按深度剔除；这里的顺序能让内容物先落地、玻璃最后叠加。
     */
    private static final class OrderedBufferSource extends MultiBufferSource.BufferSource {
        private final Map<RenderType, BufferBuilder> builders = new LinkedHashMap<>();
        private final Map<RenderType, ByteBufferBuilder> allocators = new HashMap<>();

        private OrderedBufferSource() {
            super(new ByteBufferBuilder(1024), new LinkedHashMap<>());
        }

        @Override
        public VertexConsumer getBuffer(RenderType renderType) {
            ByteBufferBuilder allocator = allocators.computeIfAbsent(renderType,
                    type -> new ByteBufferBuilder(Math.max(512, type.bufferSize())));
            return builders.computeIfAbsent(renderType,
                    type -> new BufferBuilder(allocator, type.mode(), type.format()));
        }

        @Override
        public void endBatch() {
            List<RenderType> opaque = new ArrayList<>();
            List<RenderType> translucent = new ArrayList<>();
            for (RenderType type : builders.keySet()) {
                (type.sortOnUpload() ? translucent : opaque).add(type);
            }
            Collections.reverse(translucent);
            for (RenderType type : opaque) {
                draw(type);
            }
            for (RenderType type : translucent) {
                draw(type);
            }
            builders.clear();
        }

        private void draw(RenderType type) {
            BufferBuilder builder = builders.get(type);
            if (builder == null) {
                return;
            }
            MeshData mesh = builder.build();
            if (mesh == null) {
                return;
            }
            if (type.sortOnUpload()) {
                mesh.sortQuads(allocators.get(type), RenderSystem.getVertexSorting());
            }
            type.draw(mesh);
        }

        private void close() {
            for (ByteBufferBuilder allocator : allocators.values()) {
                allocator.close();
            }
            allocators.clear();
        }
    }
}
