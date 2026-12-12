# 自动化作者须知

本文件面向上层自动化 / 流水线作者。1.19.2 为 Fabric + Forge 多加载器工程，导出逻辑位于 `common` 模块。

## 可用入口

- 客户端命令：`/meowarchive` 打开导出界面。
- 配置：`config/meowarchive.json` → `outputDir` 等导出选项。
- 自动导出：`config/meowarchive-auto.json`（`namespace` 或 `world` 非空时生效）。
- job 文件：`-Dmeowarchive.job=<path>`（JSON，字段与自动导出配置一致）。
- 启动预检：自动导出配置或 job 文件存在时，首次 tick 检查 Java、loader、必需前置模组、内存和输出目录；
  失败写 `preflight_failed`，`exitWhenDone: true` 时以退出码 4 结束。
- 配方导出：见下文「配方导出」；只有界面触发、`jei_export.txt` 触发文件和 `/meowarchive recipes` 三种方式，
  **不参与 job / 自动导出**。
- 机器可读状态：`<output>/status.json`（任务结束时写入）。
- 事件流：`<output>/events.jsonl`（每次运行追加，一行一个 JSON）。
- 数据：`<namespace>/<namespace>_items.json`、`<namespace>/<namespace>_entities.json`、
  `<namespace>/<namespace>_fluids.json`（每行一个 JSON 对象）；`<namespace>/<namespace>_effects.json`（JSON 数组）。
- 配方数据：`<namespace>/<namespace>_recipes.json`、`<namespace>/<namespace>_guis.json`（仅配方导出时生成，均为 JSONL）。
- 人类可读预览：`<output>/<namespace>/preview.html`（自包含，图标内联）；配方另生成 `<namespace>_recipes_preview.html`。
- 图标：`<output>/<namespace>/icons/<path>_<size>.png`；配方底图：`<output>/<namespace>/guis/<hash>.png|gif`。

## 自动导出配置

`config/meowarchive-auto.json` 的常用字段：

| 字段 | 说明 |
|---|---|
| `namespace` | 要导出的命名空间；留空则只进世界、不导出 |
| `world` | 要进入的存档名；存档不存在时自动新建超平坦创造世界 |
| `exitWhenDone` | 导出结束 3 秒后关闭客户端，并按退出码退出 |
| `targets` | `items`、`entities`、`effects`、`fluids`，缺省四类全导 |
| `sizes` | 图标尺寸，缺省 `[32, 128]` |
| `outputDir` | 输出目录，缺省 `meowarchive-export` |
| `animatedIcons` | 是否导出动图，缺省 `true` |
| `requiredMods` | 必需前置模组 id 数组；缺失时预检失败 |
| `loader` | 期望的加载器（`fabric` / `forge`）；留空不检查 |
| `minMemoryMb` | 最低最大堆内存（MB），缺省 `1024`；`0` 表示不检查 |
| `timeoutSeconds` | 硬超时秒数，`0` 表示不启用；到期写 `timeout` 并以退出码 3 结束 |
| `heartbeatSeconds` | `heartbeat` 事件间隔秒数，缺省 `30`；`0` 表示不写 |
| `resume` | 断点续跑：复用 `outputDir` 中已有 PNG/GIF，只补缺失尺寸；缺省 `false` |

`timeoutSeconds` / `heartbeatSeconds` 也可分别用 `-Dmeowarchive.timeoutSeconds`、
`-Dmeowarchive.heartbeatSeconds` 覆盖。

## job 文件

`-Dmeowarchive.job=<path>` 指定一个 JSON job 文件，字段与 `meowarchive-auto.json` 相同。
相对路径按游戏目录解析；job 文件存在时优先于 `config/meowarchive-auto.json`。
job 模式下 `exitWhenDone` 缺省为 `true`；`meowarchive.autoNamespace` 等系统属性仍可覆盖。
job 文件缺失或无法解析时写 `preflight_failed`，`exitWhenDone: true` 时以退出码 4 结束。

## 预检

自动导出配置或 job 文件存在时，在首次 tick 读取配置后执行，检查项：

- Java 主版本不低于 17。
- `loader` 非空时，与实际加载器（`fabric` / `forge`）一致。
- `requiredMods` 中的模组全部已加载（id 大小写不敏感）。
- 最大堆不低于 `minMemoryMb`（`0` 跳过）。
- 输出目录可创建且可写。

全部通过写 `preflight` 事件；任一失败写 `preflight_failed` 事件，并在 `exitWhenDone: true`
时于 3 秒后以退出码 4 退出。`exitWhenDone: false` 时只停用自动流程，客户端保持打开。

## 配方导出

配方导出读取外部「配方提供方」模组的配方枚举与界面绘制。提供方不在本仓库内，也不是编译依赖；
缺失时 `RecipeExportApi.available()` 为 false，界面不显示入口，**自动化应按「无可用提供方」处理，而不是重试**。

它与图标导出是两条链路：

- 不读 `config/meowarchive-auto.json`，也不接受 `targets` 里的 `recipes`；job 文件无法触发配方导出；
- 不写 `events.jsonl`、`status.json`、`failures.txt`，失败信息只在界面与游戏日志里；
- 产物为 `<namespace>_recipes.json`、`<namespace>_guis.json`、`guis/`、`<namespace>_animated-report.txt`、
  `<namespace>_recipes_preview.html`。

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

默认只保留目标命名空间的配方。若目标模组的配方需要别的模组的机器或合成逻辑，需要在界面确认页勾选
那些模组，或写进触发文件第 3 行；否则相关配方会被过滤掉。

### 底图动图

默认只采静态底图。需要动图时可在确认页打开开关（可能极慢），或先导一次静态，再把
`<namespace>_animated-report.txt` 中希望采集的底图 id / 类别写进同目录的 `force-animated.txt` 后重导
（该文件由提供方读取，导出机只提供 `RecipeExportApi.setForceAnimated` 入口）。

### 强制原版纹理

配方导出开始前会清空 `options.resourcePacks` 并重载资源，保证底图取的是原版材质；导出结束恢复。
自动化环境若不希望重载资源包，加 `-Dmeowarchive.forceVanilla=false`。

## events.jsonl

每行一个 JSON 对象，公共字段：`ts`、`run`、`event`。

| 事件 | 关键字段 | 说明 |
|---|---|---|
| `config` | `namespace`、`world`、`exitWhenDone`、`targets`、`sizes`、`source`、`timeoutSeconds`、`heartbeatSeconds` | 读取到自动配置或 job 文件 |
| `preflight` | `java`、`loader`、`memoryMb`、`outputDir` | 预检通过 |
| `preflight_failed` | `problems`、`source`、`job` | 预检或 job 配置失败 |
| `world` / `world_failed` | `action`、`world` / `error` | 载入或新建世界 |
| `export_start` | `namespace`、`targets`、`sizes` | 导出开始 |
| `export_done` | `state`、`failed`、`noVisual`、`suspect`、`message` | 导出收尾 |
| `export_failed` | `error` | 导出启动失败 |
| `heartbeat` | `elapsedSeconds`、`state`、`exportRunning` | 周期性心跳 |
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
| 4 | 预检失败（Java / loader / 前置模组 / 内存 / 输出目录 / job 文件不可用） |

## 自动化注意事项

- 以 `status.json` 的 `state`（`DONE` / `FAILED`）和计数为准；`failures` 为失败条目数。
- `status.json` 在任务结束时写入，不是实时心跳；需要过程事件请读 `events.jsonl`。
- 外部 supervisor 不属于 mod，协议见仓库根目录 `EXTERNAL_SUPERVISOR.md`。
