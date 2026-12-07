# 自动化作者须知

本文件面向上层自动化 / 流水线作者。

## 当前状态

v0.1 以 GUI 为主，但已提供无人值守自动导出。还没有 job 文件协议，不要假设存在
`-Dmeowarchive.job`。

可用入口：

- 客户端命令：`/meowarchive` 打开导出界面。
- 配置：`config/meowarchive.json` → `outputDir`。
- 自动导出：`config/meowarchive-auto.json`（`namespace` 或 `world` 非空时生效）。
- 机器可读状态：`<output>/status.json`（任务结束时写入）。
- 事件流：`<output>/events.jsonl`（每次运行追加，一行一个 JSON）。
- 数据：`<namespace>/<namespace>_items.json`、`<namespace>/<namespace>_entities.json`、`<namespace>/<namespace>_fluids.json`（每行一个 JSON 对象）；`<namespace>/<namespace>_effects.json`（JSON 数组）。
- 人类可读预览：`<output>/<namespace>/preview.html`（自包含，图标内联）。
- 图标：`<output>/<namespace>/icons/<path>_<size>.png`。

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

`world` 行为：存档存在则直接载入；不存在才新建超平坦创造世界；`world` 为空不自动进世界。
任何情况下都不会删除已有存档。

## events.jsonl

每行一个 JSON 对象，公共字段：

- `ts`：ISO-8601 时间。
- `run`：本次运行 id（启动时的毫秒时间戳）。
- `event`：事件名。

事件类型：

| 事件 | 关键字段 | 说明 |
|---|---|---|
| `config` | `namespace`、`world`、`exitWhenDone`、`targets`、`sizes` | 读取到自动配置 |
| `world` | `action`（`load` / `create`）、`world` | 载入或新建世界 |
| `world_failed` | `world`、`error` | 进入世界抛异常 |
| `export_start` | `namespace`、`targets`、`sizes` | 导出开始 |
| `export_done` | `state`（`DONE` / `FAILED`）、`failed`、`noVisual`、`suspect`、`message` | 导出收尾 |
| `export_failed` | `error` | 导出启动失败 |
| `timeout` | `seconds`、`started` | 超时（仅配置了 `timeoutSeconds` 的版本） |
| `exit` | `code` | 即将退出及退出码 |

## 退出码

仅在 `exitWhenDone: true` 时生效；否则客户端保持打开。

| code | 含义 |
|---|---|
| 0 | 导出完成（`status.json` 为 `DONE`；允许个别条目失败） |
| 1 | 导出启动失败或致命导出失败（`status.json` 为 `FAILED`） |
| 2 | 进入 / 创建世界失败 |
| 3 | 超时（仅支持 `timeoutSeconds` 的版本） |
| 4 | 前置 / 环境检查失败（路线图，暂未实现） |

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

## 路线图（未实现）

- `-Dmeowarchive.job=<path>` job 文件。
- 纯 CLI 模式（不打开界面）。
- 断点续跑 / 缓存。
- **preflight 预检**：启动前检查 Java 版本、loader、必需前置 mod、内存和实例目录；
  失败直接以退出码 4 退出，并写 `preflight_failed` 事件。这样前置问题不用等客户端崩溃才发现。
- **外部 supervisor**：监控客户端进程、启动超时、`crash-reports/`、`logs/latest.log`，
  以及缺失 `exit` 事件的情况，判定 `CRASH` / `STUCK` 并重试或切换实例。
  硬崩溃（JVM 直接挂掉）只能靠这一层发现，进程内协议来不及写事件。
- **统一心跳与硬超时**：定期写 `heartbeat` 事件；所有版本统一支持 `timeoutSeconds`，
  卡死时由 supervisor 终止并返回超时。目前只有部分老版本支持 `timeoutSeconds`。
- **按条目隔离**：单个模组条目渲染异常只写 `target_error` 并计入 `failures`，
  不拖垮整个导出。现有实现已有失败汇总，可在此基础上细化。
