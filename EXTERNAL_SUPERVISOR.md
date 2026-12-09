# MeowArchive 外部 supervisor 协议

本文件描述 MeowArchive 导出端的**外部进程 supervisor** 契约。supervisor 不属于 mod，
也不打进 mod jar；它由启动器、脚本、CI 或其它工具实现，负责在 Minecraft 客户端进程之外
启动、监控、超时和重试导出任务。

mod 只做“导出端”：读取 job 文件、执行导出、写事件/结果、按退出码结束。

## 1. 启动方式

supervisor 启动 Minecraft 客户端时，通过 JVM 参数传入 job 文件：

```text
-Dmeowarchive.job=<绝对路径或相对游戏目录的路径>
```

客户端仍需要正常的 GL 上下文和游戏窗口；mod 不提供无头渲染。

## 2. job 文件

JSON，字段与 `config/meowarchive-auto.json` 相同，常用字段：

```json
{
  "namespace": "minecraft",
  "world": "meowarchive-world",
  "outputDir": "meowarchive-export",
  "targets": ["items", "blocks", "entities", "effects", "fluids"],
  "sizes": [32, 128],
  "exitWhenDone": true,
  "timeoutSeconds": 3600,
  "heartbeatSeconds": 30,
  "resume": false,
  "requiredMods": [],
  "loader": "fabric"
}
```

- `namespace` 或 `world` 至少一个非空，否则不会开始自动导出。
- job 模式下 `exitWhenDone` 缺省为 `true`。
- `timeoutSeconds` 是 mod 内的 tick 超时；JVM 完全冻住时不一定能触发，supervisor 仍应自行兜底。
- `resume: true` 会复用 `outputDir` 中已有的 PNG/GIF，只补缺失尺寸。

## 3. 事件流

mod 在 `outputDir/events.jsonl` 追加 JSON Lines。关键事件：

| 事件 | 关键字段 | 用途 |
|---|---|---|
| `config` | `namespace`、`world`、`source`、`job`、`timeoutSeconds`、`heartbeatSeconds` | 配置已读取 |
| `preflight` | `java`、`loader`、`memoryMb`、`outputDir` | 预检通过 |
| `preflight_failed` | `problems`、`source`、`job` | 预检或 job 配置失败 |
| `world` | `world` | 世界已进入/创建 |
| `world_failed` | `error` | 世界进入/创建失败 |
| `export_start` | `targets`、`sizes` | 导出开始 |
| `heartbeat` | `elapsedSeconds`、`state`、`exportRunning` | 周期性心跳 |
| `resume` | `reusedTargets`、`total` | 断点续跑复用数量 |
| `target_error` | `kind`、`namespace`、`id`、`phase`、`error` | 单条目失败，不中断整体 |
| `export_done` | `failed`、`noVisual`、`suspect` | 导出结束（允许个别条目失败） |
| `export_failed` | `error` | 导出启动/致命失败 |
| `timeout` | `seconds`、`started`、`elapsedSeconds` | mod 内硬超时 |
| `exit` | `code` | 即将退出及退出码 |

## 4. 退出码

| code | 含义 |
|---|---|
| 0 | 导出完成（`status.json` 为 `DONE`；允许个别条目失败） |
| 1 | 导出启动失败或致命失败（`status.json` 为 `FAILED`） |
| 2 | 进入 / 创建世界失败 |
| 3 | 超时（`timeoutSeconds` 到期） |
| 4 | 预检失败（Java / loader / 前置模组 / 内存 / 输出目录 / job 文件不可用） |

## 5. 结果文件

- `status.json`：`state`（`DONE` / `FAILED`）、`total`、`failed`/`failures`、`noVisual`、`suspect`、`failedEntries`。
- `failures.txt`：失败 / 无可见模型 / 可疑条目明细。
- `animated-report.txt`：动图判定明细。

## 6. supervisor 职责

建议的最小循环：

1. 为本次任务准备 job 文件和独立的 `outputDir`。
2. 启动客户端，传入 `-Dmeowarchive.job=...`，捕获 stdout/stderr。
3. 跟踪 `events.jsonl` 末尾和最后一次 `heartbeat` 时间。
4. 正常结束：收到 `exit` 且 code=0，或进程退出码 0，且 `status.json.state=DONE`。
5. 业务失败：收到 `exit` 且 code 非 0，或进程退出码非 0，或 `status.json.state=FAILED`。
6. 卡死：超过 `3 × heartbeatSeconds` 没有新 heartbeat，或收到 `export_done` 后长时间没有 `exit`，
   则杀死进程并标记 `STUCK`。
7. 硬崩溃：进程退出但没有 `exit` 事件，检查 `crash-reports/` 和 `logs/latest.log`，标记 `CRASH`。
8. 重试：按需重启一次，换新的 `outputDir`，保留上一次的日志和结果。
9. 批量：按版本依次执行 job，汇总每个版本的退出码、`status.json` 和事件流。

## 7. 边界

- supervisor 不修改 mod 源码，不依赖 mod 内部类。
- mod 不负责启动自身、重启自身、检测自身硬崩溃或收集 `crash-reports/`。
- 纯 CLI / 无头模式不在 mod 范围内；图标渲染需要客户端 GL 上下文。
