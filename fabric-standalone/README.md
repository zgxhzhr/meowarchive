# mcauto exporter

Minecraft **1.21.1 / Fabric** 客户端模组：在游戏内导出物品、方块、实体、BUFF/DEBUFF 的图标与数据，JSON 字段沿用 LetMeSeeSee（LMS）的 mcmod 导出格式。

> 本分支是 Fabric 单模块原型（mod id `mcauto`，命令 `/mcauto`）。正式版本见各 Minecraft 版本分支，采用 MultiLoader 结构并提供 Fabric / Forge / NeoForge 客户端。

Mozilla Public License 2.0（MPL-2.0）。

## 功能

- 物品 / 方块（BlockItem）图标：32×32、128×128，GUI 内真实渲染
- 实体图标：128×128 离屏渲染，失败/空白会标记
- BUFF / DEBUFF 图标：直接读取 `textures/mob_effect/<id>.png` 原图，NEAREST 放大，并校验颜色数
- 物品 `<ns>.json`、实体 `<ns>_entity.json` 与 LMS 字段一致
- 效果 `<ns>_effect.json` 为本仓库扩展，字段见 `mcauto-exporter/docs/lms-json.md`
- 进度、日志、错误都在界面内显示

## 使用

1. 把 jar 放进 `mods/`，需要 Fabric API。
2. 进入一个世界。
3. 输入 `/mcauto` 或按界面打开导出器。
4. 左侧点选命名空间；右侧选择模式、类型、尺寸。
5. 点「开始导出」。

### 四种模式

| 模式 | 行为 |
|---|---|
| 完整导出（JSON + 图标） | 渲染图标、写 `_data` PNG，并写出 JSON |
| 只导出 JSON | 不渲染，图标字段为空，只写 JSON |
| 只导出图标 | 只写 `_data` PNG，不写 JSON |
| 导出单个图标 | 打开条目搜索列表，选一个物品/实体/效果，只导它的图 |

### 输出

默认在 `.minecraft/mcauto-export/`，可在 `config/mcauto-exporter.json` 改 `outputDir`。

```text
mcauto-export/
├─ <namespace>.json              物品，JSONL，LMS 字段
├─ <namespace>_entity.json       实体，JSONL，LMS 字段
├─ <namespace>_effect.json       效果，JSONL，扩展字段
├─ _data/<namespace>/<path>_32.png
├─ _data/<namespace>/<path>_128.png
└─ status.json
```

## 构建

需要 JDK 21。仓库根目录的 Gradle wrapper 缺少 `gradle/wrapper` 文件，需用本机 Gradle 9 构建。

```bash
gradle build
```

产物在 `build/libs/`。

开发客户端：

```bash
gradle runClient
```

## 已知限制

- 只支持 1.21.1 Fabric。
- 实体渲染器如果依赖乘客、坐骑、特殊 AI 状态，可能渲染不出来，会在数据里标记。
- 物品、实体按注册名命名空间归属：附属模组复用前置注册项、往前置物品添加创造栏变体或改写前置实体实现时，导出器无法识别内容实际由哪个模组提供，这些条目会归入前置模组目录。
- 结构按 `worldgen/structure` 注册名归属：附属模组通过数据包覆盖或 mixin 替换/改造前置结构时，结构仍归在前置模组下，不会出现在附属模组导出目录；依赖可选模组或运行时条件才注入的结构，条件不满足时不会展开，只写入占位行。
- 结构导出有体积与高度保护上限（当前约 3200 万方块、384 格高）；超过上限的结构会跳过并写入占位行。
- 物品图标取默认 ItemStack，不导出 NBT / 组件变体。
- 配方、附魔暂不导出。

## 许可

- 本仓库代码：MPL-2.0。
- 图标导出的「一帧一个 + GUI 阶段离屏 FBO + 像素读回」做法来自作者自己的 ZHR_SuperDBG，按 MPL-2.0 重新授权。
- LMS（LGPL-3.0）、IRR（GPL-3.0）仅参考公开输出格式与行为，未复制代码。
- Fabric API 为运行时依赖，不打包。

## 第三方组件与许可义务

随 jar 打包（非运行时依赖）：

- **webp-imageio 0.3.3**（Apache-2.0）：`com/luciad/imageio/webp/**` 类与 `native/**` 原生库；许可证全文见 jar 内 `META-INF/licenses/APACHE-2.0-webp-imageio.txt`。
- **libwebp**（BSD-3-Clause）：随 webp-imageio 分发的原生二进制；全文见 `META-INF/licenses/BSD-3-Clause-libwebp.txt`。

运行时不打包：Fabric API（Apache-2.0）。汇总声明与其它说明见仓库根目录 `NOTICE` 及 jar 内 `META-INF/THIRD-PARTY-NOTICES.txt`。
