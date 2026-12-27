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
- 结构按 `worldgen/structure` 注册名归属；附属模组通过数据包覆盖或 mixin 替换/改造前置结构时，结构仍归在前置模组下，不会出现在附属模组目录。
- 整体结构按注册表和当前数据包中的 `worldgen/structure/*.json` 取并集。同一 ID 只处理一次。条件未满足时也会尝试读取模板，详情见下文。

## 条件结构与拼图预览

### 读取顺序

1. 已注册的结构优先使用游戏生成和放置的结果。放置失败时先沿用游戏已经算好的部件位置和旋转，再尝试同名模板和起始池。
2. 对于只存在于资源文件中的定义，从 `start_pool` 读取内联池或对应的 `worldgen/template_pool/<路径>.json`。依次尝试池中带 `location` 的模板，最后再试与结构同名的模板。使用当前资源包优先级，不修改注册表，也不会在存档中生成被条件禁用的建筑。
3. 需要从单个起始模板推算布局时，按定义的 `size` 逐层查找拼图块引用的池。用原版 `JigsawBlock.canAttach` 判断连接方向和名称，按连接点计算子件旋转与偏移，检查包围盒冲突后再合成。旧式模板的空气不覆盖已有方块。多个候选按文件顺序尝试，每个连接最多接一个。
4. 合成仍受 3200 万格体积限制。推算布局最多展开 20 层、128 个模板，连接和候选共用 4096 次尝试预算。拼接失败时仍尝试单独读取起始模板。只有空气和连接块且没有可导出实体的空模板不算成功。采集失败的条目保留空内容占位并记录日志。

### 如何判断精度

查看 JSONL 每行的 `structure.templateSource`。索引页会给未注册的预览加上“未注册，仅模板预览”。消费端统计当前实例实际启用的结构时，应排除 `registered: false` 以及空占位行。

| 字段 | 含义 |
|---|---|
| `mode` | `pieces` 沿用游戏布局，`sameName` 同名模板，`startPool` 注册结构起始池，`unregistered` 仅资源定义，`template` 裸模板 |
| `template` / `templates` | 可识别时记录起始模板 ID，以及实际参与合成的模板数。结构条目的 `registerName` 不随模板路径变化 |
| `registered` / `conditions` | 未注册时写入 `false`。若定义包含 `neoforge:conditions`，原样记录供排查。未注册也可能有其他原因 |
| `unresolvedPieces` | 沿用游戏布局或起始池回退时未读取的部件数（`pieces` / `startPool` 路径）。非模板的代码生成部件、缺失模板、模板读取或池元素解析失败都会计入；即使为零，也不能证明处理器已完整执行 |
| `unresolvedConnections` | 尝试拼接时未匹配的连接数，可能包括可留空的装饰、反向连接或重叠位置，不能直接当作缺失建筑数量 |
| `truncated` / `assemblyFailed` | 达到部件或尝试预算时标记前者。拼接出错，退回单个起始模板时标记后者 |

资源预览无法执行任意模组的地形适配、随机权重和自定义处理器，缺少依赖提供的方块或实体时也无法还原其外观。即使所有连接都能匹配，仍需在依赖齐全的游戏中对照确认。

### 样例检查

`touhou_little_maid_spell` 的 1.21.1 NeoForge 版 `1.9.3-alpha.1` 含 21 个结构定义、46 个模板池和 94 个 NBT 模板。池和模板会被多个部件引用，不能按文件数推算独立建筑数。原实例导出的 8 个 ID 与无条件定义完全一致，剩下 13 个分布如下。

| 加载条件 | 数量 | 示例 |
|---|---:|---|
| `irons_spellbooks` | 9 | `elven_realm`、`enchantress_footsteps_outpost` |
| `goety` | 3 | `yin_yang_altar`、`enchantress_footsteps_graveyard`、`enchantress_footsteps_oasis` |
| `youkaishomecoming` 或 `youkaisfeasts` | 1 | `fairy_maid_cafe` |

离线检查使用该 JAR 的定义和模板、原版方块注册表与原版模板资源，强制走资源读取路径。21 个定义都得到非空方块快照。前哨站的 `base_plate` 只有空气和连接块，必须继续找到塔楼。另两个原来只有起始件的 `hidden_retreat` 和 `starfall_garden` 分别拼出 9 和 12 个模板。此检查不覆盖游戏内实体、模型烘焙和最终 HTML 渲染。

回归时运行 `./gradlew :common:test --tests '*StructureResourcesTest'`。测试使用原版前哨站模板和构造的条件定义，无需第三方 JAR。再用游戏内整体导出检查结构 ID 唯一、未注册标记、塔楼是否可见，以及启用依赖后同一 ID 是否优先走注册结构路径。
