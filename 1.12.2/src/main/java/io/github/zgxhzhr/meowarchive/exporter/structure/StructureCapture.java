package io.github.zgxhzhr.meowarchive.exporter.structure;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.block.Block;
import net.minecraft.block.properties.IProperty;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.Entity;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.ResourceLocation;
import net.minecraft.util.math.AxisAlignedBB;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.World;
import net.minecraft.world.IBlockAccess;

import java.io.File;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URI;
import java.net.URL;
import java.net.URLDecoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * 旧版存档/资源读取：扫描资源包结构模板、采样世界区域。
 * 1.7.10~1.13.2 没有数据驱动的世界生成结构定义，结构来源退化为 {@code assets/<ns>/structures/**.nbt} 模板。
 */
public final class StructureCapture {
    private static final Map<ResourceLocation, String> TEMPLATE_URLS = new TreeMap<>();
    private static boolean scanned;

    static IBlockState actualState(IBlockState state, IBlockAccess view, BlockPos pos) {
        if (state.getBlock() instanceof net.minecraft.block.BlockDoublePlant
                && (state.getBlock().getMetaFromState(state) & 8) != 0) {
            IBlockState lower = view.getBlockState(pos.down());
            if (lower.getBlock() != state.getBlock()
                    || (lower.getBlock().getMetaFromState(lower) & 8) != 0) return state;
        }
        IBlockState actual = state.getBlock().getActualState(state, view, pos);
        return actual != null && actual.getBlock() == state.getBlock() ? actual : state;
    }

    private StructureCapture() {
    }

    // ------------------------------------------------------------------ 模板来源

    private static synchronized void scan() {
        if (scanned) {
            return;
        }
        scanned = true;
        TEMPLATE_URLS.clear();
        try {
            ClassLoader cl = StructureCapture.class.getClassLoader();
            Enumeration<URL> roots = cl.getResources("assets");
            while (roots.hasMoreElements()) {
                scanRoot(roots.nextElement());
            }
        } catch (Throwable t) {
            ExporterLog.LOG.warn("扫描结构模板资源失败：{}", t.toString());
        }
        // 兜底：直接扫描 classpath（部分老版本启动器 getResources(\"assets\") 不可靠）
        try {
            String classPath = System.getProperty("java.class.path", "");
            for (String entry : classPath.split(File.pathSeparator)) {
                if (entry == null || entry.isEmpty()) {
                    continue;
                }
                File file = new File(entry);
                if (file.isDirectory()) {
                    File assets = new File(file, "assets");
                    if (assets.isDirectory()) {
                        scanDirectory(assets);
                    }
                } else if (file.isFile() && entry.endsWith(".jar")) {
                    scanJarFile(file);
                }
            }
        } catch (Throwable t) {
            ExporterLog.LOG.warn("扫描 classpath 结构模板失败：{}", t.toString());
        }
    }

    private static void scanRoot(URL url) {
        try {
            String protocol = url.getProtocol();
            String text = url.toExternalForm();
            if ("jar".equals(protocol)) {
                int bang = text.indexOf("!/");
                String entryName = bang >= 0 ? text.substring(bang + 2) : "assets";
                URL jarUrl = new URL(text.substring(0, bang + 2));
                JarURLConnection connection = (JarURLConnection) jarUrl.openConnection();
                connection.setUseCaches(false);
                JarFile jar = connection.getJarFile();
                try {
                    scanJar(jar, text.substring(0, bang + 2));
                } finally {
                    jar.close();
                }
                if (entryName == null) {
                    return;
                }
            } else if ("file".equals(protocol)) {
                File dir = new File(url.toURI());
                scanDirectory(dir);
            }
        } catch (Throwable t) {
            ExporterLog.LOG.debug("跳过资源根 {}：{}", url, t.toString());
        }
    }

    private static void scanDirectory(File assets) {
        File[] namespaces = assets.listFiles();
        if (namespaces == null) {
            return;
        }
        for (File nsDir : namespaces) {
            if (!nsDir.isDirectory()) {
                continue;
            }
            File structures = new File(nsDir, "structures");
            if (structures.isDirectory()) {
                scanDirectoryTree(nsDir.getName(), structures, structures);
            }
        }
    }

    private static void scanDirectoryTree(String ns, File root, File dir) {
        File[] children = dir.listFiles();
        if (children == null) {
            return;
        }
        for (File child : children) {
            if (child.isDirectory()) {
                scanDirectoryTree(ns, root, child);
            } else if (child.getName().endsWith(".nbt")) {
                String relative = root.toURI().relativize(child.toURI()).getPath();
                putTemplate(ns, relative.substring(0, relative.length() - 4), child.toURI().toString());
            }
        }
    }

    private static void scanJarFile(File file) {
        try {
            JarFile jar = new JarFile(file);
            try {
                scanJar(jar, "jar:" + file.toURI().toURL().toExternalForm() + "!/");
            } finally {
                jar.close();
            }
        } catch (Throwable ignored) {
            // 不是合法 jar
        }
    }

    private static void scanJar(JarFile jar, String baseUrl) {
        Enumeration<JarEntry> entries = jar.entries();
        while (entries.hasMoreElements()) {
            JarEntry entry = entries.nextElement();
            if (entry.isDirectory()) {
                continue;
            }
            String name = entry.getName();
            if (!name.startsWith("assets/") || !name.endsWith(".nbt")) {
                continue;
            }
            String rest = name.substring("assets/".length());
            int slash = rest.indexOf('/');
            if (slash <= 0) {
                continue;
            }
            String ns = rest.substring(0, slash);
            String tail = rest.substring(slash + 1);
            if (!tail.startsWith("structures/")) {
                continue;
            }
            String path = tail.substring("structures/".length());
            path = path.substring(0, path.length() - 4);
            putTemplate(ns, path, baseUrl + name);
        }
    }

    private static void putTemplate(String ns, String path, String url) {
        if (ns.isEmpty() || path.isEmpty()) {
            return;
        }
        ResourceLocation id = new ResourceLocation(ns, path);
        if (!TEMPLATE_URLS.containsKey(id)) {
            TEMPLATE_URLS.put(id, url);
        }
    }

    /** 列出某命名空间下可导出的结构模板。 */
    public static List<ResourceLocation> listTemplates(String namespace) {
        scan();
        List<ResourceLocation> result = new ArrayList<>();
        for (ResourceLocation id : TEMPLATE_URLS.keySet()) {
            if (namespace == null || namespace.equals(id.getResourceDomain())) {
                result.add(id);
            }
        }
        Collections.sort(result, new Comparator<ResourceLocation>() {
            @Override
            public int compare(ResourceLocation a, ResourceLocation b) {
                return a.toString().compareTo(b.toString());
            }
        });
        return result;
    }

    /** 读取模板 NBT 并转成 StructureData。 */
    public static StructureData captureTemplate(ResourceLocation id) {
        scan();
        String url = TEMPLATE_URLS.get(id);
        if (url == null) {
            return null;
        }
        InputStream in = null;
        try {
            in = new URL(url).openStream();
            NBTTagCompound root = CompressedStreamTools.readCompressed(in);
            if (root == null) {
                return null;
            }
            return readTemplate(id, root);
        } catch (Throwable t) {
            ExporterLog.LOG.warn("读取结构模板 {} 失败：{}", id, t.toString());
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Exception ignored) {
                    // ignore
                }
            }
        }
    }

    public static StructureData readTemplate(ResourceLocation id, NBTTagCompound root) {
        int[] size = readInts(root, "size");
        if (size == null || size.length < 3) {
            return null;
        }
        int sx = Math.max(1, size[0]);
        int sy = Math.max(1, size[1]);
        int sz = Math.max(1, size[2]);
        StructureData data = new StructureData(id, sx, sy, sz);

        NBTTagList paletteList = null;
        boolean singlePalette = false;
        if (root.hasKey("palette", 9)) {
            paletteList = root.getTagList("palette", 10);
            singlePalette = true;
        } else if (root.hasKey("palettes", 9)) {
            NBTTagList palettes = root.getTagList("palettes", 10);
            if (palettes.tagCount() > 0) {
                paletteList = palettes.getCompoundTagAt(0).getTagList("palette", 10);
            }
        }
        List<IBlockState> palette = new ArrayList<>();
        String[] paletteMissing = singlePalette && paletteList != null
                ? new String[paletteList.tagCount()] : null;
        if (paletteList != null) {
            for (int i = 0; i < paletteList.tagCount(); i++) {
                NBTTagCompound entry = paletteList.getCompoundTagAt(i);
                String name = entry.getString("Name");
                NBTTagCompound props = entry.hasKey("Properties", 10)
                        ? entry.getCompoundTag("Properties") : null;
                palette.add(resolveState(name, props));
                // 单 palette 模板：调色板注册名不存在就是解码时被丢成空气的候选。
                if (paletteMissing != null && name != null && !name.isEmpty()
                        && !isBlockRegistered(name)) {
                    paletteMissing[i] = MissingTemplateBlocks.describe(name, props);
                }
            }
        }
        if (root.hasKey("blocks", 9)) {
            NBTTagList blocks = root.getTagList("blocks", 10);
            for (int i = 0; i < blocks.tagCount(); i++) {
                NBTTagCompound blockTag = blocks.getCompoundTagAt(i);
                int[] pos = readInts(blockTag, "pos");
                if (pos == null || pos.length < 3) {
                    continue;
                }
                int paletteIndex = blockTag.getInteger("state");
                IBlockState state = paletteIndex >= 0 && paletteIndex < palette.size()
                        ? palette.get(paletteIndex) : null;
                if (state == null || state.getBlock() == Blocks.AIR) {
                    continue;
                }
                int x = pos[0];
                int y = pos[1];
                int z = pos[2];
                if (x < 0 || y < 0 || z < 0 || x >= sx || y >= sy || z >= sz) {
                    continue;
                }
                data.set(x, y, z, state);
                if (blockTag.hasKey("nbt", 10)) {
                    data.blockEntities.put(data.index(x, y, z), blockTag.getCompoundTag("nbt"));
                }
            }
        }
        data.templateSource = templateSource(id);
        // 多调色板模板无法证明所选 palette 与 blocks.state 的对应关系，不记录缺失方块。
        if (paletteMissing != null) {
            MissingTemplateBlocks.collect(data, root.getTagList("blocks", 10), paletteMissing, size);
        }
        resolveActualStates(data);
        return data;
    }

    private static boolean isBlockRegistered(String name) {
        String full = name.indexOf(':') >= 0 ? name : "minecraft:" + name;
        try {
            return Block.getBlockFromName(full) != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static com.google.gson.JsonObject templateSource(ResourceLocation id) {
        com.google.gson.JsonObject source = new com.google.gson.JsonObject();
        source.addProperty("mode", "template");
        source.addProperty("templates", 1);
        source.addProperty("template", id.toString());
        return source;
    }

    static int[] readInts(NBTTagCompound tag, String key) {
        if (tag.hasKey(key, 11)) {
            return tag.getIntArray(key);
        }
        if (tag.hasKey(key, 9)) {
            NBTTagList list = tag.getTagList(key, 3);
            int[] out = new int[list.tagCount()];
            for (int i = 0; i < out.length; i++) {
                out[i] = list.getIntAt(i);
            }
            return out;
        }
        return null;
    }

    /** 模板里的方块名 + 属性 → 1.12.2 方块状态。 */
    public static IBlockState resolveState(String name, NBTTagCompound props) {
        if (name == null || name.isEmpty()) {
            return null;
        }
        String full = name.indexOf(':') >= 0 ? name : "minecraft:" + name;
        Block block = Block.getBlockFromName(full);
        if (block == null) {
            return null;
        }
        IBlockState state = block.getDefaultState();
        if (props == null) {
            return state;
        }
        for (String key : props.getKeySet()) {
            IProperty<?> property = findProperty(state, key);
            if (property == null) {
                continue;
            }
            Comparable<?> value = parseValue(property, props.getString(key));
            if (value != null) {
                state = withProperty(state, property, value);
            }
        }
        return state;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static IProperty<?> findProperty(IBlockState state, String key) {
        for (IProperty property : state.getPropertyKeys()) {
            if (property.getName().equalsIgnoreCase(key)) {
                return property;
            }
        }
        return null;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static IBlockState withProperty(IBlockState state, IProperty property, Comparable value) {
        return state.withProperty(property, value);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Comparable<?> parseValue(IProperty<?> property, String text) {
        if (text == null) {
            return null;
        }
        Class<?> type = property.getValueClass();
        try {
            if (type == String.class) {
                return text;
            }
            if (type == Boolean.class) {
                return Boolean.parseBoolean(text);
            }
            if (type == Integer.class) {
                return Integer.parseInt(text);
            }
        } catch (NumberFormatException ignored) {
            return null;
        }
        for (Object allowed : property.getAllowedValues()) {
            if (allowed == null) {
                continue;
            }
            String propName = String.valueOf(((IProperty) property).getName((Comparable) allowed));
            if (propName.equalsIgnoreCase(text) || String.valueOf(allowed).equalsIgnoreCase(text)) {
                return (Comparable) allowed;
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ 世界区域采样

    private static void resolveActualStates(StructureData data) {
        StructureTintView view = new StructureTintView(data, 0, 0, 0, null);
        int[] resolved = data.cells.clone();
        for (int y = 0; y < data.sizeY; y++) {
            for (int z = 0; z < data.sizeZ; z++) {
                for (int x = 0; x < data.sizeX; x++) {
                    int cell = data.index(x, y, z);
                    int id = data.cells[cell];
                    if (id < 0) continue;
                    IBlockState state = data.states.get(id);
                    try {
                        IBlockState actual = actualState(state, view, new BlockPos(x, y, z));
                        if (actual != null && actual.getBlock() == state.getBlock()) resolved[cell] = data.stateId(actual);
                    } catch (Throwable ignored) {
                        // 部分模组需要真实世界上下文，保留原状态。
                    }
                }
            }
        }
        System.arraycopy(resolved, 0, data.cells, 0, resolved.length);
    }

    /** 从当前世界读取一个区域（选区导出）。 */
    public static StructureData captureRegion(World world, ResourceLocation id, BlockPos origin,
                                              int sx, int sy, int sz) {
        return captureRegion(world, id, origin, sx, sy, sz, true);
    }

    /** 从当前世界读取一个区域（选区导出），可指定是否连实体一起采集。 */
    public static StructureData captureRegion(World world, ResourceLocation id, BlockPos origin,
                                              int sx, int sy, int sz, boolean includeEntities) {
        StructureData data = new StructureData(id, sx, sy, sz);
        for (int y = 0; y < sy; y++) {
            for (int z = 0; z < sz; z++) {
                for (int x = 0; x < sx; x++) {
                    BlockPos pos = origin.add(x, y, z);
                    IBlockState state;
                    try {
                        state = world.getBlockState(pos);
                    } catch (Throwable t) {
                        continue;
                    }
                    if (state == null || state.getBlock() == Blocks.AIR) {
                        continue;
                    }
                    // 只在邻域已加载时解析实际状态，避免加载新区块。
                    if (world.isAreaLoaded(pos, 1) || (state.getBlock() instanceof net.minecraft.block.BlockDoublePlant
                            && world.isBlockLoaded(pos.down()))) {
                        try {
                            IBlockState actual = actualState(state, world, pos);
                            if (actual != null && actual.getBlock() == state.getBlock()) state = actual;
                        } catch (Throwable ignored) {
                            // 无法解析时保留原状态。
                        }
                    }
                    data.set(x, y, z, state);
                    try {
                        TileEntity tile = world.getTileEntity(pos);
                        if (tile != null) {
                            NBTTagCompound tag = new NBTTagCompound();
                            tile.writeToNBT(tag);
                            data.blockEntities.put(data.index(x, y, z), tag);
                        }
                    } catch (Throwable ignored) {
                        // 该位置方块实体读不到就跳过
                    }
                }
            }
        }
        if (includeEntities) {
            collectEntities(world, data, origin, sx, sy, sz, 0.0, 0.0, 0.0);
        }
        return data;
    }

    private static void collectEntities(World world, StructureData data, BlockPos origin,
                                        int sx, int sy, int sz, double offX, double offY, double offZ) {
        try {
            AxisAlignedBB box = new AxisAlignedBB(origin.getX(), origin.getY(), origin.getZ(),
                    origin.getX() + sx, origin.getY() + sy, origin.getZ() + sz);
            List<Entity> entities = world.getEntitiesWithinAABB(Entity.class, box);
            for (Entity entity : entities) {
                if (entity == null || entity instanceof EntityPlayer) {
                    continue;
                }
                NBTTagCompound nbt = new NBTTagCompound();
                entity.writeToNBTOptional(nbt);
                ResourceLocation type;
                try {
                    type = new ResourceLocation(nbt.getString("id"));
                } catch (Exception invalid) {
                    continue;
                }
                String nbtText = nbt.toString();
                data.entities.add(new StructureData.EntitySnap(type,
                        entity.posX - origin.getX() + offX,
                        entity.posY - origin.getY() + offY,
                        entity.posZ - origin.getZ() + offZ, nbtText));
            }
        } catch (Throwable ignored) {
            // 实体采集失败不影响方块导出
        }
    }

    // ------------------------------------------------------------------ 裁边

    /** 裁到真正有方块的范围，输出尺寸才是结构本身的尺寸。 */
    public static StructureData compact(StructureData src) {
        int sx = src.sizeX;
        int sy = src.sizeY;
        int sz = src.sizeZ;
        int minX = sx, minY = sy, minZ = sz;
        int maxX = -1, maxY = -1, maxZ = -1;
        for (int y = 0; y < sy; y++) {
            for (int z = 0; z < sz; z++) {
                for (int x = 0; x < sx; x++) {
                    if (src.cells[src.index(x, y, z)] < 0) {
                        continue;
                    }
                    if (x < minX) minX = x;
                    if (x > maxX) maxX = x;
                    if (y < minY) minY = y;
                    if (y > maxY) maxY = y;
                    if (z < minZ) minZ = z;
                    if (z > maxZ) maxZ = z;
                }
            }
        }
        if (maxX < 0) {
            return src;
        }
        int nx = maxX - minX + 1;
        int ny = maxY - minY + 1;
        int nz = maxZ - minZ + 1;
        if (nx == sx && ny == sy && nz == sz) {
            return src;
        }
        StructureData dst = new StructureData(src.id, nx, ny, nz);
        dst.states.addAll(src.states);
        // 实体坐标随裁边平移，否则贴片会相对裁剪后的方块偏移
        for (StructureData.EntitySnap snap : src.entities) {
            dst.entities.add(new StructureData.EntitySnap(snap.type, snap.x - minX,
                    snap.y - minY, snap.z - minZ, snap.nbt));
        }
        dst.meta = src.meta;
        dst.colors = src.colors;
        dst.terrainMissing = src.terrainMissing;
        for (int y = 0; y < ny; y++) {
            for (int z = 0; z < nz; z++) {
                for (int x = 0; x < nx; x++) {
                    dst.cells[dst.index(x, y, z)] = src.cells[src.index(x + minX, y + minY, z + minZ)];
                }
            }
        }
        for (Map.Entry<Integer, NBTTagCompound> entry : src.blockEntities.entrySet()) {
            int cell = entry.getKey();
            int x = cell % sx;
            int z = (cell / sx) % sz;
            int y = cell / (sx * sz);
            dst.blockEntities.put(dst.index(x - minX, y - minY, z - minZ), entry.getValue());
        }
        dst.nonAirCount = src.nonAirCount;
        return dst;
    }
}
