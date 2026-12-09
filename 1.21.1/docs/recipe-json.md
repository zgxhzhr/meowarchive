# 配方导出 JSON 字段说明

本文说明喵呜档案导出机产出的配方文件格式。面向**下游消费方**（站点导入、数据校验、二次处理）。

## 文件位置

```
<outputDir>/<命名空间>/<命名空间>_recipes.json
<outputDir>/<命名空间>/<命名空间>_recipes_preview.html   （人工检查用，不是数据源）
```

`outputDir` 默认 `meowarchive-export`，可在 `config/meowarchive.json` 修改。

## 格式

**JSONL**：一行一个 JSON 对象，一行就是一条配方。不是 JSON 数组，逐行解析即可。

- 行内键顺序固定，便于 diff 与人工抽查
- 空值和"不适用"字段**整个省略**，不写 `null`、不写空串（例外见各字段说明）
- 编码 UTF-8

## 顶层字段

| 字段 | 类型 | 说明 |
|---|---|---|
| `kind` | string | 恒为 `"recipe"`，与物品/实体文件区分 |
| `targets` | string[] | 本条配方命中了目标命名空间的哪些物品（排序去重），供站点按物品归档 |
| `recipeId` | string | 稳定 id，格式 `类别uid#内容签名前8位`，见下 |
| `shapeless` | boolean | 有序/无序，`null` 时不写 |
| `machine` | object | 合成机器，见下 |
| `outputs` | object[] | 产出，见下 |
| `inputs` | object[] | 输入，见下 |
| `slots` | object[] | 画面上的槽位几何 + 该槽里的物品，见下 |
| `texts` | object[] | 类别自己画上去的文字（如"20%"、"EU/t"） |
| `background` | string | 干净底图（不含物品）的资产键 |
| `backgroundData` | string | `inline` 布局下的底图 base64（PNG） |
| `preview` | string | 物品图层的资产键（完整图 − 底图） |
| `previewData` | string | `inline` 布局下的物品图层 base64 |
| `processingTime` | int | 加工时间（ticks），仅在 >0 且来自 `raw` |
| `cookingTime` | int | 烹饪时间（ticks），同上 |
| `experience` | float | 经验值，同上 |
| `group` | string | 配方分组 |
| `category` | string | 配方子分类（`building`/`misc` 等） |
| `conditions` | string[] | 加载条件原文（`neoforge:conditions`） |
| `pattern` | string[] | 有序配方的排布行 |
| `key` | object | 有序配方的符号 → 物品映射 |
| `keepHeldItem` | boolean | 不消耗手持物时为 `true` |
| `ammo` | string[] | 弹药类配方的弹药 |
| `raw` | object | **配方原文 JSON**，见下 |
| `hidden` | boolean | 是否被助手模组隐藏 |
| `displayedBy` | string | 展示来源：`jei` / `rei` / `none` |
| `alsoDisplayedBy` | string[] | 除主类别外还收录它的类别 |
| `source` | object | `{ "provider": "jei", "providerVersion": "19.76.1.9999" }` |

### `recipeId`

```
类别 uid + "#" + 内容签名前 8 位
minecraft:crafting#83cb10b3
touhou_little_maid:altar#098f90f6
create:mixing#1a2b3c4d
```

- 前缀是**配方类别**（哪个机器/合成逻辑），不是产物命名空间
- 后缀由输入输出内容哈希而来，**同一配方跨运行稳定**，可用于增量对比
- 不保证全局唯一：两条内容完全相同的配方会得到同一个 id（这通常也正是"同一个配方"）

## `machine`

| 字段 | 类型 | 说明 |
|---|---|---|
| `categoryId` | string | 类别 uid，如 `touhou_little_maid:altar` |
| `name` | string | 类别标题（游戏当前语言） |
| `englishName` | string | 英文标题；类别标题只有一份本地化，通常是空 |
| `namespace` | string | 类别所属命名空间，用来判断机器归属 |
| `modName` | string | 模组显示名，如 `Touhou Little Maid` |
| `source` | string | `vanilla`（namespace 为 `minecraft`）或 `mod` |
| `icon` / `iconData` | string | 机器图标资产键 / base64 |
| `catalysts` | string[] | 该配方可在哪些方块/机器上做（物品 id，排序） |

`catalysts` 来自助手模组注册的催化物列表；为空表示该类别没有注册催化物。

## `outputs[]`

| 字段 | 类型 | 说明 |
|---|---|---|
| `registerName` | string | 物品注册名；流体产出时为空串 |
| `name` | string | 当前语言名；流体产出时是流体 id |
| `englishName` | string | 英文名，规则见文末"取名规则" |
| `count` | int | 数量 |
| `fluid` | string | 流体 id（如 `create:potion`），仅流体产出 |
| `amount` | int | 流体数量（mB），仅流体产出 |
| `chance` | double | 产出概率 0–1；**等于 1 时省略**，出现即表示可能失败 |
| `weight` | double | 权重，仅 >0 时写出 |
| `chanceText` | string | 概率的原始展示文本（如 `20%`），来自类别绘制 |
| `expandedFromTag` | string | 若该产出由标签展开而来，记录原标签 |
| `icon32` / `icon32Data` | string | 32×32 图标资产键 / base64 |
| `icon128` / `icon128Data` | string | 128×128 图标 |

**概率语义**：`chance` 缺省表示"必然产出"。看到 `"chance": 0.25` 就是 25% 概率，不能当作必得。

## `inputs[]`

公共字段：`slot`（对应 `slots[].index`，可选）、`kind`、`icon32`。

`kind` 决定后续字段：

| kind | 额外字段 | 含义 |
|---|---|---|
| `item` | `registerName`、`name`、`englishName`、`count`、`itemTags` | 具体物品 |
| `tag` | `tag`、`count`、`candidates` | 矿物词典/标签，`candidates` 是展开后的全部候选物品 id |
| `any` | `count`、`candidates` | 多选一但无标签，候选来自 `candidates` |
| `fluid` | `fluid`、`amount` | 流体输入 |
| `energy` | `amount`、`unit` | 能量输入（如 `EU`） |

`tag` / `any` 型**不写** `registerName`/`name`/`englishName`——它代表一组可能，写单个物品名会误导。

## `slots[]`

槽位是独立单元，自带"这个格子里是什么"：

| 字段 | 类型 | 说明 |
|---|---|---|
| `role` | string | `INPUT` / `OUTPUT` / `CATALYST` / `RENDER_ONLY` |
| `index` | int | 槽位序号，`inputs[].slot` 引用它 |
| `x` / `y` | int | 相对底图左上角的像素坐标 |
| `w` / `h` | int | 槽位像素尺寸 |
| `item` | string | 该槽物品 id（流体槽为流体 id），空槽不写 |
| `name` | string | 显示名 |
| `count` | int | 数量 |
| `icon` | string | 该槽图标资产键（当前版本通常为空，见"已知限制"） |

坐标与图片**同一像素空间**：`x/y` 直接可用于在 `background` 上定位，不需要再乘缩放。

## `texts[]`

| 字段 | 说明 |
|---|---|
| `text` | 文字内容，如 `总灵魂消耗: 2000`、`仪式时间: 10 sec` |
| `x` / `y` | 相对底图的像素坐标（文字左下角起点） |

类别自己画的文字（概率、耗时、消耗等）在导出期被**拦截**：内容与坐标记进这里，
同时不再画到图上，所以 `background` 是真正干净的底板。

实现方式：导出时换用 `GuiGraphics` 子类，覆盖 `drawString`/`drawCenteredString`。
只要类别使用传入的 graphics 绘制（第三方模组通常如此），文字都会被捕获——
不需要 mixin，也不依赖 JEI 自己的文字类。

## 图片字段

- `background`：**干净底图**，只有底板/箭头/格子框，没有物品
- `preview`：**物品图层**，等于"完整图 − 底图"，四周透明

把两者按左上角对齐叠加，得到的画面就是游戏内该配方原位渲染的结果。这也是本格式解决"物品与格子错位"的方式：不依赖坐标摆放，靠像素差合成。

`inline` 布局把图片 base64 直接写进每一行（字段名加 `Data` 后缀），文件较大但自包含；`sidecar` 布局把图片放进单独的资产文件，行内只留资产键。

## `raw`

配方**原文 JSON**，来自数据包文件本身（`data/<ns>/recipe(s)/<path>.json`），因此包含该类配方的全部原始字段，例如：

- `type`、`category`、`group`
- `results[].chance` / `weight`
- `processing_time`、`cookingtime`、`experience`
- `pattern`、`key`
- `neoforge:conditions`

需要"完整覆盖数据包字段"时**以 `raw` 为准**；顶层的 `processingTime`/`chance` 等是它的便捷投影。

`raw` 可能缺失：助手模组在运行时合成的配方（如铁砧附魔组合）没有数据包文件，这类配方当前**整体不导出**。

## 取名规则

- `name`：优先 `zh_cn`，缺失退回 `en_us`，两者都没有则留空
- `englishName`：只取 `en_us`，没有则留空（不回退到注册名路径）

两者都来自各模组自己的 `lang/*.json`，按命名空间懒加载并缓存。

## 已知限制

1. **非标准配方没有 `raw`**：如车万女仆的祭坛配方，其配方对象不是原版 `Recipe`、也没有对应数据包文件，只能拿到画面与槽位
2. **未注册到助手模组的类别无法导出**：如 AE2 在本整合包中没有向 JEI 注册配方类别，压印器配方无法取得
3. **类别标题没有英文**：`machine.englishName` 通常为空
4. **槽位 `icon` 当前为空**：物品位置由 `preview` 图层承载，逐槽图标不再单独渲染
5. **流体产出不写 `registerName`**：以 `fluid` 字段为准

## 字段实际填充情况（Create 全量实测，1869 条）

下面这些字段在当前实现里**始终为空/不写**，消费方不必按"有值"来设计：

| 字段 | 实测 | 原因 |
|---|---|---|
| `targets` | 0 / 1869 | 当前不使用，保留字段 |
| `shapeless` | 0 / 1869 | 有序性未从助手模组取得 |
| `slots[].icon` | 0 / 7846 | 物品位置由 `preview` 图层承载，不再逐槽出图 |
| `inputs[].icon32` | 0 / 5316 | 同上 |
| `outputs[].icon32`、`icon128` | 0 / 2198 | 同上 |
| `outputs[].chanceText` | 0 / 2198 | 概率改由数值 `chance` 表达 |
| `outputs[].expandedFromTag` | 0 / 2198 | 标签展开未启用 |
| `texts` | 0 / 1869 | 类别绘制的文字未采集 |

有值的字段（同批数据）：

| 字段 | 实测 |
|---|---|
| `raw` | 1869 / 1869 |
| `slots[].item` | 5785 / 7846（空槽无物品） |
| `outputs[].chance` | 104 条（含概率的配方） |
| `inputs` 的 `kind` | `item` 3597、`tag` 1671、`fluid` 35、`any` 13 |
| `machine.catalysts` | 有催化物的类别全部填充 |
| `shapeless` | 从 `raw.type` 推导，取到 1299 条（其中 551 条为无序） |
| `texts` | 720 条记录（Goety 全量实测） |
| `inputs[].icon32` | 13136 / 13136（Goety 全量实测） |
| `outputs[].icon32` | 1895 / 1895（Goety 全量实测） |
| `targets` | 按产出物匹配命名空间填充 |
## 示例（截断）

```json
{
  "kind": "recipe",
  "targets": [],
  "recipeId": "minecraft:crafting#83cb10b3",
  "machine": {
    "categoryId": "minecraft:crafting",
    "name": "合成",
    "namespace": "minecraft",
    "modName": "Minecraft",
    "source": "vanilla",
    "catalysts": ["minecraft:crafter", "minecraft:crafting_table"]
  },
  "outputs": [
    {"registerName": "touhou_little_maid:chair", "name": "椅子", "englishName": "Chair", "count": 1}
  ],
  "inputs": [
    {"slot": 4, "kind": "tag", "tag": "minecraft:wool", "count": 1,
     "candidates": ["minecraft:white_wool", "minecraft:orange_wool", "..."]}
  ],
  "slots": [
    {"role": "INPUT", "index": 4, "x": 21, "y": 48, "w": 48, "h": 48,
     "item": "minecraft:white_wool", "name": "白色羊毛", "count": 1}
  ],
  "texts": [],
  "background": "bg:6aa0172664f30558",
  "backgroundData": "<base64>",
  "preview": "bg:8e3657f889c6e03c",
  "previewData": "<base64>",
  "category": "misc",
  "raw": {"type": "minecraft:crafting_shapeless", "category": "misc", "...": "..."},
  "hidden": false,
  "displayedBy": "jei",
  "source": {"provider": "jei", "providerVersion": "19.76.1.9999"}
}
```



