package io.github.zgxhzhr.meowarchive.exporter.structure;

/** Conservative match for a selected pool template's full identifier. */
final class DeferredMarker {
    private DeferredMarker() {}

    static boolean candidate(int cells, int nonAir, int entities, int pieces) {
        return cells == 1 && nonAir == 1 && entities == 0 && pieces == 1;
    }

    static boolean unitBox(int x, int y, int z) {
        return x == 1 && y == 1 && z == 1;
    }

    static boolean matches(String namespace, String path, String markerNamespace, String markerPath) {
        return namespace.equals(markerNamespace) && (markerPath.equals(path + "_marker")
                || markerPath.equals(path + "_trigger"));
    }
}
