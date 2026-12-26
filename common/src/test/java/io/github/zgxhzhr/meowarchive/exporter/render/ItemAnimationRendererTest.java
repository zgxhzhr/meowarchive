package io.github.zgxhzhr.meowarchive.exporter.render;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ItemAnimationRendererTest {
    @Test
    void staticProbeReusesLastReadback() {
        final AtomicInteger ticks = new AtomicInteger();
        final BufferedImage[] frames = new BufferedImage[9];
        ItemAnimationRenderer.Probe result = ItemAnimationRenderer.sample(
                () -> frames[ticks.get()] = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB),
                ticks::incrementAndGet, new StringBuilder());
        assertEquals(8, ticks.get());
        assertSame(frames[8], result.still());
        assertNull(result.animation());
    }

    @Test
    void mergesRunsWithoutChangingDurationOrIncludingLoopBoundary() {
        final int[] colors = {1, 1, 2, 2, 2, 1};
        final AtomicInteger ticks = new AtomicInteger();
        ItemAnimationRenderer.Probe result = ItemAnimationRenderer.sample(() -> {
            BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
            image.setRGB(1, 1, colors[ticks.get()]);
            return image;
        }, ticks::incrementAndGet, new StringBuilder());
        assertNull(result.still());
        assertEquals(2, result.animation().frames.size());
        assertEquals(Arrays.asList(100, 150), result.animation().delaysMillis);
    }
}
