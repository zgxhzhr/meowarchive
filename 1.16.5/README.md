# Meow Archive Exporter

Minecraft **1.16.5 / Fabric 与 Forge** 模组：在游戏内导出物品、方块、实体、BUFF/DEBUFF 的图标与数据，JSON 字段按模组资料页展示需要导出。导出功能只在客户端运行；因为模组注册了物品「喵呜机」，它不是纯客户端模组。

Mozilla Public License 2.0（MPL-2.0）。

## 功能

- 物品 / 方块（BlockItem）图标：32×32、128×128，GUI 内真实渲染
- 实体图标：默认「虚空生成」渲染（在专用虚空维度真实生成实体，等客户端同步后用单实体渲染逻辑出图，采用斜俯视角），可切换为离屏渲染；失败/空白会标记
- 虚空生成会临时移动玩家并在结束后还原；对拒绝原版朝向字段的实体自动回退默认视角
- 无名字且分类为 MISC 的技术性实体固定跳过，不写入 JSON（不提供界面开关）
- BUFF / DEBUFF 图标：直接读取 `textures/mob_effect/<id>.png` 原图，NEAREST 放大，并校验颜色数
- 物品 `<ns>/<ns>_items.json`、实体 `<ns>/<ns>_entities.json` 为每行一条的 JSON
- 物品 / 方块变体：从创造物品栏抓取真实 ItemStack 并按 NBT / 组件去重，每个变体一行 JSONL；`registerName` 可直接用于 `/give`；搜索栏补充的 NBT 变体按图标去重，仅外观不同才新增行
- 同一命名空间内，注册表和数据包中物品与 NBT 相同的条目只导出一次，保留注册表 ID。数量和 NBT 键顺序不影响去重。
- 批量导出流体 GIF / WebP 时自动补帧，保留原动画周期。
- 物品 / 方块 / 流体图标统一成对输出：检测到动画纹理时只输出 128 / 32 一对动图；没有动画时只输出 128 / 32 一对静态 PNG；同一尺寸不会同时保留两种形态，重新导出会清理旧的重复文件
- 结构 / 群系 / 维度：导出定义、结构与地形切片并生成独立 3D 预览 HTML；失败条目写入对应 JSONL 占位行（1.7.10~1.13.2 群系/维度切片按特征合成，1.14.4+ 为真实地表切片）
- 效果 `<ns>/<ns>_effects.json` 为缩进的 JSON 数组，字段见源码注释
- 预览页 `<ns>/preview.html`：单文件、图标内嵌，可筛选/搜索，点卡片复制注册名
- 失败、无可见模型与可疑条目写入 `failures.txt`，`status.json` 同步列出注册名与原因
- 进度、日志、错误都在界面内显示

## 使用

1. 把 jar 放进 `mods/`。Fabric 端需要 Fabric API（此版本的模组 ID 为 `fabric`），Forge 端无需额外前置。
2. 进入一个世界。
3. 输入 `/meowarchive` 或手持喵呜机右键打开导出器。
4. 左侧点选命名空间；右侧选择模式、类型、尺寸。
5. 点「开始导出」。

### 四种模式

| 模式 | 行为 |
|---|---|
| 完整导出（JSON + 图标） | 渲染图标、写 `<namespace>/icons` PNG，并写出 JSON |
| 只导出 JSON | 不写 PNG/WebP 文件；图标仍会按 32/128 渲染，并以 base64 内嵌到 JSON 的图标字段，同时生成预览页 |
| 只导出图标 | 只写 `<namespace>/icons` PNG，不写 JSON |
| 导出单个图标 | 打开条目搜索列表，选一个物品/实体/效果，只导它的图 |

### 结构、群系与维度

结构预览可以直接打开单个 HTML。模型与图集压缩后嵌入页面，脚本和样式保留可读源码。预览默认播放动画，可在页面内暂停。贴图帧来自当前资源包，流体在浏览器内模拟，刷怪笼显示采集到的生物模型。多格方块若每格返回同一份完整模型，导出时只在主格绘制一次并保留各格状态与拾取；花草等正反成对的面按组开启背面剔除，单面与混合模型仍双面显示，避免花瓣闪烁。

- 导出界面右侧可勾选「结构」「群系」「维度」；它们在图标 / JSON 导出后接着执行，进度与失败明细独立显示。
- 结构：导出世界生成结构、裸模板、拼图结构与追加部件，生成 `structures/<path>.html` 三维预览；超过体积 / 高度上限或无法解析的条目写入 `<ns>_structures.jsonl` 占位行。整体结构按注册表与当前数据包里的 `worldgen/structure/*.json` 取并集；1.16.5 原版的结构定义与模板池由代码注册，不读取这两个目录，资源扫描只用于发现按新格式附带定义的数据包或模组。注册表里没有的结构按资源定义读模板，必要时沿拼图连接块合成；模板缺失、拼接失败等情况如实记录在 `templateSource`（如 `assemblyFailed`）。
- 群系优先采样实际维度，再尝试使用原版主世界类型的独立采样维度及镜像。未取得地表时，按目标群系在内存生成噪声与地表，失败再尝试按定义生成参考图。超平坦存档无需额外设置。
- 维度列表合并存档的 `WorldGenSettings.dimensions()`、数据包维度和服务端已加载维度，按 ID 去重并排除内部采样维度；旧存档缺少的后加数据包维度由 `AuxiliaryLevels` 现场补建。切片取自目标维度的 2×2 区块。对未加载或未取得地表的噪声维度，尝试按原群系源和噪声设置在内存重建。
- 1.7.10~1.13.2 没有数据驱动群系/维度定义，地形切片按群系表层方块或维度特征合成。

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
   ├─ <namespace>_recipes.json   配方，每行一条 JSON（仅 Forge，点「导出配方」才产出）
   ├─ <namespace>_structures.jsonl 结构，每行一条 JSON
   ├─ <namespace>_biomes.jsonl     群系，每行一条 JSON
   ├─ <namespace>_dimensions.jsonl 维度，每行一条 JSON
   ├─ structures/                 结构模型 JSON、3D 预览 HTML 与图集
   ├─ biomes/                     群系 JSON、地形预览 HTML 与图集
   ├─ dimensions/                 维度 JSON、地形预览 HTML 与图集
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
  "iconBrightness": 1.0,
  "autoConfirm": true,
  "exitWhenDone": false,
  "requiredMods": ["fabric"],
  "loader": "fabric",
  "minMemoryMb": 1024,
  "timeoutSeconds": 0,
  "heartbeatSeconds": 30,
  "resume": false
}
```

`world` 可省略，省略时需要自己先进入世界。

| 字段 | 说明 |
|---|---|
| `namespace` | 要导出的命名空间，必填；留空即关闭自动导出 |
| `world` | 启动后自动进入该名字的存档；存档不存在时自动新建超平坦创造世界 |
| `targets` | 导出类型：`items`、`entities`、`effects`、`fluids`，缺省四类全导 |
| `sizes` | 图标尺寸列表，缺省 `[32, 128]` |
| `outputDir` | 输出目录，含义与 `config/meowarchive.json` 的同名项一致 |
| `effectNeutral` | 状态效果导出名，默认 `BUFF` |
| `entityRenderMode` | 实体图标渲染方式：默认虚空生成（旧版本配置值为 `void`，新版本为 `capture`）；`offscreen` 为离屏渲染 |
| `embedIcons` | 是否把图标内嵌进 JSON 与预览页，默认 `true`（当前版本固定内嵌；动图始终导出，有动图的物品/方块只输出一对动图，无动图只输出一对静态 PNG，同一尺寸不并存） |
| `iconBrightness` | 图标亮度倍数，范围 0.5–3.0，默认 `1.0` |
| `autoConfirm` | 自动确认启动提示，默认 `true` |
| `exitWhenDone` | 导出结束后关闭客户端，默认 `false` |
| `requiredMods` | 预检要求必须加载的模组 id 数组，缺省不检查 |
| `loader` | 预检期望的加载器（`fabric` / `forge`），留空不检查 |
| `minMemoryMb` | 预检要求的最小最大堆（MB），默认 1024；设为 0 跳过 |
| `timeoutSeconds` | 硬超时秒数，默认 `0`（不启用）；到期写 `timeout` 并以退出码 3 结束 |
| `heartbeatSeconds` | `heartbeat` 事件间隔秒数，默认 30；`0` 表示不写 |
| `resume` | 断点续跑：复用输出目录中已有 PNG/GIF，只补缺失尺寸，默认 `false` |

自动配置只覆盖本次运行的内存值，不会写回 `config/meowarchive.json`。

`timeoutSeconds` 也可用系统属性 `-Dmeowarchive.timeoutSeconds=3600` 覆盖，`heartbeatSeconds` 对应 `-Dmeowarchive.heartbeatSeconds=30`。

### job 文件

`-Dmeowarchive.job=<path>` 指定 JSON job 文件，字段与 `config/meowarchive-auto.json` 相同。相对路径按游戏目录解析；job 文件存在时优先于自动配置。job 模式下 `exitWhenDone` 缺省为 `true`。job 文件缺失或无法解析时写 `preflight_failed`，`exitWhenDone: true` 时以退出码 4 结束。

### 事件流

`<outputDir>/events.jsonl` 每次运行追加一行 JSON。除 `config`、`preflight`、`world`、`export_start`、`export_done`、`exit` 外，还包括：

| 事件 | 关键字段 | 说明 |
|---|---|---|
| `heartbeat` | `elapsedSeconds`、`state`、`exportRunning` | 周期性心跳 |
| `resume` | `reusedTargets`、`total` | 断点续跑复用数量 |
| `timeout` | `seconds`、`started`、`elapsedSeconds` | 硬超时 |
| `target_error` | `kind`、`namespace`、`id`、`phase`、`error` | 单条目异常，已计入 `failures` |

`status.json` 同时写入 `failed` 与 `failures` 计数；单条目异常不会中断整体导出。

退出码：`0` 成功，`1` 导出失败，`2` 进世界失败，`3` 超时，`4` 预检失败。仅当 `exitWhenDone` 为 `true` 时关闭客户端；预检失败但未开启退出时，只停用自动导出并保留客户端。

启动前预检会检查 Java 版本、加载器、必需前置模组、最大堆和输出目录，结果写入 `events.jsonl` 的 `preflight` / `preflight_failed` 事件。`requiredMods`、`loader`、`minMemoryMb` 也可用系统属性 `-Dmeowarchive.requiredMods=fabric`、`-Dmeowarchive.loader=fabric`、`-Dmeowarchive.minMemoryMb=2048` 覆盖。

虚空拍照相关配置在 `config/meowarchive.json`：`voidCapture`（默认 `true`）控制是否启用真实实体拍照，关闭后实体全部走离屏渲染；`voidCaptureQuality`（默认 `false`）为 `false` 时固定机位（速度优先），为 `true` 时每次拍照换槽位并逐 tick 清理（质量优先）。拍照期间会锁定第一人称、FOV、动态 FOV、视角摇晃并释放鼠标，导出结束自动还原。

## 构建

构建需要 JDK 17（运行 Gradle），模组按 Java 8 编译。仓库采用 MultiLoader 结构，已实现 Fabric 与 Forge 客户端。

```bash
./gradlew :fabric:build
./gradlew :forge:build
```

产物分别在 `fabric/build/libs/` 与 `forge/build/libs/`。

开发客户端：

```bash
./gradlew :fabric:runClient
./gradlew :forge:runClient
```

## 项目结构

```text
common/       与加载器无关的导出逻辑（扫描、渲染、JSON 写出、界面）
fabric/       Fabric 入口、命令、平台服务实现
forge/        Forge 入口、命令、平台服务实现
```

## 已知限制

- 支持 1.16.5 的 Fabric 与 Forge。导出在客户端执行；模组注册了物品「喵呜机」，不是纯客户端模组，客户端与服务端需保持一致。
- 实体渲染器如果依赖乘客、坐骑、特殊 AI 状态，可能渲染不出来，会在数据里标记。
- 物品、实体按注册名命名空间归属：附属模组复用前置注册项、往前置物品添加创造栏变体或改写前置实体实现时，导出器无法识别内容实际由哪个模组提供，这些条目会归入前置模组目录。
- 结构按注册表与当前数据包 `worldgen/structure/*.json` 的并集归属；1.16.5 原版不读取该目录，实际资源只来自按新格式附带定义的模组或数据包。附属模组通过数据包覆盖或 mixin 替换/改造前置结构时，结构仍归在前置模组下，不会出现在附属模组导出目录；依赖可选模组或运行时条件才注入的结构在注册表里不存在，只能按资源定义做模板预览，模板也没有时写入占位行。1.16.5 没有旧版条件加载器，定义里的 `forge:conditions` / `neoforge:conditions` 只会原样记录，不会执行。
- 查看 JSONL 的 `data.meta.terrainSource.mode` 区分实际维度（`world`）、普通主世界采样（`normal`）、镜像（`mirror`）、指定群系（`fixed`）、维度噪声（`noise`）、参考图（`reference`）和仅定义（`empty`）。内存重建不执行全部装饰和模组事件，纯虚空且没有地表时保留定义。1.16.5 的噪声设置通过反射读取（兼容 Fabric 官方映射名 `settings` 与 Forge SRG 名 `f_236080_h_`）；读取不到时群系改用对应的原版预设噪声设置重建，维度只保留定义。
- 排查群系缺图时，先区分“未找到群系”和“没有可读取的地表”。前者检查存档类型与模组的注入条件，例如只把群系注入到主世界维度类型或特定群系源的模组，在其它存档类型或维度下可能不会触发；后者检查维度是否依赖额外的建筑生成或进入事件，例如默认方块和流体均为空气的维度无法重建地表。
- 为发现按维度注入的群系和稀有群系，导出器会扫描真实原版维度并可能在其采样点生成少量 2×2 区块。
- 结构导出有体积与高度保护上限（当前约 3200 万方块、384 格高）；超过上限的结构会跳过并写入占位行。
- 物品默认条目是不带 NBT 的默认 ItemStack；NBT 变体先从创造物品栏分类页抓取。1.16.5 没有搜索页显示集合接口，还会从 `CreativeModeTab.TAB_SEARCH` 的填充结果中收集带 NBT 的栈作为搜索栏补充（按图标去重，只保留外观不同的新增项，最多 256 个候选）；搜索页填充失败或抓不到时不展开，不会穷举任意 NBT。搜索页补充的条目无法覆盖真实分类来源。
- 配方只在 Forge 客户端导出，产物是 `<ns>/<ns>_recipes.json`（JSONL）；Fabric 端不开配方。
- 配方导出只含配方本身（类型、机器类别、产出、输入），且需要先进入世界，因为数据来自客户端的配方管理器。
- 配方缺槽位几何、GUI 底图、文字层与预览页：这几项依赖助手模组（fork 过的 JEI）按类别绘制布局，1.16.5 没有这条链路，属已知缺口。
- 流体变体不导出：1.13~1.16 没有数据组件，流体也没有"变体"概念（药水不是流体），`color` 仍取流体自身的 tint。
- 附魔暂不导出。

## 许可

- 本仓库代码：MPL-2.0。
- 物品贴图 `assets/meowarchive/textures/item/miao_wu_ji.png` 为项目作者自制素材，随本仓库以 MPL-2.0 授权。
- 图标导出的「一帧一个 + GUI 阶段离屏 FBO + 像素读回」做法来自作者自己的 ZHR_SuperDBG，按 MPL-2.0 重新授权。
- Fabric API 为运行时依赖，不打包。

## 第三方组件与许可义务

随 jar 打包（非运行时依赖）：

- **webp-imageio 0.3.3**（Apache-2.0）：`com/luciad/imageio/webp/**` 类与 `native/**` 原生库；许可证全文见 jar 内 `META-INF/licenses/APACHE-2.0-webp-imageio.txt`。
- **libwebp**（BSD-3-Clause）：随 webp-imageio 分发的原生二进制；全文见 `META-INF/licenses/BSD-3-Clause-libwebp.txt`。

运行时不打包：Fabric API（Apache-2.0）。汇总声明与其它说明见仓库根目录 `NOTICE` 及 jar 内 `META-INF/THIRD-PARTY-NOTICES.txt`。
