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

1.17.1 的物品外观仍可能由 NBT 决定，但当前**只导出默认 ItemStack**，不展开 NBT 变体。

## 归属与识别限制

- 物品、实体按注册名命名空间归属；附属模组复用前置注册项、往前置物品添加创造栏变体或改写前置实体实现时，导出器无法识别内容实际由哪个模组提供，这些条目会归入前置模组目录，不会出现在附属模组目录。
- 结构按 `worldgen/structure` 注册名归属；附属模组通过数据包覆盖或 mixin 替换/改造前置结构时，结构仍归在前置模组下，不会出现在附属模组目录。
- 依赖可选模组或运行时条件才注入的结构，条件不满足时不会展开，只会写入占位行；超过体积 / 高度上限的结构也会跳过并写入占位行。
