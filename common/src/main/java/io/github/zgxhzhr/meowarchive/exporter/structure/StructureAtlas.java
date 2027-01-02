package io.github.zgxhzhr.meowarchive.exporter.structure;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import javax.imageio.ImageIO;

/** 单次结构导出的纹理解析、动画登记和图集排布。 */
final class StructureAtlas {
    private static final int ATLAS_WIDTH = 1024;

    static final class Sprite {
        final BufferedImage image;
        final int w;
        final int h;
        /** 贴图里存在「半透明」像素（0 < alpha < 250），这类方块必须走半透明通道。 */
        final boolean semiTransparent;
        /**
         * 半透明像素占可见像素的比例足够高，才真的按混合通道画。
         *
         * <p>整机模型（神社这类）的贴图常常只有几百个抗锯齿边缘像素是半透明的，
         * 其余全是不透明；只要有一个半透明像素就整批丢进「不写深度」的混合通道，
         * 前后遮挡顺序全乱，会看到莫名其妙的黑洞和穿插。
         */
        final boolean blended;
        int x;
        int y;

        Sprite(BufferedImage image) {
            this.image = image;
            this.w = image.getWidth();
            this.h = image.getHeight();
            int[] counts = scanAlpha(image);
            this.semiTransparent = counts[0] > 0;
            this.blended = semiTransparent && counts[0] * 8 >= counts[1];
        }

        /** @return {半透明像素数, 可见像素数} */
        private static int[] scanAlpha(BufferedImage image) {
            int partial = 0;
            int visible = 0;
            for (int y = 0; y < image.getHeight(); y++) {
                for (int x = 0; x < image.getWidth(); x++) {
                    int alpha = (image.getRGB(x, y) >>> 24) & 0xFF;
                    if (alpha == 0) {
                        continue;
                    }
                    visible++;
                    if (alpha < 250) {
                        partial++;
                    }
                }
            }
            return new int[]{partial, visible};
        }
    }

    final StructureMotion motion = new StructureMotion();
    private final StructureSprites lookup = new StructureSprites();
    private final Map<TextureAtlasSprite, Integer> indices = new IdentityHashMap<>();
    private final Map<ResourceLocation, Integer> textures = new HashMap<>();
    final List<Sprite> sprites = new ArrayList<>();
    int failed;

    /** 直接塞一张已经画好的图（方块实体六面渲染的结果）。 */
    int add(BufferedImage image) {
        sprites.add(new Sprite(image));
        return sprites.size() - 1;
    }

    /**
     * 方块实体录到的贴图 + UV → 图集里的精灵序号，同时把 UV 改成该精灵内的 0~1。
     *
     * <p>箱子、床、旗帜、告示牌走动态图集（{@code textures/atlas/...}），
     * 资源包里没有拼好的整图，但录到的 UV 是图集坐标，可以按坐标反查精灵，
     * 再走和方块图集完全一样的「读源 PNG」路径。普通文件贴图的 UV 本来就是 0~1。
     */
    int resolve(ResourceLocation texture, float[] uv, List<TextureAtlasSprite> preferred) {
        if (!texture.getPath().startsWith("textures/atlas/")) {
            return indexOfTexture(texture);
        }
        TextureAtlasSprite sprite = lookup.find(texture, uv, preferred);
        if (sprite == null) {
            return -1;
        }
        int index = indexOf(sprite);
        remapLocal(sprite, uv);
        return index;
    }

    /** 图集坐标 → 精灵内 0~1；方块图集那条路用的是同一套换算。 */
    private static void remapLocal(TextureAtlasSprite sprite, float[] uv) {
        float du = sprite.getU1() - sprite.getU0();
        float dv = sprite.getV1() - sprite.getV0();
        if (du <= 1.0E-6F || dv <= 1.0E-6F) {
            return;
        }
        for (int i = 0; i < 4; i++) {
            uv[i * 2] = (uv[i * 2] - sprite.getU0()) / du;
            uv[i * 2 + 1] = (uv[i * 2 + 1] - sprite.getV0()) / dv;
        }
    }

    /**
     * 按贴图路径加一张图（非图集的普通文件贴图）。
     * 读不到时返回 -1，由调用方丢掉这批面片而不是铺洋红色。
     */
    int indexOfTexture(ResourceLocation texture) {
        Integer existing = textures.get(texture);
        if (existing != null) {
            return existing;
        }
        BufferedImage image = readEntityTexture(texture);
        int index = -1;
        if (image == null) {
            failed++;
            if (failed <= 8) {
                ExporterLog.LOG.warn("结构方块实体贴图读取失败：{}", texture);
            }
        } else {
            index = add(image);
        }
        textures.put(texture, index);
        return index;
    }

    /** 从资源包读取一张贴图并缓存；供标准立方体兜底和纯资源合成使用。 */
    int resourceTexture(ResourceLocation file, net.minecraft.server.packs.resources.ResourceManager resources) {
        Integer existing = textures.get(file);
        if (existing != null) {
            return existing;
        }
        int index = -1;
        try (net.minecraft.server.packs.resources.Resource resource = resources.getResource(file)) {
            BufferedImage image = ImageIO.read(resource.getInputStream());
            if (image != null) {
                net.minecraft.client.resources.metadata.animation.AnimationMetadataSection animation =
                        resource.getMetadata(net.minecraft.client.resources.metadata.animation.AnimationMetadataSection.SERIALIZER);
                if (animation != null) {
                    int frameWidth = animation.getFrameWidth();
                    int frameHeight = animation.getFrameHeight();
                    if (frameWidth <= 0) {
                        frameWidth = image.getWidth();
                    }
                    if (frameHeight <= 0) {
                        frameHeight = image.getHeight();
                    }
                    frameWidth = Math.min(frameWidth, image.getWidth());
                    frameHeight = Math.min(frameHeight, image.getHeight());
                    index = add(image.getSubimage(0, 0, frameWidth, frameHeight));
                    motion.add(index, image, animation, frameWidth, frameHeight, -1, 255);
                } else {
                    index = add(image);
                }
            }
        } catch (java.io.IOException | RuntimeException e) {
            ExporterLog.LOG.debug("标准方块资源不可用 {}", file, e);
        }
        textures.put(file, index);
        return index;
    }

    /** RenderType 里存的已经是 {@code textures/xxx.png}，少数模组只给裸路径，补齐后再读。 */
    private static BufferedImage readEntityTexture(ResourceLocation texture) {
        String normalized = texture.getPath();
        if (!normalized.startsWith("textures/")) {
            normalized = "textures/" + normalized;
        }
        if (!normalized.endsWith(".png")) {
            normalized += ".png";
        }
        BufferedImage image = readTexture(
                new ResourceLocation(texture.getNamespace(), normalized));
        if (image == null && !normalized.equals(texture.getPath())) {
            image = readTexture(texture);
        }
        return image != null ? image : readRegisteredTexture(texture);
    }

    /** 自定义模型包可能只向纹理管理器注册皮肤。只读已有纹理，避免主动加载并缓存缺失占位图。 */
    private static BufferedImage readRegisteredTexture(ResourceLocation key) {
        if (!Minecraft.getInstance().isSameThread()) return null;
        try {
            net.minecraft.client.renderer.texture.TextureManager manager = Minecraft.getInstance().getTextureManager();
            net.minecraft.client.renderer.texture.TextureObject texture = manager.getTexture(key);
            net.minecraft.client.renderer.texture.TextureObject missing = manager.getTexture(new ResourceLocation("minecraft", "missingno"));
            if (texture == null || texture == missing) return null;
            int id = texture.getId();
            if (!org.lwjgl.opengl.GL11.glIsTexture(id) || org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL21.GL_PIXEL_PACK_BUFFER_BINDING) != 0
                    || org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_PACK_ROW_LENGTH) != 0
                    || org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_PACK_SKIP_ROWS) != 0
                    || org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_PACK_SKIP_PIXELS) != 0
                    || org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_PACK_SWAP_BYTES) != 0) return null;
            int previous = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_TEXTURE_BINDING_2D);
            int alignment = org.lwjgl.opengl.GL11.glGetInteger(org.lwjgl.opengl.GL11.GL_PACK_ALIGNMENT);
            try {
                org.lwjgl.opengl.GL11.glBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, id);
                int w = org.lwjgl.opengl.GL11.glGetTexLevelParameteri(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, 0, org.lwjgl.opengl.GL11.GL_TEXTURE_WIDTH);
                int h = org.lwjgl.opengl.GL11.glGetTexLevelParameteri(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, 0, org.lwjgl.opengl.GL11.GL_TEXTURE_HEIGHT);
                if (w <= 0 || h <= 0 || w > 4096 || h > 4096 || (long) w * h > 4194304) return null;
                BufferedImage image = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
                int[] pixels = ((java.awt.image.DataBufferInt) image.getRaster().getDataBuffer()).getData();
                org.lwjgl.opengl.GL11.glPixelStorei(org.lwjgl.opengl.GL11.GL_PACK_ALIGNMENT, 4);
                // 使用模型本身的 UV，纹理数据不做屏幕截图的上下翻转。
                org.lwjgl.opengl.GL11.glGetTexImage(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, 0, org.lwjgl.opengl.GL12.GL_BGRA, org.lwjgl.opengl.GL12.GL_UNSIGNED_INT_8_8_8_8_REV, pixels);
                for (int pixel : pixels) {
                    if ((pixel >>> 24) != 0) return image;
                }
            } finally {
                org.lwjgl.opengl.GL11.glPixelStorei(org.lwjgl.opengl.GL11.GL_PACK_ALIGNMENT, alignment);
                org.lwjgl.opengl.GL11.glBindTexture(org.lwjgl.opengl.GL11.GL_TEXTURE_2D, previous);
            }
        } catch (RuntimeException | LinkageError e) {
            ExporterLog.LOG.debug("无法读取已注册的模型纹理 {}", key, e);
        }
        return null;
    }


    int indexOf(TextureAtlasSprite sprite) {
        Integer existing = indices.get(sprite);
        if (existing != null) {
            return existing;
        }
        BufferedImage image = toImage(sprite);
        if (image == null) {
            failed++;
            if (failed <= 8) {
                ExporterLog.LOG.warn("结构贴图读取失败：{}", spriteName(sprite));
            }
            image = placeholder();
        }
        motion.capture(sprites.size(), StructureSprites.textureFile(StructureSprites.atlasOf(sprite), sprite.getName()),
                image.getWidth(), image.getHeight(), -1, 255);
        indices.put(sprite, sprites.size());
        sprites.add(new Sprite(image));
        return sprites.size() - 1;
    }

    private static String spriteName(TextureAtlasSprite sprite) {
        try {
            return sprite.getName().toString();
        } catch (Throwable t) {
            return "<unknown>";
        }
    }

    private static BufferedImage placeholder() {
        BufferedImage image = new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setColor(new Color(0xFF00FF));
            g.fillRect(0, 0, 16, 16);
        } finally {
            g.dispose();
        }
        return image;
    }

    /** 优先读取客户端已处理的像素；不可用时再按资源包路径读取。 */
    private static BufferedImage toImage(TextureAtlasSprite sprite) {
        try {
            BufferedImage frame = StructureSprites.firstFrame(sprite);
            if (frame != null) {
                return frame;
            }
        } catch (RuntimeException | LinkageError e) {
            ExporterLog.LOG.debug("精灵像素不可读，转用资源包", e);
        }
        try {
            int w = sprite.getWidth();
            int h = sprite.getHeight();
            if (w <= 0 || h <= 0) {
                return null;
            }
            ResourceLocation name = sprite.getName();
            BufferedImage full = readTexture(StructureSprites.textureFile(StructureSprites.atlasOf(sprite), name));
            if (full == null) {
                // 少数资源包把贴图放在非标准位置，再按原路径直接找一次
                full = readTexture(new ResourceLocation(name.getNamespace(),
                        name.getPath() + ".png"));
            }
            if (full == null) {
                return null;
            }
            // 动画贴图在文件里是纵向排列的多帧，左上角那一格就是第一帧
            int cw = Math.min(w, full.getWidth());
            int ch = Math.min(h, full.getHeight());
            return full.getSubimage(0, 0, cw, ch);
        } catch (Throwable t) {
            ExporterLog.LOG.debug("贴图读取失败: {}", t.toString());
            return null;
        }
    }

    private static BufferedImage readTexture(ResourceLocation file) {
        try (net.minecraft.server.packs.resources.Resource resource =
                     Minecraft.getInstance().getResourceManager().getResource(file)) {
            return ImageIO.read(resource.getInputStream());
        } catch (Throwable t) {
            return null;
        }
    }

    /** 货架式排布：按高度降序塞进图集，宽高取到 2 的幂。 */
    BufferedImage pack() {
        if (sprites.isEmpty()) {
            return new BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB);
        }
        List<Sprite> sorted = new ArrayList<>(sprites);
        sorted.sort(Comparator.comparingInt((Sprite s) -> s.h).reversed());
        // 避免高清资源包中超过默认宽度的贴图被 Graphics2D 裁掉。
        int width = ATLAS_WIDTH;
        for (Sprite sprite : sorted) {
            while (width < sprite.w) width = Math.multiplyExact(width, 2);
        }
        int cursorX = 0;
        int cursorY = 0;
        int rowHeight = 0;
        for (Sprite sprite : sorted) {
            int w = Math.max(1, sprite.w);
            int h = Math.max(1, sprite.h);
            if (cursorX + w > width) {
                cursorX = 0;
                cursorY += rowHeight;
                rowHeight = 0;
            }
            sprite.x = cursorX;
            sprite.y = cursorY;
            cursorX += w;
            rowHeight = Math.max(rowHeight, h);
        }
        int totalHeight = cursorY + rowHeight;
        int atlasHeight = 16;
        while (atlasHeight < totalHeight) {
            atlasHeight = Math.multiplyExact(atlasHeight, 2);
        }
        BufferedImage atlas = new BufferedImage(width, atlasHeight, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = atlas.createGraphics();
        try {
            for (Sprite sprite : sorted) {
                g.drawImage(sprite.image, sprite.x, sprite.y, null);
            }
        } finally {
            g.dispose();
        }
        return atlas;
    }

    /**
     * 逐 quad 判断是否真的需要走半透明通道：只检查该面 UV 覆盖的区域。
     * 同一张实体贴图常同时包含不透明主体与半透明外层（史莱姆、恶魂等），
     * 按整张贴图判定会把不透明主体也丢进不写深度的混合通道，内外层互相穿插。
     */
    static boolean quadBlended(Sprite sprite, float[] uv) {
        if (sprite == null || sprite.image == null) {
            return false;
        }
        // quad.uv 是 sprite 内的局部 UV（0~1），不能直接当整张图集的 UV 去采样，否则会采到别的贴图
        float minU = Math.min(Math.min(uv[0], uv[2]), Math.min(uv[4], uv[6]));
        float maxU = Math.max(Math.max(uv[0], uv[2]), Math.max(uv[4], uv[6]));
        float minV = Math.min(Math.min(uv[1], uv[3]), Math.min(uv[5], uv[7]));
        float maxV = Math.max(Math.max(uv[1], uv[3]), Math.max(uv[5], uv[7]));
        int w = sprite.w;
        int h = sprite.h;
        int x0 = Math.max(0, Math.min(w - 1, (int) Math.floor(minU * w)));
        int x1 = Math.max(x0, Math.min(w - 1, (int) Math.ceil(maxU * w) - 1));
        int y0 = Math.max(0, Math.min(h - 1, (int) Math.floor(minV * h)));
        int y1 = Math.max(y0, Math.min(h - 1, (int) Math.ceil(maxV * h) - 1));
        int partial = 0;
        int visible = 0;
        for (int y = y0; y <= y1; y++) {
            for (int x = x0; x <= x1; x++) {
                int alpha = (sprite.image.getRGB(x, y) >>> 24) & 0xFF;
                if (alpha == 0) {
                    continue;
                }
                visible++;
                if (alpha < 250) {
                    partial++;
                }
            }
        }
        return partial > 0 && partial * 8 >= visible;
    }
}
