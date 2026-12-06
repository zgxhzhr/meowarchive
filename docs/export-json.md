# 导出 JSON

物品、实体、流体文件为 JSON Lines（每行一个对象，UTF-8）；效果文件是一个缩进良好的 JSON 数组。


## Items — `<namespace>/<namespace>_items.json`

| Field | Type | Notes |
|---|---|---|
| `name` | string | `zh_cn`，缺失时回退 `en_us`；英文名在 `englishName` |
| `englishName` | string | `en_us` |
| `registerName` | string | `namespace:path` |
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
