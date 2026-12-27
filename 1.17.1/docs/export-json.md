# 导出 JSON（1.17.1）

物品、实体、流体文件为 JSON Lines（每行一个对象，UTF-8）；效果文件是一个缩进良好的 JSON 数组。

## Items — `<namespace>/<namespace>_items.json`

图标规则：有动画纹理时只输出一对动图（`Icon` / `IconSmall` 为 base64 动图）；没有动画时只输出一对静态图（`smallIcon` / `largeIcon` 为 PNG）；同一尺寸不会同时保留动图和静态图，重新导出会清理旧文件。

| 字段 | 类型 | 说明 |
|---|---|---|
| `name` | string | `zh_cn`，缺失时回退 `en_us` |
| `englishName` | string | `en_us` |
| `registerName` | string | 可直接用于 `/give` 的写法：基础物品为 `namespace:path`，变体附带 NBT / 组件（如 `ns:item{Key:"val"}` 或 `ns:item[component=value]`）；一个物品或变体占一行 |
| `type` | string | `Block` 或 `Item` |
| `maxStacksSize` | int | 默认堆叠上限 |
| `maxDurability` | int | 不可损坏时为 0 |
| `CreativeTabName` | string | 创造模式页显示名，未知为 `未知` |
| `OredictList` | string | `[tag1,tag2]` 字符串形式 |
| `smallIcon` | string | base64 PNG 32×32；只导 JSON 模式也为空时说明未渲染 |
| `largeIcon` | string | base64 PNG 128×128 |

## Entities — `<namespace>/<namespace>_entities.json`

| 字段 | 类型 | 说明 |
|---|---|---|
| `name` / `Englishname` | string | `zh_cn`（缺失回退 `en_us`）/ `en_us` |
| `mod` | string | 命名空间 |
| `registerName` | string | `namespace:path` |
| `Icon` / `IconSmall` | string | base64 PNG 128×128 / 32×32 |
| `iconSource` | string | `render` / 空 |
| `noVisual` | bool | 什么都没渲染出来时为 true |
| `suspect` / `suspectReason` | bool / string | 质量检查未通过时标记 |
| `renderer` | string | 渲染器类名（已知时） |

## Effects — `<namespace>/<namespace>_effects.json`（JSON 数组）

该文件是完整 JSON 数组，不是每行一条。

| 字段 | 类型 | 说明 |
|---|---|---|
| `name` / `Englishname` | string | 中文名（缺失回退英文）/ 英文名 |
| `mod` / `registerName` | string | 命名空间 / 注册名 |
| `category` | string | 面向站点的 `BUFF` / `DEBUFF` |
| `effectCategory` | string | 注册表的 `BENEFICIAL` / `HARMFUL` / `NEUTRAL` |
| `color` / `instant` | int / bool | 效果颜色 / 是否瞬时 |
| `Icon` / `IconSmall` | string | base64 PNG 128×128 / 32×32 |
| `iconSource` / `iconMode` | string | 恒为 `sprite` / `nearest` |
| `iconColorCount` / `iconExpectedColorCount` | int | 图标实际颜色数 / 源贴图颜色数 |
| `nameSource` | string | `zh_cn` / `en_us` / `none` |
| `warnings` | array | 目前为空 |

## Fluids — `<namespace>/<namespace>_fluids.json`

只导出 source 流体（`fluid.isSource(defaultFluidState())` 为真的条目）。

图标规则：有动画纹理时只输出 128 / 32 一对动图；没有动画时只输出 128 / 32 一对静态 PNG；同一尺寸不会同时保留两种形态，重新导出会清理旧的 `_still` / 异形态文件。

| 字段 | 类型 | 说明 |
|---|---|---|
| `name` / `Englishname` | string | 中文名（缺失回退英文）/ 英文名 |
| `mod` / `registerName` | string | 命名空间 / 注册名 |
| `color` | int | 平台给出的 ARGB 着色，`-1` 表示未知；变体条目优先取变体自身 tint |
| `variant` | string | 变体标识；1.17.1 没有数据组件，写药水注册名（如 `minecraft:healing`），无变体时整个字段省略 |
| `bucket` | string | 对应桶物品 id，无桶为空串 |
| `stillTexture` / `flowingTexture` | string | 静止 / 流动纹理 id |
| `Icon` / `IconSmall` | string | base64 PNG 128×128 / 32×32（单面静止贴图） |
| `iconSource` | string | `texture` / `bucket` / 空 |
| `iconMode` | string | 恒为 `nearest` |

带变体的流体（典型是 Create 的药水流体）按变体各出一行：注册名相同，`name` 在原名后附加变体名
（如「药水（治疗）」），`variant` 记录变体标识，`color` 取变体自身的 tint。
**本版本没有数据组件，变体只在能探测到第三方流体工厂时才有**；探测不到就不展开，不写假数据。
## 配方 — `<namespace>/<namespace>_recipes.json`

JSONL，字段、GUI 引用与底图资产说明见 [`recipe-json.md`](recipe-json.md)，设计说明见
[`recipe-export.md`](recipe-export.md)。

## 物品的 NBT 变体

同一物品的不同变体各占一行。`registerName` 使用真实物品 ID 和原栈的非空 NBT（`mod:item{SNBT}`），可直接用于 `/give`；图标文件名中的变体后缀只用于区分图标。基础物品没有 NBT 时只写物品 ID。

扫描先保留基础物品、创造栏分类和数据包提供的条目。搜索栏补充的物品栈先按物品和 NBT 去重，再与该物品已导出的图标比较。仅当物品栈带非空 NBT、图标完整且与已有图标不同时，才新增该搜索变体。完整导出和仅 JSON 导出比较 32 和 128 两个尺寸，批量仅导图时比较所选尺寸，动图比较完整编码。手动指定的单图直接导出。原有分类、数据包以及合并来源的物品即使同图也按原规则保留。每个物品最多收集 256 个创造栏候选，含基础物品。不会穷举任意 NBT。

1.17.1 没有 `getSearchTabDisplayItems` 等搜索页展示接口，搜索栏补充项从 `CreativeModeTab.TAB_SEARCH` 的 `fillItemList` 结果中收集带 NBT 的栈；搜索页读取失败时只跳过搜索补充，不影响基础物品、创造栏分类和数据包条目。覆盖范围为搜索标签页实际列出且带非空 NBT 的物品栈；既不在创造栏分类、也不在搜索标签页列出的任意 NBT 组合不会被发现。

## 归属与识别限制

- 物品、实体按注册名命名空间归属；附属模组复用前置注册项、往前置物品添加创造栏变体或改写前置实体实现时，导出器无法识别内容实际由哪个模组提供，这些条目会归入前置模组目录，不会出现在附属模组目录。
- 结构按注册表和当前数据包中的 `worldgen/structure/*.json` 取并集归属。同一 ID 只处理一次。1.17.1 原版的结构定义与模板池由代码注册，不读取 `worldgen/structure` 与 `worldgen/template_pool` 目录；资源扫描只用于发现按新格式附带定义的数据包或模组。附属模组通过数据包覆盖或 mixin 替换/改造前置结构时，结构仍归在前置模组下，不会出现在附属模组目录。
- 依赖可选模组或运行时条件才注入的结构在注册表里不存在，只能按资源定义做模板预览；模板也不存在时写入占位行。超过体积 / 高度上限的结构同样跳过并写入占位行。
- 群系与维度地形切片在 `data.meta.terrainSource` 标注来源：`mode` 为 `world`（实际维度）/ `normal`（主世界类型采样维度）/ `mirror`（镜像维度）/ `fixed`（指定群系内存生成）/ `noise`（维度噪声内存重建）/ `reference`（按群系定义合成参考图）/ `empty`（仅定义）。`label` 为中文说明，`dimension` 与 `x`、`z` 记录采样维度与区块坐标。`meta.terrain` 仍记录未取得真实地表的原因。

## 条件结构与拼图预览

### 读取顺序

1. 已注册的结构优先使用游戏生成和放置的结果。放置失败时先沿用游戏已经算好的部件位置和旋转（`mode: pieces`）；仍无法生成时，再尝试同名模板（`sameName`）和 `JigsawConfiguration` 的起始池（`startPool`）。
2. 对于只存在于资源文件中的定义（注册表里没有对应 ID），从 `start_pool` 读取内联池或对应的 `worldgen/template_pool/<路径>.json`；资源文件不存在时回退注册表里的 `StructureTemplatePool`。依次尝试池中带 `location` 的模板，最后再试与结构同名的模板。不修改注册表，也不会在存档中生成建筑。
3. 需要从单个起始模板推算布局时，注册结构的起始池按 `JigsawConfiguration.maxDepth()`、未注册定义按 JSON 的 `size` 逐层查找拼图块引用的池。用原版 `JigsawBlock.canAttach` 判断连接方向和名称，按连接点计算子件旋转与偏移，检查包围盒冲突后再合成。旧式模板（`legacy_single_pool_element`）的空气不覆盖已有方块。多个候选按文件顺序尝试，每个连接最多接一个。
4. 合成仍受 3200 万方块体积限制。推算布局最多展开 20 层、128 个模板，连接和候选共用 4096 次尝试预算。拼接失败时仍尝试单独读取起始模板，并在 `templateSource.assemblyFailed` 标记。只有空气和连接块且没有可导出实体的空模板不算成功。采集失败的条目保留空内容占位并记录日志。

### 如何判断精度

查看 JSONL 每行的 `structure.templateSource`。索引页 `structures/index.html` 会给未注册的预览加上“未注册，仅模板预览”。消费端统计当前实例实际启用的结构时，应排除 `registered: false` 以及空占位行。

| 字段 | 含义 |
|---|---|
| `mode` | `pieces` 沿用游戏布局，`sameName` 同名模板，`startPool` 注册结构起始池，`unregistered` 仅资源定义，`template` 裸模板 |
| `template` / `templates` | 起始池或未注册预览可识别时记录实际起始模板 ID，以及实际参与合成的模板数。结构条目的 `registerName` 不随模板路径变化 |
| `registered` / `conditions` | 未注册时写入 `false`。若定义包含 `forge:conditions` 或 `neoforge:conditions`，原样记录供排查，不做条件求值；1.17.1 没有旧版条件加载器。未注册也可能有其他原因 |
| `unresolvedPieces` | 布局或起始池条目中未解析的部件数；非模板代码件、缺失模板与读取失败都会计入。即使为零，也不能证明处理器已完整执行 |
| `unresolvedConnections` | 尝试拼接时未匹配的连接数，可能包括可留空的装饰、反向连接或重叠位置，不能直接当作缺失建筑数量 |
| `truncated` / `assemblyFailed` | 达到部件或尝试预算时标记前者。拼接出错，退回单个起始模板时标记后者 |

资源预览无法执行任意模组的地形适配、随机权重和自定义处理器，缺少依赖提供的方块或实体时也无法还原其外观。即使所有连接都能匹配，仍需在依赖齐全的游戏中对照确认。

### 检查与回归

离线测试 `StructureResourcesTest` 使用原版前哨站模板（`base_plate` 与 `watchtower`）和构造的条件定义、模板池，不依赖第三方 JAR。它验证注册表与数据包定义取并集且不重复、起始池模板跟随、空起始板能继续拼出塔楼、无可用模板时如实失败，以及 `templateSource` 的 `mode`、`registered`、`conditions`、`template`、`templates` 字段。`TerrainPreviewTest` 与 `WorldCaptureTest` 覆盖主世界采样维度 JSON、群系参考地形兜底、虚空维度判定、维度去重和补扫条件。

回归时运行 `./gradlew :common:test --offline --tests '*StructureResourcesTest'`；完整测试用 `./gradlew :common:test --offline`。再用游戏内整体导出检查结构 ID 唯一、未注册标记、模板预览是否可见，以及注册结构是否优先走游戏生成路径。
