package io.github.zgxhzhr.meowarchive.exporter.structure;

import io.github.zgxhzhr.meowarchive.exporter.ExporterLog;
import net.minecraft.block.Block;
import net.minecraft.block.BlockPane;
import net.minecraft.block.properties.IProperty;
import net.minecraft.block.state.IBlockState;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityList;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraft.nbt.NBTBase;
import net.minecraft.nbt.NBTTagCompound;
import net.minecraft.nbt.NBTTagIntArray;
import net.minecraft.nbt.NBTTagList;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.util.AxisAlignedBB;
import net.minecraft.util.BlockPos;
import net.minecraft.util.EnumFacing;
import net.minecraft.util.ResourceLocation;
import net.minecraft.world.IBlockAccess;
import net.minecraft.world.World;
import net.minecraft.world.WorldType;
import net.minecraft.world.biome.BiomeGenBase;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * 结构采集：读取资源包/模组内的 .nbt 结构模板，或从已加载的世界里抓取一块区域。
 * 1.8.9 没有数据包世界生成结构，也没有拼图结构；模板只认识「调色板 + blocks」与
 * 旧的「Blocks/Data」两种主流 NBT 格式，解析不到的方块退化为空气。
 */
public final class StructureCapture {
    private static final int MAX_TEMPLATE_SIZE = 256;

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

    /** 列出命名空间下全部结构模板 id（按名称排序）。 */
    public static List<ResourceLocation> listTemplates(String namespace) {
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
        List<ResourceLocation> out = new ArrayList<>();
        for (String s : sorted) {
            int colon = s.indexOf(':');
            String ns = colon > 0 ? s.substring(0, colon) : "minecraft";
            String path = colon > 0 ? s.substring(colon + 1) : s;
            out.add(new ResourceLocation(ns, path));
        }
        return out;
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
        ids.add(namespace + ":" + path);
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
    public static StructureData captureTemplate(ResourceLocation id) {
        if (id == null) {
            return null;
        }
        String namespace = id.getResourceDomain();
        String path = id.getResourcePath();
        byte[] bytes = readTemplateBytes(namespace, path);
        if (bytes == null) {
            return null;
        }
        try {
            NBTTagCompound root = CompressedStreamTools.readCompressed(new ByteArrayInputStream(bytes));
            return readTemplate(id, root);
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

    static StructureData readTemplate(ResourceLocation id, NBTTagCompound root) {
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
        List<IBlockState> palette = new ArrayList<>();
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
        IBlockState[] placed = resolveTemplateStates(palette, posList, stateList, sx, sy, sz);
        for (int i = 0; i < stateList.size(); i++) {
            int x = posList.get(i * 3);
            int y = posList.get(i * 3 + 1);
            int z = posList.get(i * 3 + 2);
            if (x < 0 || y < 0 || z < 0 || x >= sx || y >= sy || z >= sz) {
                continue;
            }
            IBlockState state = placed[i];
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

    /**
     * 解析模板里每个格子的状态；纯模板没有经过世界放置和邻居更新，
     * 铁栏杆/玻璃板的连接属性可能和模板内最终四邻不一致，这里在写入状态表前按游戏规则校正一次。
     * 只改连接属性，不触发邻居更新或流体刻，也不改世界；真实选区仍保留世界里的原始状态。
     */
    static IBlockState[] resolveTemplateStates(List<IBlockState> palette, List<Integer> posList,
                                               List<Integer> stateList, int sx, int sy, int sz) {
        int count = stateList.size();
        IBlockState[] placed = new IBlockState[count];
        // 实际状态解析需要完整模板邻域。
        int[] grid = new int[sx * sy * sz];
        for (int i = 0; i < count; i++) {
            int stateIndex = stateList.get(i);
            if (stateIndex < 0 || stateIndex >= palette.size()) {
                continue;
            }
            IBlockState state = palette.get(stateIndex);
            if (state == null) {
                continue;
            }
            int x = posList.get(i * 3);
            int y = posList.get(i * 3 + 1);
            int z = posList.get(i * 3 + 2);
            if (x < 0 || y < 0 || z < 0 || x >= sx || y >= sy || z >= sz) {
                continue;
            }
            placed[i] = state;
            grid[(y * sz + z) * sx + x] = stateIndex + 1;
        }
        TemplateNeighbours neighbours = new TemplateNeighbours(palette, grid, sx, sy, sz);
        for (int i = 0; i < count; i++) {
            IBlockState state = placed[i];
            if (state == null) continue;
            int x = posList.get(i * 3);
            int y = posList.get(i * 3 + 1);
            int z = posList.get(i * 3 + 2);
            BlockPos pos = new BlockPos(x, y, z);
            try {
                placed[i] = state.getBlock() instanceof BlockPane
                        ? connectPane(neighbours, pos, state, (BlockPane) state.getBlock())
                        : actualState(state, neighbours, pos);
                if (placed[i] == null) placed[i] = state;
            } catch (Throwable ignored) {
                placed[i] = state;
            }
        }
        return placed;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static IBlockState connectPane(IBlockAccess level, BlockPos pos, IBlockState state, BlockPane pane) {
        IBlockState result = state;
        for (EnumFacing face : EnumFacing.Plane.HORIZONTAL) {
            IProperty property;
            switch (face) {
                case NORTH:
                    property = BlockPane.NORTH;
                    break;
                case EAST:
                    property = BlockPane.EAST;
                    break;
                case SOUTH:
                    property = BlockPane.SOUTH;
                    break;
                default:
                    property = BlockPane.WEST;
                    break;
            }
            boolean connect = !level.isAirBlock(pos.offset(face)) && pane.canPaneConnectTo(level, pos, face);
            result = result.withProperty(property, Boolean.valueOf(connect));
        }
        return result;
    }

    /** 只读模板快照的邻居视图：越界按空气处理，供 BlockPane 判断连接。 */
    private static final class TemplateNeighbours implements IBlockAccess {
        private final List<IBlockState> palette;
        private final int[] grid;
        private final int sx;
        private final int sy;
        private final int sz;

        TemplateNeighbours(List<IBlockState> palette, int[] grid, int sx, int sy, int sz) {
            this.palette = palette;
            this.grid = grid;
            this.sx = sx;
            this.sy = sy;
            this.sz = sz;
        }

        private IBlockState at(int x, int y, int z) {
            if (x < 0 || y < 0 || z < 0 || x >= sx || y >= sy || z >= sz) {
                return null;
            }
            int index = grid[(y * sz + z) * sx + x];
            return index == 0 ? null : palette.get(index - 1);
        }

        @Override
        public TileEntity getTileEntity(BlockPos pos) {
            return null;
        }

        @Override
        public int getCombinedLight(BlockPos pos, int lightValue) {
            return 0;
        }

        @Override
        public IBlockState getBlockState(BlockPos pos) {
            IBlockState state = at(pos.getX(), pos.getY(), pos.getZ());
            return state == null ? Blocks.air.getDefaultState() : state;
        }

        @Override
        public boolean isAirBlock(BlockPos pos) {
            // 模板未写入的格子就是空气；显式写入空气状态时交给 canPaneConnectTo 判定。
            return at(pos.getX(), pos.getY(), pos.getZ()) == null;
        }

        @Override
        public BiomeGenBase getBiomeGenForCoords(BlockPos pos) {
            return null;
        }

        @Override
        public boolean extendedLevelsInChunkCache() {
            return false;
        }

        @Override
        public int getStrongPower(BlockPos pos, EnumFacing direction) {
            return 0;
        }

        @Override
        public WorldType getWorldType() {
            return null;
        }

        @Override
        public boolean isSideSolid(BlockPos pos, EnumFacing base, boolean defaultVal) {
            IBlockState state = at(pos.getX(), pos.getY(), pos.getZ());
            return state != null && state.getBlock().isSideSolid(this, pos, base);
        }
    }

    /** 旧版「Blocks / Data / AddBlocks」字节数组格式。 */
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
                    Block block = Block.getBlockById(blockId);
                    if (block != null) {
                        out.set(x, y, z, block.getStateFromMeta(meta));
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

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static IBlockState resolveState(NBTTagCompound entry) {
        if (entry == null || !entry.hasKey("Name")) {
            return null;
        }
        String name = entry.getString("Name");
        Block block = resolveBlock(name);
        if (block == null) {
            return null;
        }
        IBlockState state = block.getDefaultState();
        NBTTagCompound props = entry.hasKey("Properties", 10)
                ? entry.getCompoundTag("Properties") : null;
        if (props != null) {
            if (props.hasKey("meta")) {
                try {
                    state = block.getStateFromMeta(Integer.parseInt(props.getString("meta")));
                } catch (Throwable ignored) {
                    // 保留默认状态
                }
            }
            for (String key : props.getKeySet()) {
                if ("meta".equals(key)) {
                    continue;
                }
                state = applyProperty(state, key, props.getString(key));
            }
        }
        if (entry.hasKey("Meta")) {
            int meta = entry.getInteger("Meta");
            if (meta != 0) {
                try {
                    state = block.getStateFromMeta(meta);
                } catch (Throwable ignored) {
                    // 保留当前状态
                }
            }
        }
        return state;
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static IBlockState applyProperty(IBlockState state, String key, String value) {
        try {
            for (IProperty prop : state.getPropertyNames()) {
                if (!prop.getName().equalsIgnoreCase(key)) {
                    continue;
                }
                for (Object allowed : prop.getAllowedValues()) {
                    if (String.valueOf(prop.getName((Comparable) allowed)).equalsIgnoreCase(value)) {
                        return state.withProperty(prop, (Comparable) allowed);
                    }
                }
            }
        } catch (Throwable ignored) {
            // 属性匹配失败时保持原状态
        }
        return state;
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
            return ((NBTTagIntArray) base).getIntArray();
        }
        if (base instanceof NBTTagList) {
            NBTTagList list = (NBTTagList) base;
            int[] direct = list.getIntArrayAt(0);
            if (direct != null) {
                return direct;
            }
            int[] out = new int[list.tagCount()];
            for (int i = 0; i < out.length; i++) {
                out[i] = intAt(list, i);
            }
            return out;
        }
        return null;
    }

    /**
     * 1.8.9 的 NBTTagList 没有公开的 getIntAt，这里反射拿内部列表读整数项。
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
                return ((net.minecraft.nbt.NBTTagInt) item).getInt();
            }
            if (item instanceof net.minecraft.nbt.NBTTagCompound) {
                return ((net.minecraft.nbt.NBTTagCompound) item).getInteger("i");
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
        StructureData raw = new StructureData(id, sx, sy, sz);
        for (int y = 0; y < sy; y++) {
            for (int z = 0; z < sz; z++) {
                for (int x = 0; x < sx; x++) {
                    int wx = x0 + x;
                    int wy = y0 + y;
                    int wz = z0 + z;
                    int cell = raw.index(x, y, z);
                    BlockPos pos = new BlockPos(wx, wy, wz);
                    if (!world.isBlockLoaded(pos)) {
                        continue;
                    }
                    IBlockState state = world.getBlockState(pos);
                    if (state == null || state.getBlock() == Blocks.air) {
                        continue;
                    }
                    if (world.isAreaLoaded(pos, 1) || (state.getBlock() instanceof net.minecraft.block.BlockDoublePlant
                            && world.isBlockLoaded(pos.down()))) {
                        try {
                            IBlockState actual = actualState(state, world, pos);
                            if (actual != null && actual.getBlock() == state.getBlock()) state = actual;
                        } catch (Throwable ignored) {
                            // 无法解析时保留原状态。
                        }
                    }
                    raw.set(x, y, z, state);
                    try {
                        TileEntity te = world.getTileEntity(pos);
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
                AxisAlignedBB box = new AxisAlignedBB(x0, y0, z0, x1, y1, z1);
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
                        BlockPos pos = new BlockPos(nx, ny, nz);
                        if (!world.isBlockLoaded(pos)) {
                            continue;
                        }
                        IBlockState state = world.getBlockState(pos);
                        if (state == null || state.getBlock() == Blocks.air) {
                            continue;
                        }
                        data.borderCount++;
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
