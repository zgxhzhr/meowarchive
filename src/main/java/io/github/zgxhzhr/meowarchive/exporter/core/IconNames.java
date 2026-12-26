package io.github.zgxhzhr.meowarchive.exporter.core;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 所有种类共享一个 icons 目录，先为同一批次内的路径冲突分配独立文件名。 */
final class IconNames {
    private final Map<Target, String> conflicts = new IdentityHashMap<>();
    private final Set<String> reserved = new HashSet<>();

    IconNames(List<Target> batch) {
        Map<String, List<Target>> collisions = new HashMap<>();
        Map<String, Target> first = new HashMap<>();
        for (Target target : batch) {
            String key = key(target, flat(target));
            reserved.add(key);
            Target original = first.putIfAbsent(key, target);
            if (original != null) {
                collisions.computeIfAbsent(key, ignored -> new ArrayList<>(java.util.Collections.singletonList(original))).add(target);
            }
        }
        for (List<Target> group : collisions.values()) {
            // 兼容旧链接：基础物品优先沿用原名，按注册名排序，避免依赖扫描顺序。
            group.sort(Comparator.comparing((Target t) -> t.kind)
                    .thenComparing(t -> t.path().contains("/")).thenComparing(Target::path)
                    .thenComparing(Target::uid)
                    .thenComparingInt(t -> t.fluidColor));
            Target owner = group.get(0);
            conflicts.put(owner, flat(owner));
            for (int i = 1; i < group.size(); i++) {
                Target t = group.get(i);
                // 注册名不能包含 ~，因此额外名称不会占用其他条目的原名。
                String base = t.path().replace('/', '~').replace('\\', '~');
                if (t.stack != null && t.stack.getItemDamage() != 0) base += "~" + t.stack.getItemDamage();
                base += "~" + t.kind.key;
                if (t.kind == Target.Kind.FLUID) base += "~" + Integer.toHexString(t.fluidColor);
                String name = base;
                for (int n = 2; !reserved.add(key(t, name)); n++) name = base + "~" + n;
                conflicts.put(t, name);
            }
        }
    }

    String base(Target target) {
        return conflicts.getOrDefault(target, flat(target));
    }

    boolean ambiguous(Target target) {
        return conflicts.containsKey(target);
    }

    boolean canCleanStill(Target target) {
        return target.kind == Target.Kind.FLUID && !reserved.contains(key(target, base(target) + "_still"));
    }

    private static String flat(Target target) {
        String path = target.path().replace('/', '_').replace('\\', '_');
        return target.stack != null && target.stack.getItemDamage() != 0
                ? path + "_" + target.stack.getItemDamage() : path;
    }

    private static String key(Target target, String base) {
        return target.namespace() + ":" + base.toLowerCase(java.util.Locale.ROOT);
    }
}
