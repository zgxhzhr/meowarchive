# 配方导出 JSON 字段说明（1.19.3）

本文说明喵呜档案导出机在 1.19.3 上产出的配方文件格式。字段语义与 1.21.1 一致，差异集中在
**流体变体**与**画面捕获 API**，见文末「本版本差异」。

## 文件位置

```
<outputDir>/<命名空间>/<命名空间>_recipes.json
<outputDir>/<命名空间>/<命名空间>_guis.json             （GUI 底图与画面变体）
<outputDir>/<命名空间>/guis/<hash>.png|webp|gif              （底图文件，由 guis.json 引用）
<outputDir>/<命名空间>/<命名空间>_animated-report.txt   （底图动图判定明细）
<outputDir>/<命名空间>/<命名空间>_recipes_preview.html  （人工检查用，不是数据源）
```

`outputDir` 默认 `meowarchive-export`，可在 `config/meowarchive.json` 修改。

## 格式

**JSONL**：一行一个 JSON 对象，一行一条配方，逐行解析即可。

- 行内键顺序固定，便于 diff 与人工抽查
- 「不适用」的可选字段（如 `shapeless`、`variant`、`backgroundAnim`）整个省略，不写 `null`
- 编码 UTF-8

## 顶层字段

| 字段 | 类型 | 说明 |
|---|---|---|
| `kind` | string | 恒为 `"recipe"` |
| `targets` | string[] | 本条配方命中的目标物品（排序去重） |
| `recipeId` | string | 提供方给出的配方 id，格式 `类别uid#内容签名前8位` |
| `stableKey` | string | 与注册顺序无关的稳定键，`rk:` + 12 位哈希 |
| `type` | string | 配方类型 id（如 `minecraft:crafting_shaped`），缺失不写 |
| `shapeless` | boolean | 有序/无序，判定不出时省略 |
| `machine` | object | 合成机器，见下 |
| `outputs` | object[] | 产出，见下 |
| `inputs` | object[] | 输入，见下 |
| `slots` | object[] | 槽位几何 + 该槽物品；出现 `gui` 时省略 |
| `texts` | object[] | 类别自己画的文字（如「20%」） |
| `background` | string | 干净底图资产键 |
| `backgroundAnim` / `backgroundFrames` | string / int | 底图动图键与帧数，仅动图底图 |
| `gui` | string | 所属 GUI 语义 id；出现时不写 `slots` |
| `textLayer` / `textLayerData` | string | 文字层资产键 / 内联 base64 |
| `processingTime` / `cookingTime` / `experience` | int / int / float | 加工时间、烹饪时间、经验，来自 `raw` |
| `group` / `category` | string | 配方分组与子分类 |
| `conditions` | string[] | 加载条件原文（`forge:conditions`） |
| `pattern` / `key` | string[] / object | 有序配方的排布与符号映射 |
| `raw` | object | 配方原文 JSON |
| `hidden` | boolean | 是否被提供方隐藏 |
| `displayedBy` | string | `jei` / `rei` / `none` |
| `alsoDisplayedBy` | string[] | 除主类别外还收录它的类别 |
| `source` | object | `{ "provider": "jei", "providerVersion": "…" }` |

### `recipeId` 与 `stableKey`

`recipeId` 是「类别 uid + `#` + 内容签名前 8 位」，前缀是**配方类别**而不是产物命名空间；
它不保证全局唯一（两条内容相同的配方会得到同一个 id，通常也正是同一条配方）。
**跨运行比对请用 `stableKey`**：由「配方类型 + 排序后的输入/产出 + 规范化的 `raw`」派生。

1.19.3 的配方原文条件键是 `forge:conditions`（1.21.1 是 `neoforge:conditions`），`raw` 与 `conditions` 都按本版本原样保留。

## `machine`

| 字段 | 类型 | 说明 |
|---|---|---|
| `categoryId` | string | 类别 uid |
| `name` | string | 类别标题（游戏当前语言） |
| `englishName` | string | 英文标题，通常为空 |
| `namespace` | string | 类别所属命名空间 |
| `modName` | string | 模组显示名 |
| `source` | string | `vanilla`（namespace 为 `minecraft`）或 `mod` |
| `icon` / `iconData` | string | 机器图标，当前通常为空 |
| `catalysts` | string[] | 该配方可在哪些方块/机器上做（物品 id，排序） |

## `outputs[]`

| 字段 | 类型 | 说明 |
|---|---|---|
| `registerName` | string | 物品注册名；流体产出时为空串 |
| `name` / `englishName` | string | 显示名 / 英文名 |
| `count` | int | 数量 |
| `fluid` / `amount` | string / int | 流体 id 与数量（mB），仅流体产出 |
| `variant` | string | 流体变体标识，仅带变体的流体产出，见文末 |
| `chance` / `weight` | double | 概率与权重；概率等于 1 时省略 |
| `expandedFromTag` | string | 由标签展开而来时记录原标签 |
| `icon32` / `icon32Data` | string | 32×32 图标键 / base64 |

## `inputs[]`

公共字段：`slot`、`kind`、`icon32`。`kind` 决定额外字段：

| kind | 额外字段 | 含义 |
|---|---|---|
| `item` | `registerName`、`name`、`englishName`、`count`、`itemTags` | 具体物品 |
| `tag` | `tag`、`count`、`candidates` | 标签输入，候选全量展开 |
| `any` | `count`、`candidates` | 多选一但无标签 |
| `fluid` | `fluid`、`amount`、`variant` | 流体输入 |
| `energy` | `amount`、`unit` | 能量输入 |

`itemTags`（该物品自身带的标签）与 `tag`（槽位接受整个标签）是两件事，不能混。

## `slots[]` / `texts[]` / 图片字段

- 槽位几何按布局归并到 `<ns>_guis.json`；出现 `gui` 的配方行不再写 `slots`
- `texts[]` 记录类别自绘文字与相对底图的坐标
- `background` 是不含物品与文字的干净底图；`textLayer` 只含文字像素
- `<ns>_guis.json` 每行一个布局：`kind`、`id`、`type`、`width`/`height`、`slots`、`name`/`items`、`variants[]`（`hash`/`file`/`data`，动图另有 `animated`/`frames`）

## 取名规则

`name` 优先 `zh_cn`，缺失退回 `en_us`；`englishName` 只取 `en_us`，没有就留空（不回退到注册名）。

## 本版本差异

1. **流体 `variant` 是注册名，不是组件 SNBT**：1.19.3 没有数据组件，变体只能给出药水注册名（如 `minecraft:healing`），`inputs[]`/`outputs[]` 的 `variant` 都遵循这一点。
2. **药水流体依赖第三方模组**：只在流体注册名为 `*:potion` 且探测到 Create 的药水流体工厂时才展开变体；探测不到就是空列表（有 `FVARIANT` 日志），不伪造。
3. **画面捕获用 `PoseStack`**：类别重放的签名是 `paint(PoseStack)`，提供方需按本版本 API 适配；`slots[]`/`texts[]` 仍由捕获得到。
4. **`machine.englishName` 通常为空**：类别标题只有一份本地化，与 1.21.1 相同。

## 已知限制

- 未注册到提供方的类别无法导出（提供方不认得的机器整块缺失）。
- 非标准配方没有 `raw`，只能拿到画面与槽位。
- `hidden` 目前恒为 `false`。
- 流体产出不写 `registerName`，以 `fluid` 为准。
