package io.github.zgxhzhr.meowarchive.exporter.scan;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.io.File;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.net.URI;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * 把「外观由 NBT 决定」的物品展开成多个 ItemStack。
 *
 * <p>1.20.1 还没有数据组件，同一注册 ID 的不同外观全靠 {@link ItemStack} 上的 NBT 区分
 * （例如法杖的杖端、带初始内容的工具、按 CustomModelData 换图标的通用物品）。
 * 这些 NBT 只能从模组自己声明的东西里取，所以逐个扫描物品所在模组 jar 里的静态
 * {@link ItemStack} 常量：物品相同、NBT 不同的就算一个变体，标签按 NBT 提取。
 *
 * <p>1.21.1 的对应实现走数据组件（{@code ItemVariants#expand}），这里保留同样的接口，
 * 只是把「组件值」换成「NBT」。
 */
public final class ItemVariants {
    /** 变体数量上限，防止某些模组的大量常量把导出量撑爆。 */
    private static final int MAX_VARIANTS = 256;
    /** 按模组 jar 缓存扫描结果。 */
    private static final Map<String, List<Candidate>> JAR_CACHE = new HashMap<>();
    /** 按物品缓存从 jar 结果里筛出的候选，避免同一 jar 内每个物品都重复过滤。 */
    private static final Map<Item, List<Candidate>> ITEM_CACHE = new HashMap<>();
    /** 只加载常量池里真的出现 ItemStack 字段描述符的类，减少首次打开选择器的卡顿。 */
    private static final byte[] ITEMSTACK_DESCRIPTOR =
            "Lnet/minecraft/world/item/ItemStack;".getBytes(StandardCharsets.UTF_8);

    public record Variant(ItemStack stack, String label) {
    }

    /** 一条 NBT 变体候选：所属物品 + 标签 + 该变体的 NBT 快照。 */
    private record Candidate(Item item, String label, CompoundTag tag) {
    }

    private ItemVariants() {
    }

    /**
     * @return 至少包含原始 stack 的列表；没有可展开的 NBT 变体时只返回原始 stack。
     */
    public static List<Variant> expand(ItemStack base, RegistryAccess access) {
        if (base.isEmpty()) {
            return List.of(new Variant(base.copy(), ""));
        }
        ItemStack prototype = base.copy();
        List<Candidate> candidates = candidates(base.getItem());
        if (candidates.isEmpty()) {
            return List.of(new Variant(prototype, ""));
        }
        // 同一个 NBT 只留一份：很多模组会把同一个示例常量再包一层供应器
        Map<String, Candidate> unique = new LinkedHashMap<>();
        for (Candidate candidate : candidates) {
            unique.putIfAbsent(candidate.tag().toString(), candidate);
        }
        if (unique.size() > MAX_VARIANTS) {
            return List.of(new Variant(prototype, ""));
        }
        List<Variant> out = new ArrayList<>();
        for (Candidate candidate : unique.values()) {
            ItemStack stack = prototype.copy();
            if (!candidate.tag().isEmpty()) {
                stack.setTag(candidate.tag().copy());
            }
            out.add(new Variant(stack, candidate.label()));
        }
        return out.isEmpty() ? List.of(new Variant(prototype, "")) : out;
    }

    /**
     * NBT 变体的标签：优先取能直接读懂的键（药水、CustomModelData），
     * 都没有时用声明它的字段名。标签只保留 ASCII 小写，供注册名后缀使用。
     */
    private static String labelOf(CompoundTag tag, String fallback) {
        if (tag != null) {
            if (tag.contains("Potion", 8)) {
                String potion = tag.getString("Potion");
                int colon = potion.indexOf(':');
                return sanitize(colon >= 0 ? potion.substring(colon + 1) : potion);
            }
            if (tag.contains("CustomModelData", 99)) {
                return "cmd" + tag.getInt("CustomModelData");
            }
        }
        return sanitize(fallback);
    }

    /** 注册名后缀只允许小写字母、数字与 _ - . 。 */
    private static String sanitize(String raw) {
        String text = raw == null ? "" : raw.toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder();
        for (char c : text.toCharArray()) {
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-' || c == '.') {
                sb.append(c);
            } else if (c == ' ' || c == '/') {
                sb.append('_');
            }
        }
        return sb.toString().replaceAll("^_+|_+$", "");
    }

    private static List<Candidate> candidates(Item item) {
        ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
        if ("minecraft".equals(id.getNamespace())) {
            return List.of();
        }
        URL location;
        try {
            location = item.getClass().getProtectionDomain().getCodeSource().getLocation();
        } catch (Throwable t) {
            ExporterLog.LOG.info("[变体] {} 取 codeSource 失败: {}", item.getClass().getName(), t.toString());
            return List.of();
        }
        if (location == null) {
            return List.of();
        }
        File file = jarFile(location);
        if (file == null) {
            return List.of();
        }
        List<Candidate> cached = ITEM_CACHE.get(item);
        if (cached != null) {
            return cached;
        }
        // 整个 jar 只扫一次并按物品归类，同一 jar 里其它物品直接复用结果
        ClassLoader loader = item.getClass().getClassLoader();
        List<Candidate> all = JAR_CACHE.computeIfAbsent(file.getPath(), key -> scanJar(file, loader));
        List<Candidate> mine = new ArrayList<>();
        for (Candidate candidate : all) {
            if (candidate.item() == item) {
                mine.add(candidate);
            }
        }
        ITEM_CACHE.put(item, mine);
        return mine;
    }

    /** 模组类可能跑在 jar:/union:/ 这类虚拟文件系统里，先剥出真实的 jar 路径。 */
    private static File jarFile(URL location) {
        String value = location.toString();
        try {
            if (value.startsWith("union:/")) {
                String path = value.substring("union:/".length());
                int bang = path.indexOf("!/");
                if (bang >= 0) {
                    path = path.substring(0, bang);
                }
                path = path.replaceAll("%23\\d+$", "");
                path = URLDecoder.decode(path, StandardCharsets.UTF_8);
                File file = new File(path);
                return file.isFile() ? file : null;
            }
            if (value.startsWith("jar:")) {
                String path = value.substring("jar:".length());
                int bang = path.indexOf("!/");
                if (bang >= 0) {
                    path = path.substring(0, bang);
                }
                File file = new File(URI.create(path));
                return file.isFile() ? file : null;
            }
            if ("file".equals(location.getProtocol())) {
                File file = new File(location.toURI());
                return file.isFile() ? file : null;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 扫 jar 里所有静态 ItemStack（含供应器）常量，按物品归类。 */
    private static List<Candidate> scanJar(File file, ClassLoader loader) {
        List<Candidate> out = new ArrayList<>();
        int skipped = 0;
        try (JarFile jar = new JarFile(file)) {
            for (JarEntry entry : java.util.Collections.list(jar.entries())) {
                String name = entry.getName();
                if (!name.endsWith(".class")) {
                    continue;
                }
                String className = name.substring(0, name.length() - 6).replace('/', '.');
                // 先看原始字节里有没有 ItemStack 描述符，绝大多数类直接跳过，不触发类加载
                byte[] raw;
                try (var in = jar.getInputStream(entry)) {
                    raw = in.readAllBytes();
                } catch (Throwable t) {
                    skipped++;
                    continue;
                }
                if (!containsBytes(raw, ITEMSTACK_DESCRIPTOR)) {
                    continue;
                }
                Class<?> clazz;
                try {
                    clazz = Class.forName(className, false, loader);
                } catch (Throwable t) {
                    skipped++;
                    continue;
                }
                Field[] fields;
                try {
                    // 解析字段类型可能触发可选依赖的类加载，失败时只跳过这个类
                    fields = clazz.getDeclaredFields();
                } catch (Throwable t) {
                    skipped++;
                    continue;
                }
                for (Field field : fields) {
                    try {
                        if (!Modifier.isStatic(field.getModifiers())) {
                            continue;
                        }
                        if (field.getType() != ItemStack.class
                                && !Supplier.class.isAssignableFrom(field.getType())) {
                            continue;
                        }
                        // 供应器的实际类型擦掉了，按泛型名过滤，避免去调用无关的模组初始化代码
                        if (field.getType() != ItemStack.class
                                && !field.getGenericType().getTypeName().contains("ItemStack")) {
                            continue;
                        }
                        field.trySetAccessible();
                        Object value = field.get(null);
                        if (value instanceof Supplier<?> supplier) {
                            value = supplier.get();
                        }
                        if (!(value instanceof ItemStack stack) || stack.isEmpty()) {
                            continue;
                        }
                        CompoundTag tag = stack.getTag();
                        CompoundTag copy = tag == null ? new CompoundTag() : tag.copy();
                        out.add(new Candidate(stack.getItem(),
                                labelOf(copy, field.getName()), copy));
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable t) {
            ExporterLog.LOG.info("[变体] NBT 变体扫描失败 {}: {}", file, t.toString());
        }
        ExporterLog.LOG.info("[变体] 扫描 {} 得到 {} 个 NBT 变体候选（跳过 {} 个类）", file, out.size(), skipped);
        return out;
    }

    private static boolean containsBytes(byte[] data, byte[] needle) {
        if (needle.length == 0 || data.length < needle.length) {
            return false;
        }
        outer:
        for (int i = 0; i <= data.length - needle.length; i++) {
            for (int j = 0; j < needle.length; j++) {
                if (data[i + j] != needle[j]) {
                    continue outer;
                }
            }
            return true;
        }
        return false;
    }
}
