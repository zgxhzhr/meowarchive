# Meow Archive Exporter

Minecraft **1.21.1 / Fabric 与 NeoForge** 模组：在游戏内导出物品、方块、实体、BUFF/DEBUFF、流体的图标与数据，JSON 字段按模组资料页展示需要导出。导出功能只在客户端运行；因为模组注册了物品「喵呜机」，它不是纯客户端模组。

MIT License。

## 功能

- 物品 / 方块（BlockItem）图标：32×32、128×128，GUI 内真实渲染
- 实体图标：128×128 离屏渲染，失败/空白会标记
- 技术性实体（中英文名都缺失，如内部辅助实体）直接跳过，不写入 JSON
- BUFF / DEBUFF 图标：直接读取 `textures/mob_effect/<id>.png` 原图，NEAREST 放大，并校验颜色数
- 物品 `<ns>/<ns>_items.json`、实体 `<ns>/<ns>_entities.json` 为每行一条的 JSON
- 效果 `<ns>/<ns>_effects.json` 为缩进的 JSON 数组，字段见 `docs/export-json.md`
- 流体 `<ns>/<ns>_fluids.json` 为本仓库扩展：只导 source 流体；主图标是立体方块（顶面静止贴图 + 侧面流动贴图，自动取动画首帧），无静止贴图时退回桶物品；平面图标另存 `IconStill`
- 预览页 `<ns>/preview.html`：单文件、图标内嵌，可筛选/搜索，点卡片复制注册名
- 失败、无可见模型与可疑条目写入 `failures.txt`，`status.json` 同步列出注册名与原因
- 进度、日志、错误都在界面内显示

## 使用

1. 把 jar 放进 `mods/`。Fabric 端需要 Fabric API，NeoForge 端无需额外前置。
2. 进入一个世界。
3. 输入 `/meowarchive` 或手持喵呜机右键打开导出器。
4. 左侧点选命名空间；右侧选择模式、类型、尺寸。
5. 点「开始导出」。

### 四种模式

| 模式 | 行为 |
|---|---|
| 完整导出（JSON + 图标） | 渲染图标、写 `<namespace>/icons` PNG，并写出 JSON |
| 只导出 JSON | 不写 PNG/GIF 文件；图标仍会按 32/128 渲染，并以 base64 内嵌到 JSON 的图标字段，同时生成预览页 |
| 只导出图标 | 只写 `<namespace>/icons` PNG，不写 JSON |
| 导出单个图标 | 打开条目搜索列表，选一个物品/实体/效果/流体，只导它的图 |

### 输出

默认在 `.minecraft/meowarchive-export/`，可在 `config/meowarchive.json` 改 `outputDir`。

```text
meowarchive-export/
├─ status.json
├─ failures.txt                  失败/无可见模型/可疑明细，无异常时不生成
└─ <namespace>/
   ├─ <namespace>_items.json     物品，每行一条 JSON
   ├─ <namespace>_entities.json  实体，每行一条 JSON
   ├─ <namespace>_effects.json   效果，JSON 数组
   ├─ <namespace>_fluids.json    流体，每行一条 JSON
   ├─ preview.html               单文件预览页，图标内嵌
   └─ icons/<path>_32.png
      icons/<path>_128.png
```

### 自动导出

不想每次手动点按钮时，可以把参数写进 `config/meowarchive-auto.json`。文件存在且 `namespace` 不为空时，客户端进入世界后会自动执行一次完整导出。

```json
{
  "namespace": "minecraft",
  "world": "meow-export",
  "targets": ["items", "entities", "effects", "fluids"],
  "sizes": [32, 128],
  "outputDir": "meowarchive-export",
  "effectNeutral": "BUFF",
  "embedIcons": true,
  "animatedIcons": true,
  "iconBrightness": 1.0,
  "autoConfirm": true,
  "exitWhenDone": false
}
```

`world` 可省略，省略时需要自己先进入世界。指定的存档不存在时，客户端会自动新建一个超平坦创造世界用于导出，不会删除或覆盖任何已有存档。

| 字段 | 说明 |
|---|---|
| `namespace` | 要导出的命名空间，必填；留空即关闭自动导出 |
| `world` | 启动后自动进入该名字的存档；存档不存在时自动新建超平坦创造世界 |
| `targets` | 导出类型：`items`、`entities`、`effects`、`fluids`，缺省四类全导 |
| `sizes` | 图标尺寸列表，缺省 `[32, 128]` |
| `outputDir` | 输出目录，含义与 `config/meowarchive.json` 的同名项一致 |
| `effectNeutral` | 状态效果导出名，默认 `BUFF` |
| `embedIcons` | 是否把图标内嵌进 JSON 与预览页，默认 `true`（当前版本固定内嵌） |
| `animatedIcons` | 是否额外导出动画 GIF，默认 `true` |
| `iconBrightness` | 图标亮度倍数，范围 0.5–3.0，默认 `1.0` |
| `autoConfirm` | 自动确认启动提示，默认 `true` |
| `exitWhenDone` | 导出结束后关闭客户端，默认 `false` |

自动配置只覆盖本次运行的内存值，不会写回 `config/meowarchive.json`。

## 构建

需要 JDK 21。仓库采用 MultiLoader 结构，已实现 Fabric 与 NeoForge 客户端。

```bash
./gradlew :fabric:build
./gradlew :neoforge:build
```

产物分别在 `fabric/build/libs/` 与 `neoforge/build/libs/`。

开发客户端：

```bash
./gradlew :fabric:runClient
./gradlew :neoforge:runClient
```

Forge 尚未移植，需要时从模板恢复对应模块。

## 项目结构

```text
common/       与加载器无关的导出逻辑（扫描、渲染、JSON 写出、界面）
fabric/       Fabric 入口、命令、平台服务实现
neoforge/     NeoForge 入口、命令、平台服务实现
docs/         JSON 字段说明与架构设计
```

## 已知限制

- 支持 1.21.1 的 Fabric 与 NeoForge。导出在客户端执行；模组注册了物品「喵呜机」，不是纯客户端模组，客户端与服务端需保持一致。
- 实体渲染器如果依赖乘客、坐骑、特殊 AI 状态，可能渲染不出来，会在数据里标记。
- 物品图标取默认 ItemStack，不导出 NBT / 组件变体。
- 配方、附魔暂不导出。

## 许可

- 本仓库代码：MIT。
- 物品贴图 `assets/meowarchive/textures/item/miao_wu_ji.png` 为项目作者自制素材，随本仓库以 MIT 授权。
- 图标导出的「一帧一个 + GUI 阶段离屏 FBO + 像素读回」做法来自作者自己的 ZHR_SuperDBG，按 MIT 重新授权。
- Fabric API 为运行时依赖，不打包。

## 配方底图的动图：手动指定

配方导出的动图采集可能**极慢**（每个动画底图最多观察 30~60 秒），且并非所有模组的动画都能被自动识别。因此默认**关闭**动图导出，改由人工指定，流程如下。

### 1. 先跑一次静态导出

打开导出界面 → 选目标模组 → 确认页顶部开关保持**不勾选**：

```
[ ] 导出动图底图（可能耗时极长，默认关闭）
```

此时所有底图都是一帧静态 PNG，导出很快。

### 2. 看报告，挑出应该是动图的底图

导出完成后，输出目录下会生成：

```
<输出目录>/<命名空间>/<命名空间>_animated-report.txt
```

格式（制表符分隔）：

```
# 底图 id	类别	帧数	是否动图
bg:0743d1871a6191ed	minecraft:crafting_shaped	0	static
bg:f1152243f36fc74e	create:automatic_shaped	42	animated
```

- `bg:...` 是底图 id，与 `guis.json` 的 `id` 对应
- 类别是该底图所属的配方类别
- `frames` 是采集到的帧数，`0` 表示按静态处理

找出**你希望是动图、但被判定为 static** 的那些行。

### 3. 写强制列表

在同目录新建 `force-animated.txt`（UTF-8，每行一条，`#` 开头为注释）：

```
# 单个底图
bg:0743d1871a6191ed

# 或整个类别（该类别下所有底图都按动图采集）
create:automatic_shaped
```

### 4. 再导一次

保持开关关闭也可以——`force-animated.txt` 里的条目会**强制**按动图采集，其余仍走静态快速路径，只对确实需要的底图付出采集时间。

### 说明

- 支持 JEI `IDrawableAnimated` 的动画（原版熔炉火焰、合成箭头等）通常能自动识别
- 模组自绘动画（如 Create 的机械转动）有时识别不到，需要上面的手动指定
- 强制采集仍受单张 30~60 秒上限约束
