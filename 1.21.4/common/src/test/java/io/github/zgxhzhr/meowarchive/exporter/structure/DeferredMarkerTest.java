package io.github.zgxhzhr.meowarchive.exporter.structure;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class DeferredMarkerTest {
    @Test
    void requiresOneCellOneBlockNoEntitiesAndOneUnitPiece() {
        assertTrue(DeferredMarker.candidate(1, 1, 0, 1));
        assertFalse(DeferredMarker.candidate(2, 1, 0, 1));
        assertFalse(DeferredMarker.candidate(1, 0, 0, 1));
        assertFalse(DeferredMarker.candidate(1, 1, 1, 1));
        assertFalse(DeferredMarker.candidate(1, 1, 0, 2));
        assertFalse(DeferredMarker.candidate(1, 1, 0, 0));
        assertTrue(DeferredMarker.unitBox(1, 1, 1));
        assertFalse(DeferredMarker.unitBox(2, 1, 1));
        assertFalse(DeferredMarker.unitBox(1, 2, 1));
        assertFalse(DeferredMarker.unitBox(1, 1, 2));
    }

    @Test
    void requiresExactNamespaceAndFullPath() {
        assertTrue(DeferredMarker.matches("test", "nested/house", "test", "nested/house_marker"));
        assertTrue(DeferredMarker.matches("test", "nested/house", "test", "nested/house_trigger"));
        assertFalse(DeferredMarker.matches("test", "nested/house", "other", "nested/house_marker"));
        assertFalse(DeferredMarker.matches("test", "nested/house", "test", "house_marker"));
        assertFalse(DeferredMarker.matches("test", "nested/house", "test", "nested/other_marker"));
        assertFalse(DeferredMarker.matches("test", "nested/house", "test", "nested/house"));
    }
}
