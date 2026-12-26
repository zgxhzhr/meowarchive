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

外观由数据组件决定的物品会展开为多行，行间以 `registerName` 的后缀区分（`<path>_<变体名>`），JSON 不额外写组件字段；无法枚举组件值时不展开。

## 归属与识别限制

- 物品、实体按注册名命名空间归属；附属模组复用前置注册项、往前置物品添加创造栏变体或改写前置实体实现时，导出器无法识别内容实际由哪个模组提供，这些条目会归入前置模组目录，不会出现在附属模组目录。
- 结构按 `worldgen/structure` 注册名归属；附属模组通过数据包覆盖或 mixin 替换/改造前置结构时，结构仍归在前置模组下，不会出现在附属模组目录。
- 未进入注册表的条件结构可能不会出现在枚举结果中。已枚举的结构在游戏生成失败后会尝试模板合成；抓取或模型构建仍失败时写占位行。详见[结构导出设计与来源字段](structure-export.md)。
