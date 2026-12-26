package io.github.zgxhzhr.meowarchive.exporter.render;

import org.junit.jupiter.api.Test;
import java.awt.image.BufferedImage;
import java.util.Arrays;
import static org.junit.jupiter.api.Assertions.*;

class FluidFramesTest {
    private BufferedImage pixel(int argb) {
        BufferedImage image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, argb);
        return image;
    }

    @Test
    void interpolatesThroughLoopAndKeepsFrameTimes() {
        BufferedImage blue = pixel(0xff0000ff);
        AnimatedIconRenderer.AnimatedIcon clip = FluidFrames.assemble(
                Arrays.asList(blue, pixel(0x00ff0000)), Arrays.asList(1, 2));
        assertEquals(Arrays.asList(20, 30, 20, 30, 20, 30), clip.delaysMillis);
        assertEquals(0x990000ff, clip.frames.get(1).getRGB(0, 0));
        assertEquals(0xb30000ff, clip.frames.get(5).getRGB(0, 0));
        assertNull(FluidFrames.assemble(Arrays.asList(blue, blue), Arrays.asList(1, 2)));
    }

    @Test
    void mergesHoldsAndKeepsTotalDuration() {
        BufferedImage a = pixel(0xff000000);
        AnimatedIconRenderer.AnimatedIcon clip = FluidFrames.assemble(
                Arrays.asList(a, a, pixel(0xffffffff)), Arrays.asList(3, 1, 1));
        assertEquals(170, clip.delaysMillis.get(0).intValue());
        assertEquals(250, clip.delaysMillis.stream().mapToInt(Integer::intValue).sum());
    }

    @Test
    void encodedGifRetainsTimingAcrossLoop() throws Exception {
        AnimatedIconRenderer.AnimatedIcon clip = FluidFrames.assemble(
                Arrays.asList(pixel(0xff000000), pixel(0xffffffff)), Arrays.asList(1, 2));
        byte[] data = ImageUtil.gif(clip.frames, clip.delaysMillis);
        javax.imageio.ImageReader reader = javax.imageio.ImageIO.getImageReadersByFormatName("gif").next();
        try (javax.imageio.stream.ImageInputStream stream = javax.imageio.ImageIO.createImageInputStream(
                new java.io.ByteArrayInputStream(data))) {
            reader.setInput(stream);
            assertEquals(6, reader.getNumImages(true));
            int total = 0;
            for (int i = 0; i < 6; i++) {
                javax.imageio.metadata.IIOMetadataNode root = (javax.imageio.metadata.IIOMetadataNode)
                        reader.getImageMetadata(i).getAsTree("javax_imageio_gif_image_1.0");
                org.w3c.dom.Node control = root.getElementsByTagName("GraphicControlExtension").item(0);
                total += Integer.parseInt(control.getAttributes().getNamedItem("delayTime").getNodeValue());
            }
            assertEquals(15, total);
            assertNotEquals(reader.read(0).getRGB(0, 0), reader.read(1).getRGB(0, 0));
        } finally {
            reader.dispose();
        }
    }
}
