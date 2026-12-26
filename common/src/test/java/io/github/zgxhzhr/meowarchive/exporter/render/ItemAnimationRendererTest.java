package io.github.zgxhzhr.meowarchive.exporter.render;

import org.junit.jupiter.api.Test;

import java.awt.image.BufferedImage;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ItemAnimationRendererTest {
    @Test
    void staticProbeReusesLastReadback() {
        var ticks = new AtomicInteger();
        var frames = new BufferedImage[9];
        var result = ItemAnimationRenderer.sample(
                () -> frames[ticks.get()] = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB),
                ticks::incrementAndGet, new StringBuilder());
        assertEquals(8, ticks.get());
        assertSame(frames[8], result.still());
        assertNull(result.animation());
    }

    @Test
    void mergesRunsWithoutChangingDurationOrIncludingLoopBoundary() {
        int[] colors = {1, 1, 2, 2, 2, 1};
        var ticks = new AtomicInteger();
        var result = ItemAnimationRenderer.sample(() -> {
            var image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
            image.setRGB(1, 1, colors[ticks.get()]);
            return image;
        }, ticks::incrementAndGet, new StringBuilder());
        assertNull(result.still());
        assertEquals(2, result.animation().frames.size());
        assertEquals(List.of(100, 150), result.animation().delaysMillis);
    }
}
