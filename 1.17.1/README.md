# Meow Archive Exporter

Minecraft **1.17.1 / Fabric 与 Forge** 模组：在游戏内导出物品、方块、实体、BUFF/DEBUFF 的图标与数据，JSON 字段按模组资料页展示需要导出。导出功能只在客户端运行；因为模组注册了物品「喵呜机」，它不是纯客户端模组。

Mozilla Public License 2.0（MPL-2.0）。

## 功能

- 物品 / 方块（BlockItem）图标：32×32、128×128，GUI 内真实渲染
- 实体图标：默认虚空拍照（真实召唤实体并由完整渲染管线绘制），可切换为 128×128 离屏渲染；失败/空白会标记
- 虚空拍照默认「速度优先」固定机位；可在导出界面切到「质量优先」，每次换新槽位并每 tick 清理当前区域
- 技术性实体（中英文名都缺失，如内部辅助实体）直接跳过，不写入 JSON
- BUFF / DEBUFF 图标：直接读取 `textures/mob_effect/<id>.png` 原图，NEAREST 放大，并校验颜色数
- 物品 `<ns>/<ns>_items.json`、实体 `<ns>/<ns>_entities.json` 为每行一条的 JSON
- 效果 `<ns>/<ns>_effects.json` 为缩进的 JSON 数组，字段见源码注释
- 预览页 `<ns>/preview.html`：单文件、图标内嵌，可筛选/搜索，点卡片复制注册名
- 配方导出（可选，仅 Forge）：装了配方提供方模组时会多出「导出配方」入口，产出 `<ns>_recipes.json`、`<ns>_guis.json` 与 `guis/` 底图
- 失败、无可见模型与可疑条目写入 `failures.txt`，`status.json` 同步列出注册名与原因
- 进度、日志、错误都在界面内显示

## 使用

1. 把 jar 放进 `mods/`。Fabric 端需要 Fabric API，Forge 端无需额外前置。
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
   ├─ <namespace>_recipes.json   配方，每行一条 JSON（仅配方导出产出）
   ├─ <namespace>_guis.json      配方底图与画面变体（仅配方导出产出）
   ├─ guis/<hash>.png|gif        底图文件，由 guis.json 引用
   ├─ preview.html               单文件预览页，图标内嵌
   └─ icons/<path>_32.png
      icons/<path>_128.png
```

### 配方导出（仅 Forge）

配方导出走**依赖反转**：导出机本身不含 JEI/REI 代码，配方枚举与类别画面由外部「配方提供方」模组
（fork 过的 JEI 等）注册进来。**没装提供方时入口整体隐藏**，其它导出与自动导出不受影响。

1.17.1 只在 Forge 端接线：Fabric 上不会出现「导出配方」入口，也不读触发文件。

- 界面：左侧选中命名空间 → 点「导出配方」→ 在确认页勾选「配方依赖的联动模组」→ 导出。
  勾选的模组会放行命名空间过滤（它们的机器加工本模组物品时配方照导）。
- 无界面触发：游戏目录放 `jei_export.txt`，首行命名空间、次行条数上限（可空）、第三行联动模组
  （逗号分隔）、第四行写 `gui` 表示只导底图；读到即删除，一次文件只触发一次。
- 命令：本版本没有客户端命令注册事件，改为在聊天里输入 `/meowarchive recipes <命名空间>`。
- 导出前会临时停用全部资源包（保证底图是原版材质），结束后自动恢复；
  不想这样可加 JVM 参数 `-Dmeowarchive.forceVanilla=false`。
- 动图底图默认不采集，可在确认页打开开关。

字段说明见 [`docs/recipe-json.md`](docs/recipe-json.md)，设计说明与已知缺口见
[`docs/recipe-export.md`](docs/recipe-export.md)，其它导出类型见 [`docs/export-json.md`](docs/export-json.md)。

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
  "requiredMods": ["fabric-api"],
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
| `embedIcons` | 是否把图标内嵌进 JSON 与预览页，默认 `true`（当前版本固定内嵌；动图始终导出，有动图的物品只输出动图） |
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

启动前预检会检查 Java 版本、加载器、必需前置模组、最大堆和输出目录，结果写入 `events.jsonl` 的 `preflight` / `preflight_failed` 事件。`requiredMods`、`loader`、`minMemoryMb` 也可用系统属性 `-Dmeowarchive.requiredMods=fabric-api,forge`、`-Dmeowarchive.loader=fabric`、`-Dmeowarchive.minMemoryMb=2048` 覆盖。

虚空拍照相关配置在 `config/meowarchive.json`：`voidCapture`（默认 `true`）控制是否启用真实实体拍照，关闭后实体全部走离屏渲染；`voidCaptureQuality`（默认 `false`）为 `false` 时固定机位（速度优先），为 `true` 时每次拍照换槽位并逐 tick 清理（质量优先）。拍照期间会锁定第一人称、FOV、动态 FOV、视角摇晃并释放鼠标，导出结束自动还原。

## 构建

需要 JDK 17。仓库采用 MultiLoader 结构，已实现 Fabric 与 Forge 客户端。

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

- 支持 1.17.1 的 Fabric 与 Forge。导出在客户端执行；模组注册了物品「喵呜机」，不是纯客户端模组，客户端与服务端需保持一致。
- 实体渲染器如果依赖乘客、坐骑、特殊 AI 状态，可能渲染不出来，会在数据里标记。
- 物品、实体按注册名命名空间归属：附属模组复用前置注册项、往前置物品添加创造栏变体或改写前置实体实现时，导出器无法识别内容实际由哪个模组提供，这些条目会归入前置模组目录。
- 结构按 `worldgen/structure` 注册名归属：附属模组通过数据包覆盖或 mixin 替换/改造前置结构时，结构仍归在前置模组下，不会出现在附属模组导出目录；依赖可选模组或运行时条件才注入的结构，条件不满足时不会展开，只写入占位行。
- 结构导出有体积与高度保护上限（当前约 3200 万方块、384 格高）；超过上限的结构会跳过并写入占位行。
- 物品默认条目是不带 NBT 的默认 ItemStack；NBT / 组件变体只从创造物品栏抓取，抓不到就不展开。
- 配方导出需要外部配方提供方模组，且**仅 Forge 端**可用；未安装或 Fabric 端时界面不显示入口（设计如此，不是故障）。
- 配方底图的动图采集可能非常慢，默认关闭。
- 药水流体等「带变体的流体」在 1.17.1 上依赖第三方模组（如 Create）提供的流体工厂；探测不到就不展开变体，只导出基础流体。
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
