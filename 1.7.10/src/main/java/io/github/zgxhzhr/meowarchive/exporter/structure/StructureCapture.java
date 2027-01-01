package io.github.zgxhzhr.meowarchive.exporter.structure;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.block.Block;
import net.minecraft.block.BlockDoublePlant;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.entity.EntityList;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagIntArray;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.World;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * 结构采集：读取资源包/模组内的 .nbt 结构模板，或从已加载的世界里抓取一块区域。
 * 1.7.10 没有数据包世界生成结构，也没有拼图结构；模板只认识「调色板 + blocks」与
 * 旧的「Blocks/Data」两种主流 NBT 格式，解析不到的方块退化为空气。
 */
public final class StructureCapture {
    private static final int MAX_TEMPLATE_SIZE = 256;

    private StructureCapture() {
    }

    /** 列出命名空间下全部结构模板 id（形如 minecraft:foo/bar，按名称排序）。 */
    public static List<String> listTemplates(String namespace) {
        Set<String> ids = new LinkedHashSet<>();
        for (ClasspathEntry entry : classpathEntries()) {
            try {
                if (entry.directory != null) {
                    File root = new File(entry.directory, "assets/" + namespace + "/structures");
                    if (root.isDirectory()) {
                        collectDir(root, namespace, root, ids);
                    }
                } else if (entry.jarFile != null) {
                    JarFile jar = new JarFile(entry.jarFile);
                    try {
                        String prefix = "assets/" + namespace + "/structures/";
                        Enumeration<JarEntry> e = jar.entries();
                        while (e.hasMoreElements()) {
                            JarEntry je = e.nextElement();
                            String name = je.getName();
                            if (!je.isDirectory() && name.startsWith(prefix)
                                    && name.endsWith(".nbt")) {
                                addTemplateId(ids, namespace,
                                        name.substring(prefix.length(), name.length() - 4));
                            }
                        }
                    } finally {
                        jar.close();
                    }
                }
            } catch (Throwable ignored) {
                // 单个 classpath 条目坏了不影响其余
            }
        }
        List<String> sorted = new ArrayList<>(ids);
        Collections.sort(sorted);
        return sorted;
    }

    private static void collectDir(File dir, String namespace, File root, Set<String> ids) {
        File[] files = dir.listFiles();
        if (files == null) {
            return;
        }
        for (File f : files) {
            if (f.isDirectory()) {
                collectDir(f, namespace, root, ids);
            } else if (f.getName().endsWith(".nbt")) {
                String rel = f.getAbsolutePath().substring(root.getAbsolutePath().length() + 1)
                        .replace(File.separatorChar, '/');
                addTemplateId(ids, namespace, rel.substring(0, rel.length() - 4));
            }
        }
    }

    private static void addTemplateId(Set<String> ids, String namespace, String path) {
        if (path.isEmpty()) {
            return;
        }
        String ns = namespace;
        int slash = path.indexOf('/');
        if (slash > 0 && !namespace.equals(path.substring(0, slash))) {
            // 兼容模组把命名空间写在子目录里的情况：保留原路径
            ids.add(namespace + ":" + path);
            return;
        }
        ids.add(ns + ":" + path);
    }

    private static final class ClasspathEntry {
        File directory;
        File jarFile;
    }

    private static List<ClasspathEntry> classpathEntries() {
        Map<String, ClasspathEntry> seen = new LinkedHashMap<>();
        List<URL> urls = new ArrayList<>();
        ClassLoader cl = StructureCapture.class.getClassLoader();
        while (cl != null) {
            if (cl instanceof URLClassLoader) {
                Collections.addAll(urls, ((URLClassLoader) cl).getURLs());
            } else {
                try {
                    Object result = cl.getClass().getMethod("getURLs").invoke(cl);
                    if (result instanceof URL[]) {
                        Collections.addAll(urls, (URL[]) result);
                    }
                } catch (Throwable ignored) {
                    // 非 URLClassLoader 且没有 getURLs，跳过
                }
            }
            cl = cl.getParent();
        }
        try {
            String cp = System.getProperty("java.class.path", "");
            for (String part : cp.split(File.pathSeparator)) {
                if (!part.isEmpty()) {
                    urls.add(new File(part).toURI().toURL());
                }
            }
        } catch (Throwable ignored) {
            // 忽略
        }
        for (URL url : urls) {
            try {
                File file = new File(url.toURI());
                if (seen.containsKey(file.getAbsolutePath())) {
                    continue;
                }
                ClasspathEntry entry = new ClasspathEntry();
                if (file.isDirectory()) {
                    entry.directory = file;
                } else if (file.getName().endsWith(".jar") && file.isFile()) {
                    entry.jarFile = file;
                } else {
                    continue;
                }
                seen.put(file.getAbsolutePath(), entry);
            } catch (Throwable ignored) {
                // 忽略非文件 URL
            }
        }
        return new ArrayList<>(seen.values());
    }

    /** 读取一个结构模板并转成快照。找不到或解析失败返回 null。 */
    public static StructureData captureTemplate(String id) {
        int colon = id.indexOf(':');
        String namespace = colon > 0 ? id.substring(0, colon) : "minecraft";
        String path = colon > 0 ? id.substring(colon + 1) : id;
        byte[] bytes = readTemplateBytes(namespace, path);
        if (bytes == null) {
            return null;
        }
        try {
            NBTTagCompound root = CompressedStreamTools.readCompressed(new ByteArrayInputStream(bytes));
            StructureData data = readTemplate(new ResourceLocation(namespace, path), root);
            if (data != null) resolvePlantTops(data);
            return data;
        } catch (Throwable t) {
            ExporterLog.LOG.warn("读取结构模板失败 {}：{}", id, t.toString());
            return null;
        }
    }

    private static byte[] readTemplateBytes(String namespace, String path) {
        String resource = "assets/" + namespace + "/structures/" + path + ".nbt";
        ClassLoader cl = StructureCapture.class.getClassLoader();
        try {
            Enumeration<URL> urls = cl.getResources(resource);
            while (urls.hasMoreElements()) {
                InputStream in = urls.nextElement().openStream();
                try {
                    byte[] data = readAll(in);
                    if (data != null && data.length > 0) {
                        return data;
                    }
                } finally {
                    in.close();
                }
            }
        } catch (Throwable ignored) {
            // 回退到直接翻 classpath
        }
        for (ClasspathEntry entry : classpathEntries()) {
            try {
                if (entry.directory != null) {
                    File f = new File(entry.directory, resource);
                    if (f.isFile()) {
                        return readAll(new java.io.FileInputStream(f));
                    }
                } else if (entry.jarFile != null) {
                    JarFile jar = new JarFile(entry.jarFile);
                    try {
                        JarEntry je = jar.getJarEntry(resource);
                        if (je != null) {
                            InputStream in = jar.getInputStream(je);
                            try {
                                return readAll(in);
                            } finally {
                                in.close();
                            }
                        }
                    } finally {
                        jar.close();
                    }
                }
            } catch (Throwable ignored) {
                // 继续下一个条目
            }
        }
        return null;
    }

    private static byte[] readAll(InputStream in) throws IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        return out.toByteArray();
    }

    // 模板中的格子不一定按高度排序，读完再关联上下半截。
    private static void resolvePlantTops(StructureData data) {
        int layer = data.sizeX * data.sizeZ;
        for (int i : data.nonAirCells()) {
            if (i < layer) continue;
            int upper = data.cell(i), lower = data.cell(i - layer);
            if (upper < 0 || lower < 0) continue;
            StructureData.StateRef top = data.states.get(upper);
            if (!(top.block instanceof BlockDoublePlant) || (top.meta & 8) == 0) continue;
            StructureData.StateRef bottom = data.states.get(lower);
            if (bottom.block == top.block && (bottom.meta & 8) == 0) {
                data.setCell(i, data.stateId(new StructureData.StateRef(top.block, top.meta, bottom.meta)));
            }
        }
    }

    private static StructureData readTemplate(ResourceLocation id, NBTTagCompound root) {
        // 1.7.10 的 NBT 库读不了嵌套的 palettes 列表，只支持单个 palette
        NBTTagList paletteList = root.getTagList("palette", 10);
        if (paletteList.tagCount() > 0 && root.hasKey("blocks", 9)) {
            return readPaletteTemplate(id, root, paletteList);
        }
        if (root.hasKey("Blocks", 7) && root.hasKey("Width") && root.hasKey("Height")
                && root.hasKey("Length")) {
            return readLegacyTemplate(id, root);
        }
        return null;
    }

    private static StructureData readPaletteTemplate(ResourceLocation id, NBTTagCompound root,
                                                     NBTTagList paletteList) {
        List<StructureData.StateRef> palette = new ArrayList<>();
        String[] paletteMissing = new String[paletteList.tagCount()];
        for (int i = 0; i < paletteList.tagCount(); i++) {
            NBTTagCompound entry = paletteList.getCompoundTagAt(i);
            palette.add(resolveState(entry));
            // 单 palette 模板：调色板注册名不存在就是解码时被丢成空气的候选。
            String name = entry.hasKey("Name") ? entry.getString("Name") : null;
            if (name != null && !name.isEmpty() && resolveBlock(name) == null) {
                NBTTagCompound props = entry.hasKey("Properties", 10)
                        ? entry.getCompoundTag("Properties") : null;
                paletteMissing[i] = MissingTemplateBlocks.describe(name, props);
            }
        }
        int sx = 1;
        int sy = 1;
        int sz = 1;
        List<Integer> posList = new ArrayList<>();
        List<Integer> stateList = new ArrayList<>();
        List<NBTTagCompound> nbtList = new ArrayList<>();
        NBTTagList blocks = root.getTagList("blocks", 10);
        int maxX = 0;
        int maxY = 0;
        int maxZ = 0;
        for (int i = 0; i < blocks.tagCount(); i++) {
            NBTTagCompound block = blocks.getCompoundTagAt(i);
            int[] pos = readIntArray(block, "pos");
            if (pos == null || pos.length < 3) {
                continue;
            }
            maxX = Math.max(maxX, pos[0] + 1);
            maxY = Math.max(maxY, pos[1] + 1);
            maxZ = Math.max(maxZ, pos[2] + 1);
            posList.add(pos[0]);
            posList.add(pos[1]);
            posList.add(pos[2]);
            stateList.add(block.hasKey("state") ? block.getInteger("state") : 0);
            nbtList.add(block.hasKey("nbt", 10) ? block.getCompoundTag("nbt") : null);
        }
        int[] rawSize = readIntArray(root, "size");
        if (rawSize != null && rawSize.length >= 3 && rawSize[0] > 0 && rawSize[1] > 0 && rawSize[2] > 0) {
            sx = Math.min(rawSize[0], MAX_TEMPLATE_SIZE);
            sy = Math.min(rawSize[1], MAX_TEMPLATE_SIZE);
            sz = Math.min(rawSize[2], MAX_TEMPLATE_SIZE);
        } else {
            sx = Math.max(1, Math.min(maxX, MAX_TEMPLATE_SIZE));
            sy = Math.max(1, Math.min(maxY, MAX_TEMPLATE_SIZE));
            sz = Math.max(1, Math.min(maxZ, MAX_TEMPLATE_SIZE));
        }
        StructureData data = new StructureData(id, sx, sy, sz);
        for (int i = 0; i < stateList.size(); i++) {
            int x = posList.get(i * 3);
            int y = posList.get(i * 3 + 1);
            int z = posList.get(i * 3 + 2);
            if (x < 0 || y < 0 || z < 0 || x >= sx || y >= sy || z >= sz) {
                continue;
            }
            int stateIndex = stateList.get(i);
            if (stateIndex < 0 || stateIndex >= palette.size()) {
                continue;
            }
            StructureData.StateRef state = palette.get(stateIndex);
            if (state == null) {
                continue;
            }
            data.set(x, y, z, state);
            NBTTagCompound nbt = nbtList.get(i);
            if (nbt != null && !nbt.hasNoTags()) {
                data.blockEntities.put(data.index(x, y, z), nbt);
            }
        }
        data.meta = new com.google.gson.JsonObject();
        data.meta.addProperty("kind", "template");
        data.meta.addProperty("format", "structure-nbt");
        data.templateSource = templateSource(id);
        MissingTemplateBlocks.collect(data, blocks, paletteMissing, rawSize);
        return data;
    }

    /** 旧版「Blocks / Data / AddBlocks」字节数组格式（1.7.10 时代常见）。 */
    private static StructureData readLegacyTemplate(ResourceLocation id, NBTTagCompound root) {
        int sx = Math.min(Math.max(1, root.getInteger("Width")), MAX_TEMPLATE_SIZE);
        int sy = Math.min(Math.max(1, root.getInteger("Height")), MAX_TEMPLATE_SIZE);
        int sz = Math.min(Math.max(1, root.getInteger("Length")), MAX_TEMPLATE_SIZE);
        byte[] blocks = root.getByteArray("Blocks");
        byte[] data = root.hasKey("Data", 7) ? root.getByteArray("Data") : null;
        byte[] add = root.hasKey("AddBlocks", 7) ? root.getByteArray("AddBlocks") : null;
        if (blocks == null) {
            return null;
        }
        StructureData out = new StructureData(id, sx, sy, sz);
        int i = 0;
        for (int y = 0; y < sy; y++) {
            for (int z = 0; z < sz; z++) {
                for (int x = 0; x < sx; x++) {
                    if (i >= blocks.length) {
                        break;
                    }
                    int blockId = blocks[i] & 0xFF;
                    if (add != null && i / 2 < add.length) {
                        int extra = (i % 2 == 0) ? (add[i / 2] & 0x0F) : ((add[i / 2] >>> 4) & 0x0F);
                        blockId |= extra << 8;
                    }
                    int meta = data != null && i < data.length ? (data[i] & 0xFF) : 0;
                    Object obj = Block.blockRegistry.getObjectById(blockId);
                    if (obj instanceof Block) {
                        out.set(x, y, z, (Block) obj, meta);
                    }
                    i++;
                }
            }
        }
        com.google.gson.JsonObject metaJson = new com.google.gson.JsonObject();
        metaJson.addProperty("kind", "template");
        metaJson.addProperty("format", "legacy-schematic");
        out.meta = metaJson;
        out.templateSource = templateSource(id);
        return out;
    }

    private static com.google.gson.JsonObject templateSource(ResourceLocation id) {
        com.google.gson.JsonObject source = new com.google.gson.JsonObject();
        source.addProperty("mode", "template");
        source.addProperty("templates", 1);
        source.addProperty("template", id.toString());
        return source;
    }

    private static StructureData.StateRef resolveState(NBTTagCompound entry) {
        if (entry == null || !entry.hasKey("Name")) {
            return null;
        }
        String name = entry.getString("Name");
        Block block = resolveBlock(name);
        if (block == null) {
            return null;
        }
        int meta = 0;
        NBTTagCompound props = entry.hasKey("Properties", 10)
                ? entry.getCompoundTag("Properties") : null;
        if (props != null && props.hasKey("meta")) {
            try {
                meta = Integer.parseInt(props.getString("meta"));
            } catch (NumberFormatException ignored) {
                meta = 0;
            }
        }
        if (meta == 0 && entry.hasKey("Meta")) {
            meta = entry.getInteger("Meta");
        }
        return new StructureData.StateRef(block, meta);
    }

    private static Block resolveBlock(String name) {
        if (name == null || name.isEmpty()) {
            return null;
        }
        Block block = null;
        try {
            block = Block.getBlockFromName(name);
        } catch (Throwable ignored) {
            block = null;
        }
        if (block == null && name.indexOf(':') < 0) {
            try {
                block = Block.getBlockFromName("minecraft:" + name);
            } catch (Throwable ignored) {
                block = null;
            }
        }
        return block;
    }

    static int[] readIntArray(NBTTagCompound tag, String key) {
        if (!tag.hasKey(key)) {
            return null;
        }
        NBTBase base = tag.getTag(key);
        if (base instanceof NBTTagIntArray) {
            return ((NBTTagIntArray) base).func_150302_c();
        }
        if (base instanceof NBTTagList) {
            NBTTagList list = (NBTTagList) base;
            int[] out = new int[list.tagCount()];
            for (int i = 0; i < out.length; i++) {
                out[i] = intAt(list, i);
            }
            return out;
        }
        return null;
    }

    /**
     * 1.7.10 的 NBTTagList 没有公开的 getIntAt，这里反射拿内部列表读整数项。
     * 开发环境字段名为 {@code tagList}，生产环境被重混淆为 SRG 名 {@code field_74747_a}。
     */
    static int intAt(NBTTagList list, int index) {
        try {
            java.lang.reflect.Field field = tagListField();
            if (field == null) {
                return 0;
            }
            List<?> items = (List<?>) field.get(list);
            Object item = items.get(index);
            if (item instanceof net.minecraft.nbt.NBTTagInt) {
                return ((net.minecraft.nbt.NBTTagInt) item).func_150287_d();
            }
            if (item instanceof net.minecraft.nbt.NBTTagCompound
                    && ((NBTBase) item).getId() == 3) {
                return ((net.minecraft.nbt.NBTTagInt) item).func_150287_d();
            }
        } catch (Throwable ignored) {
            // 读取失败时当作 0
        }
        return 0;
    }

    private static volatile java.lang.reflect.Field cachedTagListField;

    private static java.lang.reflect.Field tagListField() {
        java.lang.reflect.Field field = cachedTagListField;
        if (field == null) {
            field = findField(NBTTagList.class, "tagList", "field_74747_a");
            cachedTagListField = field;
        }
        return field;
    }

    /** 沿类继承链按候选名查找字段（先 MCP 开发名，后 SRG 生产名）。 */
    static java.lang.reflect.Field findField(Class<?> owner, String... names) {
        for (Class<?> type = owner; type != null && type != Object.class; type = type.getSuperclass()) {
            for (String name : names) {
                try {
                    java.lang.reflect.Field field = type.getDeclaredField(name);
                    field.setAccessible(true);
                    return field;
                } catch (Throwable ignored) {
                    // 尝试下一个候选名或父类
                }
            }
        }
        return null;
    }

    /**
     * 从当前世界里抓取一块矩形区域。
     *
     * @param trim 为真时裁掉四周的空气层，并把选区的邻接方块统计在裁剪后的边界上重算
     */
    public static StructureData captureRegion(World world, ResourceLocation id,
                                              int x0, int y0, int z0,
                                              int sx, int sy, int sz, boolean trim) {
        return captureRegion(world, id, x0, y0, z0, sx, sy, sz, trim, true);
    }

    /** 从当前世界里抓取一块矩形区域，可指定是否连实体一起采集。 */
    public static StructureData captureRegion(World world, ResourceLocation id,
                                              int x0, int y0, int z0,
                                              int sx, int sy, int sz, boolean trim,
                                              boolean includeEntities) {
        world.getBlock(x0, y0, z0);
        StructureData raw = new StructureData(id, sx, sy, sz);
        for (int y = 0; y < sy; y++) {
            for (int z = 0; z < sz; z++) {
                for (int x = 0; x < sx; x++) {
                    int wx = x0 + x;
                    int wy = y0 + y;
                    int wz = z0 + z;
                    int cell = raw.index(x, y, z);
                    if (!world.blockExists(wx, wy, wz)) {
                        continue;
                    }
                    Block block = world.getBlock(wx, wy, wz);
                    if (block == null || block == Blocks.air) {
                        continue;
                    }
                    int meta = world.getBlockMetadata(wx, wy, wz);
                    // 选区可能从植物中间切过，只读取下格品种，不扩大选区。
                    if (block instanceof BlockDoublePlant && (meta & 8) != 0 && wy > 0
                            && world.getBlock(wx, wy - 1, wz) == block) {
                        int lower = world.getBlockMetadata(wx, wy - 1, wz);
                        raw.set(x, y, z, new StructureData.StateRef(block, meta, (lower & 8) == 0 ? lower : -1));
                    } else {
                        raw.set(x, y, z, block, meta);
                    }
                    try {
                        TileEntity te = world.getTileEntity(wx, wy, wz);
                        if (te != null) {
                            NBTTagCompound tag = new NBTTagCompound();
                            te.writeToNBT(tag);
                            tag.removeTag("x");
                            tag.removeTag("y");
                            tag.removeTag("z");
                            raw.blockEntities.put(cell, tag);
                        }
                    } catch (Throwable t) {
                        ExporterLog.LOG.warn("读取方块实体失败 ({},{},{}): {}", wx, wy, wz,
                                t.toString());
                    }
                }
            }
        }
        // 实体
        if (includeEntities) {
            try {
                double x1 = x0 + sx;
                double y1 = y0 + sy;
                double z1 = z0 + sz;
                AxisAlignedBB box = AxisAlignedBB.getBoundingBox(x0, y0, z0, x1, y1, z1);
                @SuppressWarnings("unchecked")
                List<Entity> found = world.getEntitiesWithinAABB(Entity.class, box);
                for (Entity entity : found) {
                    if (entity == null || entity.isDead || entity instanceof EntityPlayer) {
                        continue;
                    }
                    NBTTagCompound tag = new NBTTagCompound();
                    try {
                        entity.writeToNBTOptional(tag);
                    } catch (Throwable ignored) {
                        // 忽略写不出的实体
                    }
                    tag.removeTag("Pos");
                    tag.removeTag("Rotation");
                    tag.removeTag("Motion");
                    String typeName = EntityList.getEntityString(entity);
                    if (typeName == null || typeName.isEmpty()) {
                        typeName = tag.getString("id");
                    }
                    if (typeName == null || typeName.isEmpty()) {
                        continue;
                    }
                    ResourceLocation type = parseEntityId(typeName);
                    raw.entities.add(new StructureData.EntitySnap(type,
                            entity.posX - x0, entity.posY - y0, entity.posZ - z0, tag.toString()));
                }
            } catch (Throwable t) {
                ExporterLog.LOG.warn("读取区域实体失败：{}", t.toString());
            }
        }
        if (!trim) {
            scanBorder(world, raw, x0, y0, z0, sx, sy, sz);
            DimensionSky.attachRegion(raw, world, id, x0 + sx / 2, y0 + sy / 2, z0 + sz / 2);
            return raw;
        }
        StructureData compacted = compact(raw);
        scanBorder(world, compacted, x0 + compacted.offsetX, y0 + compacted.offsetY,
                z0 + compacted.offsetZ, compacted.sizeX, compacted.sizeY, compacted.sizeZ);
        DimensionSky.attachRegion(compacted, world, id, x0 + compacted.offsetX + compacted.sizeX / 2,
                y0 + compacted.offsetY + compacted.sizeY / 2, z0 + compacted.offsetZ + compacted.sizeZ / 2);
        return compacted;
    }

    private static ResourceLocation parseEntityId(String typeName) {
        int colon = typeName.indexOf(':');
        if (colon > 0) {
            return new ResourceLocation(typeName.substring(0, colon),
                    typeName.substring(colon + 1).toLowerCase());
        }
        return new ResourceLocation("minecraft", typeName.toLowerCase());
    }

    /** 扫描选区六个面外侧紧贴的非空气方块。 */
    private static void scanBorder(World world, StructureData data, int x0, int y0, int z0,
                                   int sx, int sy, int sz) {
        if (world == null) {
            return;
        }
        int[][] dirs = {{1, 0, 0}, {-1, 0, 0}, {0, 1, 0}, {0, -1, 0}, {0, 0, 1}, {0, 0, -1}};
        for (int face = 0; face < dirs.length; face++) {
            int dx = dirs[face][0];
            int dy = dirs[face][1];
            int dz = dirs[face][2];
            for (int y = 0; y < sy; y++) {
                for (int z = 0; z < sz; z++) {
                    for (int x = 0; x < sx; x++) {
                        boolean onFace;
                        int nx = x0 + x + dx;
                        int ny = y0 + y + dy;
                        int nz = z0 + z + dz;
                        switch (face) {
                            case 0:
                                onFace = x == sx - 1;
                                break;
                            case 1:
                                onFace = x == 0;
                                break;
                            case 2:
                                onFace = y == sy - 1;
                                break;
                            case 3:
                                onFace = y == 0;
                                break;
                            case 4:
                                onFace = z == sz - 1;
                                break;
                            default:
                                onFace = z == 0;
                                break;
                        }
                        if (!onFace) {
                            continue;
                        }
                        if (!world.blockExists(nx, ny, nz)) {
                            continue;
                        }
                        Block block = world.getBlock(nx, ny, nz);
                        if (block == null || block == Blocks.air) {
                            continue;
                        }
                        data.borderCount++;
                        StructureData.StateRef state = new StructureData.StateRef(block,
                                world.getBlockMetadata(nx, ny, nz));
                        if (!data.borderStates.contains(state)) {
                            data.borderStates.add(state);
                        }
                        if (!data.borderFaces.contains(face)) {
                            data.borderFaces.add(face);
                        }
                    }
                }
            }
        }
    }

    /** 裁掉六面全是空气的层。 */
    public static StructureData compact(StructureData src) {
        int minX = src.sizeX;
        int minY = src.sizeY;
        int minZ = src.sizeZ;
        int maxX = -1;
        int maxY = -1;
        int maxZ = -1;
        int[] occupied = src.nonAirCells();
        for (int cell : occupied) {
            int x = cell % src.sizeX;
            int rest = cell / src.sizeX;
            int z = rest % src.sizeZ;
            int y = rest / src.sizeZ;
            minX = Math.min(minX, x);
            minY = Math.min(minY, y);
            minZ = Math.min(minZ, z);
            maxX = Math.max(maxX, x);
            maxY = Math.max(maxY, y);
            maxZ = Math.max(maxZ, z);
        }
        if (maxX < 0) {
            StructureData empty = new StructureData(src.id, 1, 1, 1);
            empty.offsetX = 0;
            empty.offsetY = 0;
            empty.offsetZ = 0;
            return empty;
        }
        int sx = maxX - minX + 1;
        int sy = maxY - minY + 1;
        int sz = maxZ - minZ + 1;
        StructureData out = new StructureData(src.id, sx, sy, sz);
        out.offsetX = minX;
        out.offsetY = minY;
        out.offsetZ = minZ;
        for (int cell : occupied) {
            int x = cell % src.sizeX;
            int rest = cell / src.sizeX;
            int z = rest % src.sizeZ;
            int y = rest / src.sizeZ;
            out.set(x - minX, y - minY, z - minZ, src.states.get(src.cell(cell)));
        }
        for (Map.Entry<Integer, NBTTagCompound> entry : src.blockEntities.entrySet()) {
            int cell = entry.getKey();
            int x = cell % src.sizeX;
            int z = (cell / src.sizeX) % src.sizeZ;
            int y = cell / (src.sizeX * src.sizeZ);
            out.blockEntities.put(out.index(x - minX, y - minY, z - minZ), entry.getValue());
        }
        for (StructureData.EntitySnap snap : src.entities) {
            out.entities.add(new StructureData.EntitySnap(snap.type, snap.x - minX,
                    snap.y - minY, snap.z - minZ, snap.nbt));
        }
        if (src.meta != null) {
            out.meta = src.meta;
        }
        out.skyProfile = src.skyProfile;
        return out;
    }
}
