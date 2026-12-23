package io.github.zgxhzhr.meowarchive.exporter.scan;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.TypedDataComponent;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;

import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.lang.reflect.WildcardType;
import java.net.URI;
import java.net.URL;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * 把「外观由组件决定」的物品展开成多个 ItemStack。
 *
 * <p>很多模组的物品共用同一个注册 ID，靠组件区分外观（例如法杖的杖端/杖柄）。
 * 组件值可能是注册表对象，也可能是包含注册表对象的记录（record）。这里对这些维度求笛卡尔积。
 *
 * <p>有些物品的默认栈上根本没有这个组件（渲染器在缺省时自行回退），所以还要从物品所在
 * 模组 jar 的静态 {@code DataComponentType} 字段里发现候选组件，并用「物品类是否引用了
 * 该组件的值类型」过滤，避免把 A 物品的部件组件套到同模组的 B 物品上。
 */
public final class ItemVariants {
    /** 变体数量上限，防止某些模组的大注册表把导出量撑爆。 */
    private static final int MAX_VARIANTS = 256;
    /** 按模组 jar 缓存扫描到的组件候选。 */
    private static final Map<String, List<Candidate>> JAR_CACHE = new HashMap<>();
    /** 按物品类缓存与该物品相关的组件候选，避免每个物品都对整包候选做反射过滤。 */
    private static final Map<Class<?>, List<Candidate>> RELEVANT_CACHE = new HashMap<>();
    /** 只加载常量池里真的出现 DataComponentType 字段描述符的类，减少首次打开选择器的卡顿。 */
    private static final byte[] COMPONENT_DESCRIPTOR =
            ("L" + DataComponentType.class.getName().replace('.', '/') + ";")
                    .getBytes(StandardCharsets.UTF_8);

    public record Variant(ItemStack stack, String label) {
    }

    private record Candidate(DataComponentType<?> type, Class<?> valueClass) {
    }

    private record Dimension(DataComponentType<?> type, List<Object> values, List<String> labels,
                             java.util.function.BiFunction<Object, Object, Object> rebuild) {
    }

    private ItemVariants() {
    }

    /**
     * @return 至少包含原始 stack 的列表；没有可展开的组件时只返回原始 stack。
     */
    public static List<Variant> expand(ItemStack base, RegistryAccess access) {
        ItemStack prototype = base;
        if (access == null || base.isEmpty()) {
            return List.of(new Variant(prototype, ""));
        }
        prototype = base.copy();
        List<Dimension> dimensions = new ArrayList<>();
        Set<DataComponentType<?>> seen = new HashSet<>();
        List<String> relevantTypes = new ArrayList<>();
        List<String> failedTypes = new ArrayList<>();
        for (TypedDataComponent<?> entry : base.getComponents()) {
            Object value = entry.value();
            if (value != null && seen.add(entry.type())) {
                collect(entry.type(), value, access, dimensions);
            }
        }
        Item item = base.getItem();
        List<Candidate> candidates = relevantCandidates(item);
        for (Candidate candidate : candidates) {
            if (!seen.add(candidate.type)) {
                continue;
            }
            relevantTypes.add(candidate.valueClass.getSimpleName());
            Object template = synthesize(candidate.valueClass, access, 0);
            if (template == null) {
                failedTypes.add(candidate.valueClass.getSimpleName());
                continue;
            }
            // 只有真正能展开出维度的组件才补到原型上。物品类有时会顺带引用大量无关组件
            // （各种 Integer、BlockState 等），把它们塞进原型会让每个变体都带一堆垃圾组件。
            int before = dimensions.size();
            collect(candidate.type, template, access, dimensions);
            if (dimensions.size() > before) {
                setComponent(prototype, candidate.type, template);
            }
        }
        if (!candidates.isEmpty()) {
            ExporterLog.LOG.info("[组件] {}: 候选={} 相关={} 合成失败={} 维度={}",
                    BuiltInRegistries.ITEM.getKey(item), candidates.size(), relevantTypes, failedTypes,
                    dimensions.size());
        }
        if (dimensions.isEmpty()) {
            return List.of(new Variant(prototype, ""));
        }
        long product = 1L;
        for (Dimension dimension : dimensions) {
            product *= dimension.values.size();
            if (product > MAX_VARIANTS) {
                return List.of(new Variant(prototype, ""));
            }
        }
        List<Variant> out = new ArrayList<>();
        build(prototype, dimensions, 0, new ArrayList<>(), new ArrayList<>(), out);
        return out.isEmpty() ? List.of(new Variant(prototype, "")) : out;
    }

    private static void build(ItemStack base, List<Dimension> dimensions, int depth,
                              List<Object> chosen, List<String> labels, List<Variant> out) {
        if (depth == dimensions.size()) {
            ItemStack stack = base.copy();
            for (int i = 0; i < dimensions.size(); i++) {
                Dimension dimension = dimensions.get(i);
                // 同一组件的多个记录字段会各自形成一个维度；必须基于「上一个维度写好的值」
                // 继续改字段，否则后面的维度会用模板覆盖前面的选择（法杖会全变成同一个杖端）。
                Object current = getComponent(stack, dimension.type);
                setComponent(stack, dimension.type, dimension.rebuild.apply(current, chosen.get(i)));
            }
            out.add(new Variant(stack, String.join("_", labels)));
            return;
        }
        Dimension dimension = dimensions.get(depth);
        for (int i = 0; i < dimension.values.size(); i++) {
            chosen.add(dimension.values.get(i));
            labels.add(dimension.labels.get(i));
            build(base, dimensions, depth + 1, chosen, labels, out);
            chosen.remove(chosen.size() - 1);
            labels.remove(labels.size() - 1);
        }
    }

    private static void collect(DataComponentType<?> type, Object value, RegistryAccess access,
                                List<Dimension> dimensions) {
        HolderLookup.RegistryLookup<?> direct = registryOf(value.getClass(), access);
        if (direct != null) {
            Dimension dimension = dimension(type, direct, (current, alt) -> alt);
            if (dimension != null) {
                dimensions.add(dimension);
            }
            return;
        }
        if (!value.getClass().isRecord()) {
            return;
        }
        RecordComponent[] components = value.getClass().getRecordComponents();
        Object[] args = new Object[components.length];
        Class<?>[] types = new Class<?>[components.length];
        try {
            for (int i = 0; i < components.length; i++) {
                types[i] = components[i].getType();
                Method accessor = components[i].getAccessor();
                accessor.trySetAccessible();
                args[i] = accessor.invoke(value);
            }
        } catch (Throwable ignored) {
            return;
        }
        for (int i = 0; i < args.length; i++) {
            Object arg = args[i];
            if (arg == null) {
                continue;
            }
            HolderLookup.RegistryLookup<?> registry = registryOf(arg.getClass(), access);
            if (registry == null) {
                continue;
            }
            int slot = i;
            Object[] template = args.clone();
            Dimension dimension = dimension(type, registry, (current, alt) -> {
                Object[] copy = template.clone();
                if (current != null && current.getClass() == value.getClass()) {
                    // 从当前值读出其它字段，避免覆盖同组件其它维度已经选好的值。
                    try {
                        for (int j = 0; j < components.length; j++) {
                            Method accessor = components[j].getAccessor();
                            accessor.trySetAccessible();
                            copy[j] = accessor.invoke(current);
                        }
                    } catch (Throwable ignored) {
                    }
                }
                copy[slot] = alt;
                try {
                    Constructor<?> constructor = value.getClass().getDeclaredConstructor(types);
                    constructor.trySetAccessible();
                    return constructor.newInstance(copy);
                } catch (Throwable t) {
                    return value;
                }
            });
            if (dimension != null) {
                dimensions.add(dimension);
            }
        }
    }

    private static Dimension dimension(DataComponentType<?> type, HolderLookup.RegistryLookup<?> registry,
                                       java.util.function.BiFunction<Object, Object, Object> rebuild) {
        List<Object> values = new ArrayList<>();
        List<String> labels = new ArrayList<>();
        for (Object entry : registry.listElements().toList()) {
            Holder<?> holder = (Holder<?>) entry;
            ResourceKey<?> key = holder.unwrapKey().orElse(null);
            Object value = holder.value();
            if (key == null || value == null) {
                continue;
            }
            values.add(value);
            labels.add(key.location().getPath());
        }
        return values.size() > 1 ? new Dimension(type, values, labels, rebuild) : null;
    }

    /** 非记录类：优先用 of/ofEntries/create 这类单参数静态工厂，再退到构造器。 */
    private static Object synthesizeNonRecord(Class<?> cls, RegistryAccess access, int depth) {
        for (Method method : cls.getDeclaredMethods()) {
            if (!Modifier.isStatic(method.getModifiers()) || !Modifier.isPublic(method.getModifiers())
                    || method.getParameterCount() != 1) {
                continue;
            }
            String name = method.getName();
            if (!name.equals("of") && !name.equals("ofEntries") && !name.equals("create")
                    && !name.equals("from") && !name.equals("valueOf")) {
                continue;
            }
            Object arg = synthesize(method.getGenericParameterTypes()[0], access, depth + 1);
            if (arg == null) {
                continue;
            }
            try {
                method.trySetAccessible();
                Object value = method.invoke(null, arg);
                if (value != null) {
                    return value;
                }
            } catch (Throwable ignored) {
            }
        }
        Constructor<?>[] constructors = cls.getDeclaredConstructors();
        java.util.Arrays.sort(constructors, java.util.Comparator.comparingInt(Constructor::getParameterCount));
        for (Constructor<?> constructor : constructors) {
            Type[] parameters = constructor.getGenericParameterTypes();
            Object[] args = new Object[parameters.length];
            boolean ok = true;
            for (int i = 0; i < parameters.length; i++) {
                args[i] = synthesize(parameters[i], access, depth + 1);
                if (args[i] == null) {
                    ok = false;
                    break;
                }
            }
            if (!ok) {
                continue;
            }
            try {
                constructor.trySetAccessible();
                Object value = constructor.newInstance(args);
                if (value != null) {
                    return value;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    /** 用「注册表第一个条目 / 枚举第一个常量 / 空 Optional」拼一个代表性实例。 */
    private static Object synthesize(Type type, RegistryAccess access, int depth) {
        if (depth > 5) {
            return null;
        }
        if (type instanceof WildcardType wildcard) {
            Type[] bounds = wildcard.getUpperBounds();
            return bounds.length > 0 ? synthesize(bounds[0], access, depth + 1) : null;
        }
        if (type instanceof ParameterizedType parameterized) {
            Type[] args = parameterized.getActualTypeArguments();
            if (!(parameterized.getRawType() instanceof Class<?> raw)) {
                return null;
            }
            if (raw == Optional.class) {
                return Optional.empty();
            }
            if (raw == List.class || raw == Set.class || raw == Collection.class) {
                Object element = args.length == 1 ? synthesize(args[0], access, depth + 1) : null;
                return element == null ? List.of() : List.of(element);
            }
            if (raw == Holder.class) {
                Object value = args.length == 1 ? synthesize(args[0], access, depth + 1) : null;
                return value == null ? null : Holder.direct(value);
            }
            return synthesize(raw, access, depth + 1);
        }
        if (!(type instanceof Class<?> cls)) {
            return null;
        }
        if (cls == boolean.class || cls == Boolean.class) {
            return false;
        }
        if (cls == int.class || cls == Integer.class) {
            return 1;
        }
        if (cls == long.class || cls == Long.class) {
            return 1L;
        }
        if (cls == float.class || cls == Float.class) {
            return 1.0F;
        }
        if (cls == double.class || cls == Double.class) {
            return 1.0D;
        }
        if (cls == byte.class) {
            return (byte) 1;
        }
        if (cls == short.class) {
            return (short) 1;
        }
        if (cls == char.class) {
            return (char) 1;
        }
        if (cls == String.class) {
            return "";
        }
        if (cls.isEnum()) {
            Object[] constants = cls.getEnumConstants();
            return constants != null && constants.length > 0 ? constants[0] : null;
        }
        HolderLookup.RegistryLookup<?> registry = registryOf(cls, access);
        if (registry != null) {
            for (Object entry : registry.listElements().toList()) {
                return ((Holder<?>) entry).value();
            }
            return null;
        }
        if (!cls.isRecord()) {
            return synthesizeNonRecord(cls, access, depth);
        }
        RecordComponent[] components = cls.getRecordComponents();
        Object[] args = new Object[components.length];
        Class<?>[] types = new Class<?>[components.length];
        for (int i = 0; i < components.length; i++) {
            types[i] = components[i].getType();
            args[i] = synthesize(components[i].getGenericType(), access, depth + 1);
            if (args[i] == null) {
                return null;
            }
        }
        try {
            Constructor<?> constructor = cls.getDeclaredConstructor(types);
            constructor.trySetAccessible();
            return constructor.newInstance(args);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** 物品类（含父类）的字段/方法签名或字节码里是否出现过这个值类型。 */
    private static boolean referencesType(Class<?> owner, Class<?> target) {
        String internalName = target.getName().replace('.', '/');
        for (Class<?> type = owner; type != null && type != Object.class; type = type.getSuperclass()) {
            try {
                for (Field field : type.getDeclaredFields()) {
                    if (field.getType() == target) {
                        return true;
                    }
                }
                for (Method method : type.getDeclaredMethods()) {
                    if (method.getReturnType() == target) {
                        return true;
                    }
                    for (Class<?> parameter : method.getParameterTypes()) {
                        if (parameter == target) {
                            return true;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            if (bytecodeReferences(type, internalName)) {
                return true;
            }
        }
        return false;
    }

    /** 只在方法体里用到的类型（局部变量、强转）不会出现在签名里，直接查类文件的常量池字符串。 */
    private static boolean bytecodeReferences(Class<?> owner, String internalName) {
        String resource = "/" + owner.getName().replace('.', '/') + ".class";
        try (java.io.InputStream in = owner.getResourceAsStream(resource)) {
            if (in == null) {
                return false;
            }
            byte[] bytes = in.readAllBytes();
            byte[] needle = internalName.getBytes(StandardCharsets.UTF_8);
            outer:
            for (int i = 0; i <= bytes.length - needle.length; i++) {
                for (int j = 0; j < needle.length; j++) {
                    if (bytes[i + j] != needle[j]) {
                        continue outer;
                    }
                }
                return true;
            }
        } catch (Throwable ignored) {
        }
        return false;
    }

    private static List<Candidate> relevantCandidates(Item item) {
        Class<?> cls = item.getClass();
        List<Candidate> cached = RELEVANT_CACHE.get(cls);
        if (cached != null) {
            return cached;
        }
        List<Candidate> all = candidates(item);
        List<Candidate> filtered = new ArrayList<>();
        for (Candidate candidate : all) {
            if (referencesType(cls, candidate.valueClass)) {
                filtered.add(candidate);
            }
        }
        RELEVANT_CACHE.put(cls, filtered);
        return filtered;
    }

    private static List<Candidate> candidates(Item item) {
        if ("minecraft".equals(BuiltInRegistries.ITEM.getKey(item).getNamespace())) {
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
            ExporterLog.LOG.info("[变体] {} 无 codeSource", item.getClass().getName());
            return List.of();
        }
        File file = jarFile(location);
        if (file == null) {
            ExporterLog.LOG.info("[变体] {} 无法定位 jar: {}", item.getClass().getName(), location);
            return List.of();
        }
        String path = file.getPath();
        return JAR_CACHE.computeIfAbsent(path, key -> scanJar(item.getClass(), file));
    }

    /**
     * NeoForge 的模组类在 union:/…jar%23N!/ 这类虚拟文件系统里，不能直接 new File(URI)。
     * 从 union:/jar: 前缀里剥出真实的 jar 路径。
     */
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

    private static List<Candidate> scanJar(Class<?> modClass, File file) {
        List<Candidate> out = new ArrayList<>();
        int skipped = 0;
        try (JarFile jar = new JarFile(file)) {
            ClassLoader loader = modClass.getClassLoader();
            for (JarEntry entry : java.util.Collections.list(jar.entries())) {
                String name = entry.getName();
                if (!name.endsWith(".class")) {
                    continue;
                }
                String className = name.substring(0, name.length() - 6).replace('/', '.');
                // 先看原始字节里有没有 DataComponentType 描述符，绝大多数类直接跳过，不触发类加载
                byte[] raw;
                try (var in = jar.getInputStream(entry)) {
                    raw = in.readAllBytes();
                } catch (Throwable t) {
                    skipped++;
                    continue;
                }
                if (!containsBytes(raw, COMPONENT_DESCRIPTOR)) {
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
                    // 解析字段类型可能触发可选依赖（如 Iris）的类加载，失败时只跳过这个类。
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
                        Class<?> valueClass = componentValueClass(field.getGenericType());
                        if (valueClass == null) {
                            continue;
                        }
                        field.trySetAccessible();
                        Object value = field.get(null);
                        if (value instanceof Supplier<?> supplier) {
                            value = supplier.get();
                        }
                        if (value instanceof DataComponentType<?> type) {
                            out.add(new Candidate(type, valueClass));
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable t) {
            ExporterLog.LOG.info("[变体] 组件候选扫描失败 {}: {}", file, t.toString());
        }
        ExporterLog.LOG.info("[变体] 扫描 {} 得到 {} 个组件候选（跳过 {} 个类）", file, out.size(), skipped);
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

    /** 从字段泛型里找 DataComponentType&lt;T&gt; 的 T。 */
    private static Class<?> componentValueClass(Type type) {
        if (!(type instanceof ParameterizedType parameterized)) {
            return null;
        }
        if (parameterized.getRawType() == DataComponentType.class
                && parameterized.getActualTypeArguments().length == 1
                && parameterized.getActualTypeArguments()[0] instanceof Class<?> value) {
            return value;
        }
        for (Type argument : parameterized.getActualTypeArguments()) {
            Class<?> value = componentValueClass(argument);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static HolderLookup.RegistryLookup<?> registryOf(Class<?> valueClass, RegistryAccess access) {
        try {
            Field field = valueClass.getDeclaredField("REGISTRY_KEY");
            field.trySetAccessible();
            Object key = field.get(null);
            if (key instanceof ResourceKey<?> resourceKey) {
                Optional<Registry> registry = access.registry((ResourceKey) resourceKey);
                if (registry.isPresent()) {
                    return registry.get().asLookup();
                }
                // 模组自定义的静态注册表（法杖杖端/杖芯、法术等）不在 RegistryAccess 里，
                // 只查根注册表兜底，否则这类记录型组件无法展开成变体。
                Registry<?> root = BuiltInRegistries.REGISTRY.get(resourceKey.location());
                return root == null ? null : root.asLookup();
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static void setComponent(ItemStack stack, DataComponentType<?> type, Object value) {
        stack.set((DataComponentType<Object>) type, value);
    }

    @SuppressWarnings("unchecked")
    private static Object getComponent(ItemStack stack, DataComponentType<?> type) {
        return stack.get((DataComponentType<Object>) type);
    }
}
