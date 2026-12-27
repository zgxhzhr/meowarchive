package io.github.zgxhzhr.meowarchive.exporter.structure;

import java.lang.reflect.Field;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 结构读取所需字段的反射兜底。
 *
 * <p>Fabric 走 Mixin 访问器；Forge 28.2.30 运行库没有 Mixin，只能反射。
 * Forge 开发环境（official 映射）成员名与官方名一致，生产环境则被重混淆为 SRG 编号，
 * 因此每个字段同时尝试官方名与本版 SRG 别名。所有别名均取自 1.14.4 的 SRG 映射。
 */
final class StructureReflection {
    private static final Map<String, String[]> ALIASES = new HashMap<String, String[]>();
    private static final Map<String, Field> CACHE = new ConcurrentHashMap<String, Field>();

    static {
        alias("palettes", "field_204769_a");
        alias("entityInfoList", "field_186271_b");
        alias("template", "field_186176_a");
        alias("templatePosition", "field_186178_c");
        alias("placeSettings", "field_186177_b");
        // 拼图池元素：模板兜底路径在 Forge 生产环境同样需要这两个字段。
        alias("location", "field_214861_a");
        alias("elements", "field_214867_a");
        // 图集映射表与精灵主帧：图集枚举、画的图集反查与动态贴图读取。
        alias("texturesByName", "field_94252_e");
        alias("mainImage", "field_195670_c");
    }

    private StructureReflection() {
    }

    private static void alias(String name, String srg) {
        ALIASES.put(name, new String[]{name, srg});
    }

    /**
     * 沿类继承链查找字段，先官方名后 SRG 别名。
     *
     * @return 可访问的字段；当前运行命名空间里都不存在时返回 null
     */
    static Field findField(Class<?> owner, String name) {
        String[] candidates = ALIASES.get(name);
        if (candidates == null) {
            candidates = new String[]{name};
        }
        for (Class<?> type = owner; type != null && type != Object.class; type = type.getSuperclass()) {
            for (String candidate : candidates) {
                try {
                    Field field = type.getDeclaredField(candidate);
                    try {
                        field.setAccessible(true);
                    } catch (Throwable ignored) {
                        // 公开字段无需强制开放访问。
                    }
                    return field;
                } catch (NoSuchFieldException missing) {
                    // 尝试下一个别名或父类。
                } catch (SecurityException denied) {
                    // 继续尝试其他候选。
                }
            }
        }
        return null;
    }

    /**
     * 读取实例字段；字段缺失或读取失败时返回 null，由调用方走回退。
     */
    static Object readField(Object target, String name) {
        if (target == null) {
            return null;
        }
        String key = target.getClass().getName() + "|" + name;
        Field field = CACHE.get(key);
        if (field == null) {
            field = findField(target.getClass(), name);
            if (field == null) {
                return null;
            }
            CACHE.put(key, field);
        }
        try {
            return field.get(target);
        } catch (Throwable failure) {
            return null;
        }
    }
}
