package io.github.zgxhzhr.meowarchive.exporter.recipe;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 「哪些物品算目标」的判定。产出侧口径：只要一条配方的某个产出命中，整条导出。
 *
 * <p>两种模式可同时给：命名空间集合（全量导出）与精确物品 id 集合（单物品模式）。
 * 两个都空时什么都不命中——宁可空跑，也不默默导全库。
 */
public final class RecipeFilter {
    private final Set<String> namespaces = new LinkedHashSet<>();
    private final Set<String> itemIds = new LinkedHashSet<>();

    public static RecipeFilter ofNamespaces(Collection<String> namespaces) {
        RecipeFilter filter = new RecipeFilter();
        if (namespaces != null) {
            namespaces.stream().filter(n -> n != null && !n.isBlank())
                    .forEach(filter.namespaces::add);
        }
        return filter;
    }

    public static RecipeFilter ofItems(Collection<String> itemIds) {
        RecipeFilter filter = new RecipeFilter();
        if (itemIds != null) {
            itemIds.stream().filter(n -> n != null && !n.isBlank())
                    .forEach(filter.itemIds::add);
        }
        return filter;
    }

    public RecipeFilter plusNamespace(String namespace) {
        if (namespace != null && !namespace.isBlank()) {
            namespaces.add(namespace);
        }
        return this;
    }

    public RecipeFilter plusItem(String itemId) {
        if (itemId != null && !itemId.isBlank()) {
            itemIds.add(itemId);
        }
        return this;
    }

    public Set<String> namespaces() {
        return Set.copyOf(namespaces);
    }

    public Set<String> itemIds() {
        return Set.copyOf(itemIds);
    }

    public boolean isEmpty() {
        return namespaces.isEmpty() && itemIds.isEmpty();
    }

    public boolean matches(String itemId) {
        if (itemId == null || itemId.isBlank()) {
            return false;
        }
        if (itemIds.contains(itemId)) {
            return true;
        }
        if (namespaces.isEmpty()) {
            return false;
        }
        int colon = itemId.indexOf(':');
        String namespace = colon < 0 ? "minecraft" : itemId.substring(0, colon);
        return namespaces.contains(namespace);
    }
}
