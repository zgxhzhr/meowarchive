# 导出 JSON

物品、实体、流体文件为 JSON Lines（每行一个对象，UTF-8）；效果文件是一个缩进良好的 JSON 数组。


## Items — `<namespace>/<namespace>_items.json`

图标规则：有动画纹理时只输出一对动图（`Icon` / `IconSmall` 为 base64 动图）；没有动画时只输出一对静态图（`smallIcon` / `largeIcon` 为 PNG）；同一尺寸不会同时保留动图和静态图，重新导出会清理旧文件。

| Field | Type | Notes |
|---|---|---|
| `name` | string | `zh_cn`，缺失时回退 `en_us`；英文名在 `englishName` |
| `englishName` | string | `en_us` |
| `registerName` | string | 可直接用于 `/give` 的写法：基础物品为 `namespace:path`，变体附带 NBT / 组件（如 `ns:item{Key:"val"}` 或 `ns:item[component=value]`）；一个物品或变体占一行 |
| `type` | string | `Block` or `Item` |
| `maxStacksSize` | int | default stack size |
| `maxDurability` | int | 0 if not damageable |
| `CreativeTabName` | string | display name, `未知` if unknown |
| `OredictList` | string | `[tag1,tag2]` string form |
| `smallIcon` | string | base64 PNG 32×32; empty in JSON-only mode |
| `largeIcon` | string | base64 PNG 128×128; empty in JSON-only mode |

## Entities — `<namespace>/<namespace>_entities.json`

| Field | Type | Notes |
|---|---|---|
| `name` | string | `zh_cn`，缺失时回退 `en_us` |
| `Englishname` | string | capital `E` |
| `mod` | string | namespace |
| `registerName` | string | `namespace:path` |
| `Icon` | string | base64 PNG 128×128 |
| `IconSmall` | string | base64 PNG 32×32 |
| `iconSource` | string | `render` / empty |
| `noVisual` | bool | true when nothing rendered |
| `suspect` | bool | true when quality check failed |
| `suspectReason` | string | only when `suspect` |
| `renderer` | string | renderer class, when known |

## Effects — `<namespace>/<namespace>_effects.json` (JSON array)

该文件是一个完整的 JSON 数组，而不是每行一条。

| Field | Type | Notes |
|---|---|---|
| `name` | string | `zh_cn`，缺失时回退 `en_us`；都没有写空串 |
| `Englishname` | string | `en_us` |
| `mod` | string | namespace |
| `registerName` | string | `namespace:path` |
| `category` | string | site-facing `BUFF` / `DEBUFF` |
| `effectCategory` | string | registry `BENEFICIAL` / `HARMFUL` / `NEUTRAL` |
| `color` | int | effect color |
| `instant` | bool | instant effect |
| `Icon` | string | base64 PNG 128×128 |
| `IconSmall` | string | base64 PNG 32×32 |
| `iconSource` | string | always `sprite` |
| `iconMode` | string | always `nearest` |
| `iconColorCount` | int | actual colors in 128 icon |
| `iconExpectedColorCount` | int | colors in source texture |
| `nameSource` | string | `zh_cn` / `en_us` / `none` |
| `warnings` | array | currently empty |

Mapping to site import:

```text
name         → name
Englishname  → ename
registerName → regname
category     → category
(static)     → type: "BUFF/DEBUFF"
IconSmall    → icon32
Icon         → icon128
```

## Fluids — `<namespace>/<namespace>_fluids.json` (this project's extension)

只导出 source 流体（`fluid.isSource(defaultFluidState())` 为真的条目）。

图标规则：有动画纹理时只输出 128 / 32 一对动图；没有动画时只输出 128 / 32 一对静态 PNG；同一尺寸不会同时保留两种形态，重新导出会清理旧的 `_still` / 异形态文件。

| Field | Type | Notes |
|---|---|---|
| `name` | string | `zh_cn`，缺失时回退 `en_us`，再退回注册名转写 |
| `Englishname` | string | `en_us`，缺失时按注册名转写 |
| `mod` | string | namespace |
| `registerName` | string | `namespace:path` |
| `color` | int | 平台给出的 ARGB 着色，`-1` 表示未知；变体条目优先取变体自身 tint |
| `variant` | string | 变体标识（数据组件 SNBT，药水即 `potion_contents`）；无变体时整个字段省略 |
| `bucket` | string | 对应桶物品 id，无桶为空串 |
| `stillTexture` | string | 静止纹理 id（如 `block/water_still`），无则空串 |
| `flowingTexture` | string | 流动纹理 id（仅记录，图标使用静止贴图），无则空串 |
| `Icon` | string | 128×128；有动画纹理时为 base64 动图，否则为 base64 PNG；与 IconSmall 成对 |
| `IconSmall` | string | 32×32；与 Icon 同形态（动图或静态 PNG） |
| `iconSource` | string | `texture`（静止贴图）/ `bucket` / 空 |
| `iconMode` | string | always `nearest` |


带数据组件的流体（典型是药水）按实际外观（贴图与着色）去重，每个不同外观各出一行：注册名相同，`name` 在原名后附加变体名（如「药水（治疗）」），`variant` 记录组件 SNBT，`color` 取变体自身的 tint。没有变体的流体不写 `variant`。
## 配方 — `<namespace>/<namespace>_recipes.json`

配方为 JSONL，字段、GUI 引用的解析方式与底图资产说明见 [recipe-json.md](recipe-json.md)。

## 物品的组件变体

同一物品的不同变体各占一行。`registerName` 保留真实物品 ID，变体在其后附加可用于 `/give` 的组件参数。文件名里的变体后缀只用于区分图标。基础物品没有组件改动时只写物品 ID。

扫描先保留基础物品、创造栏分类和数据包提供的条目。搜索栏补充的物品栈先按物品和组件去重，再与该物品已导出的图标比较。仅当能编码组件、图标完整且与已有图标不同时，才新增该搜索变体。完整导出比较 32 和 128 两个尺寸，动图比较完整编码。已有分类和数据包条目即使同图也可能用途不同，仍按原规则保留。每个物品最多收集 256 个创造栏候选，包含基础物品。不会穷举任意 NBT。

## 归属与识别限制

- 物品、实体按注册名命名空间归属；附属模组复用前置注册项、往前置物品添加创造栏变体或改写前置实体实现时，导出器无法识别内容实际由哪个模组提供，这些条目会归入前置模组目录，不会出现在附属模组目录。
- 结构按 `worldgen/structure` 注册表与当前数据包 `worldgen/structure/*.json` 的并集归属，同一 ID 只处理一次；附属模组通过数据包覆盖或 mixin 替换/改造前置结构时，结构沿用原 ID 归属，不会出现在附属模组目录。
- 整体结构超过体积 / 高度上限，或既无法生成也无法取得可用模板时，写入 `<ns>_structures.jsonl` 占位行。
- 群系与维度在取不到真实地表时按分级兜底生成，来源见下文「群系与维度地形来源」；只有兜底也失败时才保留仅定义占位。

## 条件结构与拼图预览

### 读取顺序

1. 已注册的结构优先使用游戏生成和放置的结果。整体生成失败时先尝试同名模板，再按原结构的起始池尝试可解析的部件；放置失败时先沿用游戏已经算好的部件位置和旋转，再尝试同名模板和起始池。
2. 对于只存在于资源文件中的定义，从 `start_pool` 读取内联池或对应的 `worldgen/template_pool/<路径>.json`。依次尝试池中带 `location` 的模板，最后再试与结构同名的模板。使用当前资源包优先级，不修改注册表，也不会在存档中生成被条件禁用的建筑。
3. 需要从单个起始模板推算布局时，按定义的 `size` 逐层查找拼图块引用的池。用原版 `JigsawBlock.canAttach` 判断连接方向和名称，按连接点计算子件旋转与偏移，检查包围盒冲突后再合成。旧式模板的空气不覆盖已有方块。多个候选按文件顺序尝试，每个连接最多接一个。
4. 合成仍受 3200 万格体积限制。推算布局最多展开 20 层、128 个模板，连接和候选共用 4096 次尝试预算。拼接失败时仍尝试单独读取起始模板。只有空气和连接块且没有可导出实体的空模板不算成功。采集失败的条目保留空内容占位并记录日志。

### 如何判断精度

查看 JSONL 每行的 `structure.templateSource`。目录索引页会给未注册的预览加上“未注册，仅模板预览”。消费端统计当前实例实际启用的结构时，应排除 `registered: false` 以及空占位行。

| 字段 | 含义 |
|---|---|
| `mode` | `pieces` 沿用游戏布局，`sameName` 同名模板，`startPool` 起始池模板（已注册结构回退或合成），`unregistered` 仅资源定义，`template` 裸模板 |
| `template` / `templates` | 可识别时记录起始模板 ID，以及实际参与合成的模板数。结构条目的 `registerName` 不随模板路径变化 |
| `registered` / `conditions` | 未注册时写入 `false`。若定义包含 `neoforge:conditions`，原样记录供排查。未注册也可能有其他原因 |
| `unresolvedPieces` / `unresolvedConnections` | 沿用游戏部件布局时，前者记录未读取的部件数；沿拼图连接块合成时，后者记录未匹配的连接数，可能包括可留空的装饰、反向连接或重叠位置，不能直接当作缺失建筑数量 |
| `truncated` / `assemblyFailed` | 达到部件或尝试预算时标记前者。拼接出错，退回单个起始模板时标记后者 |

资源预览无法执行任意模组的地形适配、随机权重和自定义处理器，缺少依赖提供的方块或实体时也无法还原其外观。即使所有连接都能匹配，仍需在依赖齐全的游戏中对照确认。

### 回归

在版本目录运行：

```powershell
.\gradlew.bat :fabric:test --offline --tests '*StructureResourcesTest'
```

Linux / macOS 将 `.\gradlew.bat` 换成 `./gradlew`。测试使用原版前哨站模板与构造的条件定义，验证并集去重、模板池资源读取、空底板沿拼图连接块拼出塔楼以及 `templateSource` 字段，无需第三方 JAR。完整测试用 `.\gradlew.bat :fabric:test --offline`。

## 群系与维度地形来源

群系与维度预览的 `data.meta.terrainSource` 记录实际采用的切片来源。未取得真实地表时，`data.meta.terrain` 记录原因（群系为 `未在采样维度里找到该群系` 或 `已定位群系，未取得真实地表`；维度为 `该维度未加载` 或 `未取得该维度的真实地表`），随后继续分级兜底。`terrainSource` 字段如下：

| 字段 | 含义 |
|---|---|
| `mode` | 切片来源，取值见下表 |
| `label` | 中文来源说明，用于目录索引页后缀与预览页的“切片来源”；`empty` 时条目按无地形样本显示，不展示本字段 |
| `dimension` | 实际采样维度 ID，或内存生成 / 参考图所用噪声配置的来源维度 ID；`fixed` / `reference` 使用预设噪声设置（未找到带噪声生成器的采样维度）时以及 `empty` 时省略 |
| `x` / `z` | 地形切片起始方块坐标（按区块对齐）；实际切片（`world` / `normal` / `mirror`）和内存生成的地形（`fixed` / `noise`）写入，`reference` 与 `empty` 省略 |

| `mode` | 含义 |
|---|---|
| `world` | 取自目标维度自身的 2×2 区块真实地表 |
| `normal` | 取自原版主世界类型的独立采样维度 `meowarchive:meow_terrain_normal` |
| `mirror` | 取自原版镜像采样维度 |
| `fixed` | 按目标群系在内存中固定群系源生成噪声与地表 |
| `noise` | 按维度原群系源与噪声设置在内存中重建 |
| `reference` | 按群系定义（地表规则与植被特征）合成参考地形 |
| `empty` | 仅导出定义与元数据，没有地形 |

例如 `{"mode":"world","label":"实际维度采样","dimension":"minecraft:overworld","x":0,"z":0}`。预览页在非 `terrainMissing` 时显示“切片来源”（`label` 加可选 `dimension`），并跳过通用元数据循环中的重复展示；`empty` 伴随 `terrainMissing: true`，预览页只显示“没有取到切片，只有定义”。目录索引页在非无地形样本条目后追加 ` · <label>`。

兜底顺序：群系先扫实际维度，再扫原版主世界类型采样维度与镜像；广域补扫跳过明确不含目标群系的已知群系源（`FixedBiomeSource`、`MultiNoiseBiomeSource`、`TheEndBiomeSource`），模组维度只在群系源包含目标群系时补扫。真实地表取不到时，先用目标群系在内存生成噪声与地表（`fixed`），失败再合成参考图（`reference`），仍失败则仅定义（`empty`）。维度先取实际维度，未加载或未取得地表时，对噪声维度按其群系源与噪声设置在内存重建（`noise`），失败再按群系定义合成参考图（`reference`），仍失败则仅定义（`empty`）。内存重建不执行全部装饰和模组事件；默认方块与流体均为空气的虚空维度不会凭空生成主世界草地。
