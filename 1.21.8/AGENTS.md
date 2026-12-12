# 自动化作者须知

本文件面向上层自动化 / 流水线作者。

## 当前状态

v0.1 以 GUI 为主，但已提供无人值守自动导出和 `-Dmeowarchive.job=<path>` job 文件。

可用入口：

- 客户端命令：`/meowarchive` 打开导出界面。
- 配置：`config/meowarchive.json` → `outputDir`。
- 自动导出：`config/meowarchive-auto.json`（`namespace` 或 `world` 非空时生效）。
- job 文件：`-Dmeowarchive.job=<path>`（JSON，字段与自动导出配置一致）。
- 启动预检：自动导出配置或 job 文件存在时，首次 tick 检查 Java、loader、必需前置模组、内存和输出目录；
  失败写 `preflight_failed`，`exitWhenDone: true` 时以退出码 4 结束。
- 配方导出：见下文「配方导出」；仅有界面触发与 `jei_export.txt` 触发文件两种方式，**不参与 job / 自动导出**。
- 机器可读状态：`<output>/status.json`（任务结束时写入）。
- 事件流：`<output>/events.jsonl`（每次运行追加，一行一个 JSON）。
- 数据：`<namespace>/<namespace>_items.json`、`<namespace>/<namespace>_entities.json`、`<namespace>/<namespace>_fluids.json`（每行一个 JSON 对象）；`<namespace>/<namespace>_effects.json`（JSON 数组）。
- 配方数据：`<namespace>/<namespace>_recipes.json`、`<namespace>/<namespace>_guis.json`（仅配方导出时生成，均为 JSONL）。
- 人类可读预览：`<output>/<namespace>/preview.html`（自包含，图标内联）；配方另生成 `<namespace>_recipes_preview.html`。
- 图标：`<output>/<namespace>/icons/<path>_<size>.png`；配方底图：`<output>/<namespace>/guis/<hash>.png|gif`。

## 自动导出配置

`config/meowarchive-auto.json` 的常用字段：

| 字段 | 说明 |
|---|---|
| `namespace` | 要导出的命名空间；留空则只进世界、不导出 |
| `world` | 要进入的存档名；存档不存在时自动新建原版默认超平坦 + 创造世界 |
| `exitWhenDone` | 导出结束 3 秒后关闭客户端，并按退出码退出 |
| `targets` | `items`、`entities`、`effects`、`fluids`，缺省四类全导 |
| `sizes` | 图标尺寸，缺省 `[32, 128]` |
| `outputDir` | 输出目录，缺省 `meowarchive-export` |
| `animatedIcons` | 是否导出动图，缺省 `true` |
| `iconBrightness` | 图标亮度倍数，范围 0.5–3.0 |
| `entityRenderMode` | 实体渲染方式：`capture`（默认）或 `offscreen` |
| `itemRenderMode` | 物品渲染方式：`vanilla`（默认）或 `offscreen` |
| `embedIcons` | 是否把图标内联进 JSON |
| `effectNeutral` | 效果图标的中性背景，缺省 `BUFF` |
| `requiredMods` | 必需前置模组 id 数组；缺失时预检失败 |
| `loader` | 期望的加载器（`fabric` / `forge` / `neoforge`）；留空不检查 |
| `minMemoryMb` | 最低最大堆内存（MB），缺省 `1024`；`0` 表示不检查 |
| `voidCapture` | 是否启用虚空实体拍照，缺省 `true`；`false` 时实体图标全部走离屏渲染 |
| `voidCaptureQuality` | 虚空拍照位置：`false`（默认）速度优先=固定位置；`true` 质量优先=每次换槽位 |
| `timeoutSeconds` | 硬超时秒数，`0` 表示不启用；到期写 `timeout` 并以退出码 3 结束 |
| `heartbeatSeconds` | `heartbeat` 事件间隔秒数，缺省 `30`；`0` 表示不写 |
| `resume` | 断点续跑：复用 `outputDir` 中已有 PNG/GIF，只补缺失尺寸；缺省 `false` |

`world` 行为：存档存在则直接载入；不存在才新建超平坦创造世界；`world` 为空不自动进世界。
任何情况下都不会删除已有存档。

## job 文件

`-Dmeowarchive.job=<path>` 指定一个 JSON job 文件，字段与 `meowarchive-auto.json` 相同。
相对路径按游戏目录解析；job 文件存在时优先于 `config/meowarchive-auto.json`。
job 模式下 `exitWhenDone` 缺省为 `true`；`meowarchive.autoNamespace` 等系统属性仍可覆盖。
job 文件缺失或无法解析时写 `preflight_failed`，`exitWhenDone: true` 时以退出码 4 结束。

## 预检

自动导出配置或 job 文件存在时，在首次 tick 读取配置后执行，检查项：

- Java 主版本不低于当前版本要求。
- `loader` 非空时，与实际加载器一致。
- `requiredMods` 中的模组全部已加载（id 大小写不敏感）。
- 最大堆不低于 `minMemoryMb`（`0` 跳过）。
- 输出目录可创建且可写。

全部通过写 `preflight` 事件；任一失败写 `preflight_failed` 事件，并在 `exitWhenDone: true`
时于 3 秒后以退出码 4 退出。`exitWhenDone: false` 时只停用自动流程，客户端保持打开。
预检只能发现进程启动之后的问题，JVM 硬崩溃仍需外部 supervisor 兜底。

## 配方导出

配方导出读取助手模组的配方枚举与界面绘制，前提是配套的 JEI 构建。本版本只在 NeoForge 端实现；JEI 不在本仓库内，也不作为编译依赖，缺失时 `RecipeExportApi.available()` 为 false，界面不显示入口，自动化应按「无可用提供方」处理，而不是重试。

它与图标导出是两条链路：

- 不读 `config/meowarchive-auto.json`，也不接受 `targets` 里的 `recipes`；job 文件无法触发配方导出；
- 不写 `events.jsonl`、`status.json`、`failures.txt`，失败信息只在界面与游戏日志里；
- 产物为 `<namespace>_recipes.json`、`<namespace>_guis.json`、`guis/`、`<namespace>_animated-report.txt`、`<namespace>_recipes_preview.html`。

### 触发文件

在**游戏目录**（不是输出目录）放 `jei_export.txt`，进入世界后自动读取并删除：

```text
minecraft              # 第 1 行：命名空间
200                    # 第 2 行：可选，条数上限
create,tconstruct      # 第 3 行：可选，联动模组，逗号分隔
gui                    # 第 4 行：可选，写 gui 表示只导底图
```

触发时机依赖进入世界后的客户端 tick；读取后文件即被删除，因此一次文件只触发一次。

### 联动模组

默认只保留目标命名空间的配方。若目标模组的配方需要别的模组的机器或合成逻辑，需要在界面确认页勾选那些模组，或写进触发文件第 3 行；否则相关配方会被过滤掉。

### 底图动图

默认只采静态底图。需要动图时可在确认页打开开关（可能极慢），或先导一次静态，再把 `<namespace>_animated-report.txt` 中希望采集的底图 id / 类别写进同目录的 `force-animated.txt` 后重导。
## 虚空拍照安全

实体图标默认使用虚空拍照：在独立维度 `meowarchive:meow_world` 里真实召唤实体，由原版渲染管线出图。

- 抓拍期间临时锁定第一人称、FOV=70、动态 FOV 和 bobView，并释放鼠标；
  进入 READY 时只回正一次视角，不做每 tick 校正。鼠标、第三人称、FOV 和视角摇晃
  都不会改变构图。导出结束/取消/失败时恢复原设置和鼠标捕获。

- 位置策略由 `voidCaptureQuality` 控制：默认 `false` 为速度优先，固定在基准点
  `(0.5, 129, 0.5)`；`true` 为质量优先，每次拍照换独立槽位，X/Z 按 32 列网格排布、
  每格间隔 512 格，Y 在 129/145/161/177 循环，槽位号持久化在
  `config/meowarchive-void-position.json`。
- 速度优先首次进入等待 30 tick，之后每只只等 3 tick；质量优先每次换位置，固定等待
  30 tick。客户端还没收到目标实体时，每轮再等 5 tick，最多 6 轮，避免抓到空帧。
  单只总超时 160 tick。
- 每次召唤前写入 `config/meowarchive-void.json` 会话标记，正常清理后删除。
- 如果上次运行在拍照中途崩溃或被强杀，标记会残留；下次启动时会把该实体类型加入
  `config/meowarchive-void-quarantine.json`，并清空虚空维度里的残留实体，避免同一实体反复导致崩溃。
- 被隔离的实体自动回退离屏渲染。确认该实体安全后，删除隔离文件即可重新尝试虚空拍照。
- 拍完留在虚空维度，解除保护与反重力，让实体自己掉落；约 3 秒后再兜底清除。
  导出结束或取消时才回到原世界。若实体在掉落阶段导致崩溃，玩家存档可能停在虚空维度；
  下次启动仍会按会话标记隔离该类型并清理残留。
- 质量优先每个 tick 清理当前槽位半径 128 格内的非目标实体；速度优先沿用旧节奏每 2 tick
  清理一次。这样降低召唤物/特效互相污染，同时不影响其它位置正在掉落的实体。
- 极端情况下（例如实体 tick 或渲染直接把 JVM 打崩）仍可能留下存档残留；可设置
  `voidCapture: false` 完全关闭虚空拍照，全部改用离屏渲染。

## events.jsonl

每行一个 JSON 对象，公共字段：

- `ts`：ISO-8601 时间。
- `run`：本次运行 id（启动时的毫秒时间戳）。
- `event`：事件名。

事件类型：

| 事件 | 关键字段 | 说明 |
|---|---|---|
| `config` | `namespace`、`world`、`exitWhenDone`、`targets`、`sizes`、`source`、`timeoutSeconds`、`heartbeatSeconds` | 读取到自动配置或 job 文件 |
| `preflight` | `java`、`loader`、`memoryMb`、`outputDir` | 预检通过 |
| `preflight_failed` | `java`、`loader`、`memoryMb`、`outputDir`、`problems`、`source`、`job` | 预检或 job 配置失败 |
| `world` | `action`（`load` / `create`）、`world` | 载入或新建世界 |
| `world_failed` | `world`、`error` | 进入世界抛异常 |
| `export_start` | `namespace`、`targets`、`sizes` | 导出开始 |
| `export_done` | `state`（`DONE` / `FAILED`）、`failed`、`noVisual`、`suspect`、`message` | 导出收尾 |
| `export_failed` | `error` | 导出启动失败 |
| `heartbeat` | `elapsedSeconds`、`state`、`namespace`、`world`、`exportRunning` | 周期性心跳 |
| `resume` | `reusedTargets`、`total` | 断点续跑复用了已有图标 |
| `timeout` | `seconds`、`started`、`elapsedSeconds` | 硬超时 |
| `target_error` | `kind`、`namespace`、`id`、`phase`、`error` | 单条目异常，已计入 `failures` |
| `exit` | `code` | 即将退出及退出码 |

## 退出码

仅在 `exitWhenDone: true` 时生效；否则客户端保持打开。

| code | 含义 |
|---|---|
| 0 | 导出完成（`status.json` 为 `DONE`；允许个别条目失败） |
| 1 | 导出启动失败或致命导出失败（`status.json` 为 `FAILED`） |
| 2 | 进入 / 创建世界失败 |
| 3 | 超时（`timeoutSeconds` 到期） |
| 4 | 预检失败（Java / loader / 前置模组 / 内存 / 输出目录） |

## 自动化注意事项

- 启动客户端并进入指定世界（quick play），等玩家加入后再发送 `/meowarchive`；
  目前没有无头模式。
- 不要反射 Minecraft 类：Fabric 运行时是 intermediary 名；NeoForge 生产环境用
  Mojang 映射，但反射仍不受支持。
- NeoForge 开发客户端首次启动会显示无障碍引导；quick play 前在
  `run/options.txt` 里设置 `onboardAccessibility:false`。
- 以 `status.json` 的 `state`（`DONE` / `FAILED`）和计数为准。
- `status.json` 在任务结束时写入，不是实时心跳；需要过程事件请读 `events.jsonl`。
- 图标文件在对应条目完成时写入，早于 JSON。

## 路线图

已实现（1.21.8）：`-Dmeowarchive.job=<path>` job 文件、`heartbeat` 事件、`timeoutSeconds` 硬超时、按条目隔离、断点续跑/缓存。

说明：不做纯 CLI/无头模式；图标渲染依赖客户端 GL 上下文。无人值守请使用 job 文件 + 自动导出。

mod 侧路线图已清空。外部 supervisor 不属于 mod，协议见仓库根目录 `EXTERNAL_SUPERVISOR.md`；
它由启动器/脚本/CI 实现，mod 只提供 job 文件、`events.jsonl`、`status.json` 和退出码。
