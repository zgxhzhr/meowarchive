# 26.2 结构导出设计与排查

本页适用于 26.2 的 Fabric 和 NeoForge，覆盖结构导出与群系、维度地形兜底。入口见 [README](../README.md)，其他导出格式见 [JSON 说明](export-json.md)，跨版本构建见[仓库构建指南](../../BUILDING.md)。

## 设计目标

优先还原游戏生成的建筑和当前客户端的实际外观。遇到地形条件、结构处理器或模型提供器无法运行时，继续导出能确认来源的方块、实体和资源。让使用者可以从结果中判断哪些内容来自游戏生成，哪些来自模板，哪些仍缺少可见几何。

结构导出需要分别回答两个问题。

1. **哪些方块出现在什么位置？** 世界生成器负责选择部件、拼接、地形适配和运行处理器。单个 NBT 模板保存的是局部坐标、调色板、方块实体和实体。一个模板可能只是村庄的一间屋子。
2. **每个方块应该怎么画？** 客户端加载的模型决定面片、朝向和 UV，资源包与图集决定像素。一个注册名可能同时对应多种朝向、含水状态、外形和纹理。单张 PNG 无法描述这些差异。

两步以 `StructureData` 为边界。可以直接读模板，再交给游戏模型构建器，也可以把游戏生成的快照交给纯资源路径。这样模型失败时无需重新生成结构，模板直读时也能使用游戏已经烘焙的模型。

```mermaid
flowchart TD
    A[结构注册表] --> B[游戏展开与放置]
    B -->|读回成功| D[本次独立快照 StructureData]
    B -->|有布局但放置失败| C[按部件位置与旋转合成]
    C --> D
    B -->|无法展开或合成| E[同名模板或起始池]
    E --> D
    F[裸模板或追加部件] --> G[读取调色板与实体]
    G --> D
    D --> H[客户端模型与实际精灵]
    H -->|个别模型缺失| I[从资源包解析标准立方体]
    H -->|整次构建异常| J[用本次快照重新构建资源模型]
    H --> K[模型和独立纹理图集]
    I --> K
    J --> K
    K --> L[JSON 与命名空间 JSONL]
    K --> M[单文件 HTML]
```

## 一、确定结构内容

[StructureExportService](../common/src/main/java/io/github/zgxhzhr/meowarchive/exporter/structure/StructureExportService.java) 按枚举、抓取、模型构建、写出推进。服务端读取模板或运行生成逻辑，客户端在渲染阶段推进模型构建。异步图标回读可以跨帧完成。游戏内入口仍需单人世界及集成服务器。

### 整体结构

[StructureCapture](../common/src/main/java/io/github/zgxhzhr/meowarchive/exporter/structure/StructureCapture.java) 按 `worldgen/structure` 注册项与当前数据包中的 `worldgen/structure/*.json` 取并集枚举，同一 ID 只处理一次；已注册的结构优先使用注册项。

1. 优先借用地形维度的生成器和随机状态计算布局，再尝试临时维度、实心岩层维度和附近区块。实心岩层能满足部分地下建筑的地形检查。附近区块搜索半径上限为 8，搜索循环设置约 1.2 秒的截止时间。单次生成器调用仍可能超过该时间。
2. 对成功展开的 `StructureStart`，使用实际区块与包围盒，在专用临时维度尝试原版放置、逐部件处理和适用时的模板直贴。保留这些步骤可以执行模组的自定义代码、处理器和地形修正。
3. 放置失败但布局可读时，尝试提取 `TemplateStructurePiece` 和拼图池中的单模板、列表模板，按各自的位置与变换合成。未解析的代码生成部件会计数。只要有可用部件就可能产生部分结果。
4. 仍无法生成时，查找同名模板，再检查起始模板池。原版拼图使用 `getStartPool()`，自定义结构尝试通过注册编解码器读取 `start_pool`、`startPool` 或 `pool`。起始池中的首个可用条目只代表该入口，不能据此认定整座建筑已经还原；起始池条目只解析出单个模板时，会与未注册预览一样沿拼图连接继续合成。
5. 若命名空间在注册表和数据包中都没有整体定义，或所有整体结构都没有成功写出，转为按模板自身的 ID 枚举。部分整体结构成功时，不会自动把整个命名空间的每个零件都导出一遍。注入其他池的部件按单独的部件路径处理。

### 未注册的条件结构与模板合成

依赖可选模组、运行时条件或数据包注入的结构不一定进入运行时注册表。注册表与资源文件取并集后，这些条目仍会出现在枚举结果中，并改走纯资源读取路径。

1. 读取结构定义，从 `start_pool` 取内联池或对应的 `worldgen/template_pool/<路径>.json`。按文件顺序尝试池中带 `location` 的模板，最后尝试与结构同名的模板。使用当前资源包优先级，不注册结构、不执行条件，也不会在存档中生成被禁用的建筑。
2. 以可读模板为起始件，按定义的 `size` 逐层展开拼图连接：用 `JigsawBlock.canAttach` 判断名称与方向，按连接点计算子件旋转与偏移，检查包围盒冲突后再合成。旧式模板的空气不覆盖已有方块，每个连接最多接一个。展开上限为 20 层、128 个模板，连接与候选共用 4096 次尝试预算。
3. 合成仍受 3200 万格体积上限约束。只有空气和连接块且没有可导出实体的空模板不算成功；拼接异常后退回单个起始模板并记录 `assemblyFailed`，达到预算时记录 `truncated`。未匹配的连接数写入 `unresolvedConnections`，可能包含可留空的装饰、反向连接或重叠位置，不能直接当作缺失建筑数。
4. 未注册条目在 `templateSource` 中写入 `registered: false`、`mode: "unregistered"` 与实际 `template`；定义含 `neoforge:conditions` 时原样复制到 `conditions`。索引页在尺寸与方块数后追加“未注册，仅模板预览”。消费端统计当前实例实际启用的结构时，应排除 `registered: false` 与空占位行。

资源预览不执行模组的地形适配、随机权重和自定义处理器；缺少依赖提供的方块或实体时也无法还原其外观。即使全部连接都能匹配，仍需在依赖齐全的游戏中对照确认。

### 裸模板直读

[TemplateSnapshot](../common/src/main/java/io/github/zgxhzhr/meowarchive/exporter/structure/TemplateSnapshot.java) 从游戏模板管理器获取当前生效的模板。模组和数据包的优先级、数据版本转换和注册表解析沿用游戏的结果。通过只读访问接口获取调色板和实体列表，避免为大型模板重新序列化整棵 NBT。直读成功时不会放置方块、更新邻居、生成实体或清理世界。若接口不可用或直读异常，裸模板仍可回退到临时世界放置。

- **调色板与坐标**。按游戏的放置设置和位置选取一套调色板。先合并变换后的包围盒，再把每个部件的坐标归一到快照原点。方块位置和方块状态都要应用镜像及旋转，避免楼梯方向与建筑方向不符。
- **体素与覆盖**。`cells[(y * sizeZ + z) * sizeX + x]` 存状态索引，`-1` 表示空气。普通空气能覆盖前一部件，忽略空气的旧式拼图件会保留原内容。结构空位和控制方块不绘制。覆盖一个格子时同步移除被覆盖的方块实体。
- **拼图接口**。解析 `final_state`，使用注册表中的实际方块状态。无法解析时跳过该连接块。此过程不能替代模组的任意处理器。
- **实体与方块实体**。复制 NBT 后再改写相对坐标。实体移除原 UUID，并按变换调整位置、朝向及已支持的画作、展示框方向。保留原模板供后续导出复用。实体 NBT 可用并不保证客户端一定能录到模型。
- **尺寸**。分配体素数组前以长整数检查跨度与体积。上限为 32,000,000 格，单是 `int[]` 就可能约占 122 MiB。裸模板直读不受临时维度 384 格高度约束。这里仍需为几何、图集、JSON 和压缩缓冲区另留内存。

### 防止上次导出污染本次结果

旧路径可能只清理局部高度，失败后却通过 `scanHeight` 扫描整列。只要此前有方块留在局部包围盒之外，就可能被下一条结构误读。

现在 `resetWorkspace` 在每次放置尝试前和收尾的 `finally` 中清理工作区域，纵向覆盖专用维度完整高度，跳过全空气区段，并清除区域内非玩家实体。清理入口校验维度键。玩家选区走独立只读逻辑，不能调用此清理入口。模板直读则为每次合成新建体素数组、状态表和实体集合。

这套隔离覆盖当前工作区域。若模组处理器把方块写到工作范围之外、安排延迟任务或修改其他全局状态，仍需单独检查。磁盘上的旧文件也有独立生命周期，排查时先核对本次索引和汇总。

## 二、确定模型与纹理

[StructureModelBuilder](../common/src/main/java/io/github/zgxhzhr/meowarchive/exporter/structure/StructureModelBuilder.java) 优先读取游戏烘焙的方块模型，按状态收集通用面和六个方向的面片，并处理染色、实体几何与流体。相同状态共享几何，实例列表保存位置。模板中同状态、不同 NBT 的方块实体有时只取代表样本，依赖邻居、随机变体或自定义渲染器的外观仍可能不同。

### 获取游戏实际使用的像素

[只读访问接口](../common/src/main/java/io/github/zgxhzhr/meowarchive/exporter/mixin) 由两个加载器注册同一份 [Mixin 配置](../common/src/main/resources/meowarchive.structure.mixins.json)。

| 接口 | 读取对象 | 用途 |
| --- | --- | --- |
| `TemplateAccess` | `StructureTemplate` 的调色板与实体列表 | 直接读取模板，避免遍历世界 |
| `SpriteAccess` | `SpriteContents.originalImage` | 复制实际精灵像素，支持换色、裁切和动态合成纹理 |
| `AtlasAccess` | `TextureAtlas.texturesByName` | 根据图集与 UV 范围反查方块实体和画作的精灵 |

[StructureSprites](../common/src/main/java/io/github/zgxhzhr/meowarchive/exporter/structure/StructureSprites.java) 只复制需要的帧。原图由游戏管理，导出器不能关闭或更改它。精灵像素不可用时再按资源路径读取 PNG。动画沿用当前资源包提供的帧序、时间和插值信息。只有运行时生成像素、缺少可读动画元数据的精灵可能只能还原静态帧。

### 从资源文件直接合成

[StructureCubeResources](../common/src/main/java/io/github/zgxhzhr/meowarchive/exporter/structure/StructureCubeResources.java) 处理可确认的标准立方体。例如 `minecraft:netherrack` 的解析过程如下。

1. 打开 `assets/minecraft/blockstates/netherrack.json`，匹配状态条件，查找支持的模型变体。
2. 读取 `models/block/netherrack.json`，沿 `cube_all → cube` 解析父模型。子模型指定的纹理优先，逐层展开 `#all` 一类引用。检测父模型循环和纹理引用循环。
3. 将六个方向的纹理定位到 PNG，在本次导出图集内按路径复用。六个面都成功后才替换原来的几何。
4. 单个模型缺失时局部补齐。整个模型构建发生可恢复异常时，`fromResources` 从同一快照重新创建图集和面片，避免把失败一半的几何或上一份输出混进结果。

**纯资源路径的边界**。当前支持有匹配 `variants`、无需额外 X/Y 旋转且父链可追到标准 `block/cube` 的模型。权重变体取首个可用候选。自定义 `elements`、`multipart`、非标准加载器、方块实体、含流体状态和动态实体模型仍需游戏路径。无法确认几何时保留状态、位置及已有 NBT，在缺失列表中标记，避免给楼梯或花草套上错误的立方体。此接口可以在测试中独立使用，未增加独立命令行导出工具。

## 三、输出与诊断

以 `<输出目录>/<命名空间>/` 为起点。结构路径中的 `/` 会转换为 `_`。

| 文件 | 作用 |
| --- | --- |
| `structures/<路径>.html` | 可独立复制的页面，含样式、查看器、模型和图集 |
| `structures/<路径>.json` | 可读模型数据，`atlasImage` 是内嵌 PNG |
| `structures/parts/<来源命名空间>/<路径>.html` 及同名 JSON | 追加部件 |
| `structures/index.html` | 本批写出的预览入口 |
| `<命名空间>_structures.jsonl` | 每行一个条目，结构内容在 `structure` 下 |

以下字段位于模型 JSON 根部，在 JSONL 中要先进入 `structure`。可选字段缺省时应兼容旧文件。

| 字段 | 如何解读 |
| --- | --- |
| `templateSource.mode` | `template` 表示裸模板直读，`pieces` 表示按展开布局合成，`sameName` 表示同名模板兜底，`startPool` 表示起始池兜底，`unregistered` 表示未注册结构仅按资源定义和模板预览 |
| `templateSource.templates` | 参与此次合成的模板数量 |
| `templateSource.unresolvedPieces` | 布局或池条目中未解析的部件数。即使为零，也不能证明处理器已完整执行 |
| `templateSource.template` | 起始池单模板或未注册预览实际使用的模板 ID。外层 `id` 与 JSONL 的 `registerName` 仍是请求导出的结构 ID |
| `templateSource.registered` / `conditions` | 未注册时写入 `registered: false`；定义含 `neoforge:conditions` 时原样记录。未注册也可能有其他原因 |
| `templateSource.unresolvedConnections` | 尝试拼图合成时未匹配的连接数。可能包括可留空的装饰、反向连接或重叠位置，不能直接当作缺失建筑数量 |
| `templateSource.truncated` / `assemblyFailed` | 达到模板或尝试预算时标记 `truncated`；拼接出错、退回单个起始模板时标记 `assemblyFailed` |
| `resourceModels` | 通过标准立方体资源读取恢复的状态数，不是方块实例总数 |
| `resourcesOnly` | 为真时整次模型构建使用纯资源路径 |
| `missingModels` | 缺少几何的状态索引，按 `states[index].id` 反查。没有此字段也不能保证每个实体渲染器成功 |

举例，`templateSource.mode = template` 且 `resourceModels = 1`，表示直接读了模板，其中一种状态的面片通过资源文件恢复。若还出现 `resourcesOnly = true`，说明此次整体使用资源构建。仅凭 HTML 能打开，无法判断是不是完整的游戏生成结果。

未注册或仅有模板预览的条目会在索引页 `structures/index.html` 追加“未注册，仅模板预览”。消费端统计当前实例实际启用的结构时，应排除 `registered: false` 以及空占位行；资源预览的精度限制见一、未注册的条件结构与模板合成。

[StructureHtmlWriter](../common/src/main/java/io/github/zgxhzhr/meowarchive/exporter/structure/StructureHtmlWriter.java) 内联可读的 CSS 和 JavaScript，只有模型和图集进入压缩容器。网页无需另外读取同名 JSON。旧页面包含旧查看器，升级后需要重新导出。

HTML 和 JSON 分文件写入临时文件后替换，二者没有跨文件事务。汇总按条写临时文件，正常结束后提交，取消时保留旧汇总。结构抓取或模型构建失败可以产生占位行。遇到磁盘错误、取消或同名文件时，不能只以某个旧 HTML 仍存在作为本轮成功的证据。

## 四、不可见面剔除

[viewer.js](../common/src/main/resources/meowarchive/structure/viewer.js) 在普通视角计算可见表面。它保留完整模型用于透视、剖切和进入实体内部的情况，这样用户切层后仍能看到原本被遮挡的面。

- `cubeFaces` 检查六面单位立方体的顶点、方向和纹理透明度。只有完整不透明面才可遮挡邻居。透明、镂空和非整方块继续使用各自的渲染规则。
- 每个状态至少有 128 个实例时，完整实心立方体走 `visibleFaces`。按六邻格剔除内部面，再按方向和坐标分桶。数量少的模型优先合批，避免为每种状态额外拆成六批。
- 同状态的透明整方块另算外壳，切层时恢复封顶面。花草的正反成对面按方向绘制，单面模型继续支持双面查看。
- 此前 `states.map(cubeFaces)` 会把数组索引传给第二个参数 `transparent`，使非零状态被当作透明模型检查。当前使用 `states.map(st => cubeFaces(st))`，使默认参数生效。回归测试必须覆盖非零状态索引。

16³ 个实心方块的原始面数为 24,576，外壳为 1,536 面。实际结构还有空洞和内室。`nether_spire` 样例有 3,019 个方块，18,114 个原始面经邻面剔除后剩余 5,764 个，减少约 68.2%。**这是候选面数变化。** 实际帧率还取决于像素填充、透明排序、动画和设备。这个优化也不会按相同比例缩小 JSON、HTML 或显存占用。

## 五、群系与维度地形兜底

群系与维度预览由 [WorldCapture](../common/src/main/java/io/github/zgxhzhr/meowarchive/exporter/structure/WorldCapture.java)、[TerrainPreview](../common/src/main/java/io/github/zgxhzhr/meowarchive/exporter/structure/TerrainPreview.java) 和 [TerrainReference](../common/src/main/java/io/github/zgxhzhr/meowarchive/exporter/structure/TerrainReference.java) 生成地形切片；来源写入 `<命名空间>_biomes.jsonl`、`<命名空间>_dimensions.jsonl` 每行的 `data.meta.terrainSource`，预览页显示“切片来源”。

| 字段 | 含义 |
| --- | --- |
| `terrainSource.mode` | `world` 实际维度切片，`normal` 原版主世界类型采样维度，`mirror` 镜像维度采样，`fixed` 指定群系固定生成，`noise` 按维度噪声设置在内存重建，`reference` 按群系定义生成的参考地形，`empty` 仅导出定义、没有地形 |
| `terrainSource.label` | 预览页显示的中文来源说明 |
| `terrainSource.dimension` | 采样或重建所用维度，能确定时写入 |
| `terrainSource.x` / `z` | 实际切片所在区块坐标，能确定时写入 |

实际维度采样失败时 `data.meta.terrain` 记录原因；即使之后由内存生成或参考图补出切片，该原因仍保留。兜底顺序如下。

1. 群系优先扫描实际维度；未找到目标群系时再尝试原版主世界类型采样维度 `meowarchive:meow_terrain_normal` 及镜像维度。仍无可用地表时，按目标群系在内存生成噪声与地表（`fixed`）；失败再按群系定义的特征生成参考地形（`reference`）；最后回退 `empty` 仅定义。超平坦存档同样适用。
2. 维度列表合并维度注册表、存档维度表与服务端已加载维度，按 ID 去重并排除 `meowarchive` 内部采样维度。切片取自目标维度的 2×2 区块；维度未加载或未取得地表时保留定义与维度类型。噪声维度按原群系源与噪声设置在内存重建（`noise`），失败回退参考地形；非噪声生成器或无可用地表时回退 `empty`。
3. 内存生成只在内存 `ProtoChunk` 上运行噪声与地表阶段，不写入存档；生成时屏蔽结构起始，不执行全部装饰和模组事件。默认方块与流体均为空气的纯虚空维度不会补出地形。实际维度采样、主世界采样、镜像采样、指定群系、维度噪声与参考图的 `mode` 分别为 `world`、`normal`、`mirror`、`fixed`、`noise`、`reference`；仅定义时为 `empty`。

为发现按维度注入的群系和稀有群系，实际维度扫描之后还会对候选维度执行广域补扫；`FixedBiomeSource`、`MultiNoiseBiomeSource`、`TheEndBiomeSource` 等已知原版源在可能群系不含目标时跳过，自定义群系源按需补扫。

## 回归检查

在仓库根目录使用对应 JDK，按需去掉 `--offline`。

```powershell
.\build-offline.ps1 26.2
Push-Location 26.2
try {
    .\gradlew.bat --offline :common:test
    node common/src/test/js/structure-faces.test.cjs
    node common/src/test/js/structure-motion.test.cjs
} finally {
    Pop-Location
}
```

定位单个测试类时可加 `--tests '*StructureResourcesTest'` 等参数。

| 检查 | 通过条件 |
| --- | --- |
| [TemplateSnapshotTest](../common/src/test/java/io/github/zgxhzhr/meowarchive/exporter/structure/TemplateSnapshotTest.java) | 原版沉船无需放置即可取块。旋转后楼梯、拼图、画作方向与位置正确。覆盖格子时旧方块实体被清除。超过临时世界高度的合法模板可合成 |
| [StructureResourcesTest](../common/src/test/java/io/github/zgxhzhr/meowarchive/exporter/structure/StructureResourcesTest.java) | 注册表与数据包定义取并集且不重复；起始池模板跟随；未注册结构从空起始板继续拼出塔楼，`templateSource` 记录 `unregistered`、`registered:false`、`conditions`、`template` 与 `templates` |
| [TerrainPreviewTest](../common/src/test/java/io/github/zgxhzhr/meowarchive/exporter/structure/TerrainPreviewTest.java) | 主世界类型采样维度使用原版主世界类型与多噪声群系源；指定群系内存切片得到对应地表且无上一群系残留；纯虚空不补地形；参考地形按群系地表规则生成且种子稳定 |
| [WorldCaptureTest](../common/src/test/java/io/github/zgxhzhr/meowarchive/exporter/structure/WorldCaptureTest.java) | 合并已加载与已定义维度并去重、排除镜像；只对未知群系源或明确包含目标的来源执行广域补扫 |
| [StructureSpritesTest](../common/src/test/java/io/github/zgxhzhr/meowarchive/exporter/structure/StructureSpritesTest.java) | 独立像素副本保留 ARGB，分帧边界和画作路径正确 |
| [结构面测试](../common/src/test/js/structure-faces.test.cjs) | 检查成对面、透明外壳、切层封顶和非零实心状态索引 |
| [动态预览测试](../common/src/test/js/structure-motion.test.cjs) | 流体和刷怪笼行为符合测试预期 |

本次另用本机 `nether-reactor-1.3.2.jar` 内的 `data/nether_reactor/structure/nether_spire.nbt` 进行一次独立样例验证。读取真实 NBT，在测试环境用原版调色板模拟只读接口，用原版资源合成 JSON 和 HTML，再执行页面内的解码器，逐格比对 17 × 34 × 17 范围内的 3,019 个已记录方块，并核对剔面结果。第三方模组和临时测试脚本没有随仓库提交。常规测试用原版资源即可运行。

### 发布前仍需游戏内验证

1. 在 Fabric、NeoForge 分别载入，确认三个只读接口生效。JUnit 不会自动执行加载器的 Mixin 注入。检查同一结构在默认资源包及换色资源包中的外观。
2. 依次导出高建筑 A、较矮建筑 B、再导出 A。检查 B 的高度、角落、实体和箱子数据。对同一模板比较两次快照时固定资源包和模板选择，世界生成的随机内容另行判断。
3. 对比带自定义处理器的拼图建筑和原版建筑。检查 `templateSource`、`resourcesOnly`、`missingModels`，记录哪些差异来自未执行的运行时代码。
4. 分别检查透明冰、花草、画、含水楼梯、气泡柱和刷怪笼。切换透视、剖切、暂停动画及自由视角，验证封顶、拾取和透明排序。
5. 用相同设备、视角、分辨率和动画状态记录加载时间、峰值内存与帧时间。移植到旧版本前，先核对模板字段、映射、图集 API 和打包任务。
6. 导出仅存在于数据包、条件未满足的结构，检查 `templateSource.registered`、索引页“未注册，仅模板预览”以及塔楼等子件是否可见；启用依赖后同一 ID 应改走注册结构路径。
7. 在超平坦存档导出依赖地表的群系与未加载的噪声维度，检查 `data.meta.terrainSource.mode` 与 `label` 是否符合上表，以及预览页“切片来源”显示是否正确。
