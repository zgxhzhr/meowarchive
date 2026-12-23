package io.github.zgxhzhr.meowarchive.exporter.scan;

import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.common.registry.ForgeRegistries;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 物品变体扩展：1.12.2 没有数据组件，很多模组把带 NBT 的“预设物品”写成物品类里的
 * 静态或实例字段（{@code ItemStack} 或 {@code Supplier<ItemStack>}），创造栏里只露出其中一个。
 * 这里反射扫一遍物品类的这些字段，把同物品、带不同 NBT 的栈都当作独立变体导出。
 */
public final class ItemVariants {
    private ItemVariants() {
    }

    /** 一个变体：栈本身 + 名称后缀（空串表示物品本体）。 */
    public static final class Variant {
        private final ItemStack stack;
        private final String label;

        public Variant(ItemStack stack, String label) {
            this.stack = stack;
            this.label = label == null ? "" : label;
        }

        public ItemStack stack() {
            return stack;
        }

        public String label() {
            return label;
        }
    }

    /**
     * 以 base 为起点，返回 base 本体 + 物品类里能找到的 NBT 预设变体。
     * 返回的第一个一定是 base 本体（label 为空），后面的 label 非空且互不重复。
     */
    public static List<Variant> expand(ItemStack base) {
        List<Variant> result = new ArrayList<>();
        if (base == null || base.isEmpty()) {
            return result;
        }
        result.add(new Variant(base, ""));
        Set<String> seen = new HashSet<>();
        seen.add(dedupeKey(base));
        Item item = base.getItem();
        for (Field field : candidateFields(item.getClass())) {
            try {
                field.setAccessible(true);
                Object value = Modifier.isStatic(field.getModifiers())
                        ? field.get(null) : field.get(item);
                ItemStack prototype = resolve(value);
                if (prototype == null || prototype.isEmpty()) {
                    continue;
                }
                if (prototype.getItem() != item) {
                    continue;
                }
                ItemStack copy = prototype.copy();
                String key = dedupeKey(copy);
                if (!seen.add(key)) {
                    continue;
                }
                result.add(new Variant(copy, labelOf(copy, field.getName())));
            } catch (Throwable ignored) {
                // 单个字段取不到值（如懒加载还没初始化）不影响其它变体
            }
        }
        return result;
    }

    /** 类 → 候选字段列表缓存：每个物品类只反射一次。 */
    private static final java.util.Map<Class<?>, List<Field>> CANDIDATE_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** 只收 ItemStack / Supplier 类型的字段，跳过基本类型和集合，避免无谓触碰。 */
    private static List<Field> candidateFields(Class<?> itemClass) {
        List<Field> cached = CANDIDATE_CACHE.get(itemClass);
        if (cached != null) {
            return cached;
        }
        List<Field> fields = new ArrayList<>();
        for (Class<?> type = itemClass; type != null && type != Object.class
                && type != Item.class; type = type.getSuperclass()) {
            if (type.getName().startsWith("net.minecraft.")) {
                break;
            }
            for (Field field : type.getDeclaredFields()) {
                if (Modifier.isTransient(field.getModifiers())) {
                    continue;
                }
                Class<?> fieldType = field.getType();
                if (ItemStack.class.isAssignableFrom(fieldType)
                        || Supplier.class.isAssignableFrom(fieldType)) {
                    fields.add(field);
                }
            }
        }
        CANDIDATE_CACHE.put(itemClass, fields);
        return fields;
    }

    private static ItemStack resolve(Object value) {
        if (value instanceof ItemStack) {
            return (ItemStack) value;
        }
        if (value instanceof Supplier) {
            Object got = ((Supplier<?>) value).get();
            return got instanceof ItemStack ? (ItemStack) got : null;
        }
        return null;
    }

    /** 变体标识：优先用字段名，其次看 NBT 里的常见键，最后退回 variant。 */
    private static String labelOf(ItemStack stack, String fallback) {
        String label = sanitize(fallback);
        NBTTagCompound tag = stack.getTagCompound();
        if (tag != null && label.isEmpty()) {
            if (tag.hasKey("Potion", 8)) {
                label = sanitize(tag.getString("Potion"));
            } else if (tag.hasKey("BlockEntityTag", 10)) {
                label = sanitize(tag.getCompoundTag("BlockEntityTag").getString("id"));
            }
        }
        return label.isEmpty() ? "variant" : label;
    }

    private static String sanitize(String raw) {
        if (raw == null) {
            return "";
        }
        String text = raw.toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder();
        for (char c : text.toCharArray()) {
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) {
                sb.append(c);
            } else if (c == '_' || c == '-') {
                sb.append('_');
            }
        }
        String cleaned = sb.toString().replaceAll("^_+|_+$", "");
        return cleaned.length() > 48 ? cleaned.substring(0, 48) : cleaned;
    }

    private static String dedupeKey(ItemStack stack) {
        ResourceLocation name = ForgeRegistries.ITEMS.getKey(stack.getItem());
        NBTTagCompound tag = stack.getTagCompound();
        return (name == null ? stack.getItem().getClass().getName() : name.toString())
                + '#' + stack.getMetadata() + '|' + (tag == null ? "" : tag.toString());
    }
}
