# Meow Archive Exporter

Minecraft **1.8.9 / Forge** 模组：在游戏内导出物品、方块、实体、BUFF/DEBUFF 的图标与数据，JSON 字段按模组资料页展示需要导出。导出功能只在客户端运行；因为模组注册了物品「喵呜机」，它不是纯客户端模组。

Mozilla Public License 2.0（MPL-2.0）。

## 功能

- 物品 / 方块（ItemBlock）图标：32×32、128×128，GUI 内真实渲染
- 实体图标：默认「虚空生成」渲染（在专用虚空维度真实生成实体，等客户端同步后用单实体渲染逻辑出图，采用斜俯视角），可切换为离屏渲染；失败/空白会标记
- 虚空生成会临时移动玩家并在结束后还原；对拒绝原版朝向字段的实体自动回退默认视角
- 无名字且分类为 MISC 的技术性实体固定跳过，不写入 JSON（不提供界面开关）
- BUFF / DEBUFF 图标：读取原版状态效果图标精灵表，NEAREST 放大，并校验颜色数
- 物品 `<ns>/<ns>_items.json`、实体 `<ns>/<ns>_entities.json` 为每行一条的 JSON
- 物品 / 方块变体：从创造物品栏与搜索页抓取真实 ItemStack 并按 NBT 去重，每个变体一行 JSONL；搜索页补充项会与同物品已有条目按真实图标比对，同图不新增行；`registerName` 可直接用于 `/give`
- 物品 / 方块 / 流体图标统一成对输出：检测到动画纹理时只输出 128 / 32 一对动图；没有动画时只输出 128 / 32 一对静态 PNG；同一尺寸不会同时保留两种形态，重新导出会清理旧的重复文件
- 结构 / 群系 / 维度：导出定义、结构与地形切片并生成独立 3D 预览 HTML；失败条目写入对应 JSONL 占位行（1.7.10~1.13.2 群系/维度切片按特征合成，1.14.4+ 为真实地表切片）
- 效果 `<ns>/<ns>_effects.json` 为缩进的 JSON 数组，字段见源码注释
- 预览页 `<ns>/preview.html`：单文件、图标内嵌，可筛选/搜索，点卡片复制注册名
- 失败、无可见模型与可疑条目写入 `failures.txt`，`status.json` 同步列出注册名与原因
- 进度、日志、错误都在界面内显示

## 使用

1. 把 jar 放进 `mods/`。需要 Forge 11.15.1.2318（1.8.9），无需其他前置。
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

- 导出界面右侧可勾选「结构」「群系」「维度」；它们在图标 / JSON 导出后接着执行，进度与失败明细独立显示。
- 结构：导出世界生成结构、裸模板、拼图结构与追加部件，生成 `structures/<path>.html` 三维预览（单文件 WebGL2 渲染器）；多格方块在每格返回同一份完整模型时只绘制主格一次，模型内正反成对的面分组开启背面剔除以消除交叉面（花瓣等）闪烁；超过体积 / 高度上限或依赖条件不满足的条目写入 `<ns>_structures.jsonl` 占位行。
- 结构内实体贴片：选区导出与维度采样会把范围内的非玩家实体（类型、坐标、NBT）写进 `entities`；预览页为每个实体写 `entities[].box` 拾取框，能用 `EntityIconRenderer` 离屏渲染出图的实体再写入 `entitySprites` 贴片（`[x,y,z,宽,高,u0,v0,u1,v1,常显?]`，脚底中心定位、UV 向内收半像素，最多 96 张）。贴片取 64 像素透明图并裁掉透明边，按相机水平方向展开成公告板，显示尺寸按实体碰撞箱较长边与裁剪图比例还原、底边对齐脚底。
- 实体预览交互：画作贴片第 10 项为 `true`，作为常显装饰，不受「生物」开关（按钮或 V 键）影响；普通贴片默认关闭。开启后可悬停/点击查看类型、坐标、显示尺寸与 NBT，实体与方块按距离择优拾取；层切会隐藏并取消拾取脚底高于切面的实体；`#ent` 实体清单点击同样可看详情（含无贴片实体）。旧导出缺少 `entitySprites`、`box` 或第 10 项时仍可打开：无贴片时只列清单；旧 9 项贴片按画作类型补常显标记、按贴片尺寸补拾取框。
- 群系：优先扫描三个原版镜像维度，再扫描真实原版维度（可发现 Lithostitched 等按维度注入的模组群系）和模组维度；切片取 2×2 区块真实地形。找不到群系位置或采样维度没有地表时只导出定义与色卡元数据，并在 `meta.terrain` 说明原因。
- 维度：直接使用真实维度生成 2×2 区块地形切片，并导出定义与维度类型元数据。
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
  "exitWhenDone": false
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
| `requiredMods` | 必需前置模组 id 数组；缺失时预检失败 |
| `loader` | 期望加载器，本版本固定为 `forge`；留空不检查 |
| `minMemoryMb` | 最低最大堆内存（MB），默认 `1024`；`0` 表示不检查 |

自动配置只覆盖本次运行的内存值，不会写回 `config/meowarchive.json`。

`timeoutSeconds`：硬超时秒数，默认 `0`（不启用）；到期写 `timeout` 并以退出码 3 结束。
`heartbeatSeconds`：`heartbeat` 事件间隔，默认 `30`；`0` 表示不写。
`resume`：为 `true` 时复用 `outputDir` 中已有的 PNG/GIF，只补缺失尺寸。
`-Dmeowarchive.job=<path>` 可指定 job 文件，字段与自动导出配置相同，且优先于本文件。

### 无人值守与退出码

`exitWhenDone` 为 `true` 时，流程结束后按退出码关闭客户端：

| code | 含义 |
|---|---|
| 0 | 导出完成（允许个别条目失败） |
| 1 | 导出启动失败或致命导出失败 |
| 2 | 进入 / 创建世界失败 |
| 3 | 超时（`timeoutSeconds`） |
| 4 | 预检失败（Java / loader / 前置模组 / 内存 / 输出目录） |

自动配置存在时，首次 tick 会先执行预检：Java 主版本、`loader`、`requiredMods`、
最大堆 `minMemoryMb`（`0` 表示不检查）与输出目录可写。失败写 `preflight_failed` 事件；
`exitWhenDone: true` 时 3 秒后以退出码 4 退出，否则只停用自动流程、保留客户端。

过程事件追加写入 `<output>/events.jsonl`（每行一个 JSON，含 `ts`、`run`、`event`）。
关键事件：`config`、`preflight`、`preflight_failed`、`world`、`world_failed`、
`export_start`、`export_done`、`export_failed`、`heartbeat`、`resume`、
`timeout`、`target_error`、`exit`。

### 虚空拍照与视角锁定

实体图标默认在独立维度真实召唤实体后拍照。拍照期间会临时锁定第一人称、FOV=70、
视角摇晃并释放鼠标，导出结束/取消/失败时恢复；鼠标和第三人称设置不会改变构图。
`config/meowarchive.json` 中：

| 字段 | 说明 |
|---|---|
| `voidCapture` | 是否启用虚空拍照，默认 `true`；`false` 时实体图标全部走离屏渲染 |
| `voidCaptureQuality` | `false`（默认）速度优先=固定位置；`true` 质量优先=每次换槽位，槽位号持久化在 `config/meowarchive-void-position.json` |

## 构建

需要 JDK 8；ForgeGradle 2.1 只支持到 Gradle 2.14.1，仓库自带对应 wrapper。

```bash
./gradlew build
```

产物在 `build/libs/meowarchive-forge-1.8.9-1.0.0.jar`。

开发客户端：

```bash
./gradlew runClient
```

## 项目结构

```text
src/main/java/       导出逻辑、界面与平台代码
src/main/resources/  mcmod.info、语言文件、物品模型与贴图
```

## 1.8.9 移植要点

- Forge 包名是 `net.minecraftforge.fml.*`（不再是 `cpw.mods.fml.*`），所有事件都走 `MinecraftForge.EVENT_BUS`。
- 物品必须显式登记模型：`GameRegistry.registerItem(item, "meowarchive:miao_wu_ji")`（带命名空间）+ `ModelLoader.setCustomModelResourceLocation(..., "inventory")`，否则显示黑紫缺失模型。
- 物品模型 `models/item/miao_wu_ji.json` 使用 `builtin/generated` 父模型，贴图在 `textures/items/`。
- 语言文件仍是 `lang/en_US.lang` / `lang/zh_CN.lang`（大写地区码）。

## 已知限制

- 支持 1.8.9 的 Forge。导出在客户端执行；模组注册了物品「喵呜机」，不是纯客户端模组，客户端与服务端需保持一致。
- 实体渲染器如果依赖乘客、坐骑、特殊 AI 状态，可能渲染不出来，会在数据里标记。
- 物品、实体按注册名命名空间归属：附属模组复用前置注册项、往前置物品添加创造栏变体或改写前置实体实现时，导出器无法识别内容实际由哪个模组提供，这些条目会归入前置模组目录。
- 结构按 `worldgen/structure` 注册名归属：附属模组通过数据包覆盖或 mixin 替换/改造前置结构时，结构仍归在前置模组下，不会出现在附属模组导出目录；依赖可选模组或运行时条件才注入的结构，条件不满足时不会展开，只写入占位行。
- 群系按群系源采样位置切片：只靠运行时事件动态替换、且当前世界群系源里不存在的群系，以及使用自定义生成器但当前没有地表的维度（如虚空或迷宫未初始化）里的群系，只能导出定义与色卡元数据，并在 `meta.terrain` 说明原因。
- 为发现按维度注入的群系和稀有群系，导出器会扫描真实原版维度并可能在其采样点生成少量 2×2 区块。
- 结构导出有体积与高度保护上限（当前约 3200 万方块、384 格高）；超过上限的结构会跳过并写入占位行。
- 结构预览的多格模型去重依赖状态 id 中的 `part`/`half`/`segment`/`piece`/`section`/`position`/`side`/`master`/`controller`/`dummy`/`slave`/`proxy` 属性（1.8.9 的 `IBlockState.toString()` 形如 `mod:block[facing=north,half=head]`）以及部件几何、朝向与其余状态完全一致；缺少主格、上下半/头脚方向或几何不匹配、仅边缘越界时保留原模型。预览里成对反向面才会开启背面剔除，单面几何仍双面显示。
- 结构/群系/维度预览中的实体只做贴片：旧版没有可替换的实体顶点录制入口，不读取 `ModelBase`/`ModelRenderer` 部件生成三维主模型（1.14.4 的部件读取方案未移植），也没有 GeckoLib 专项适配。贴片由 `EntityIconRenderer` 离屏渲染，覆盖普通与模组实体，只呈现默认朝向/姿态，缺少侧面与背面，不还原动画、装备与发光层；贴片上限 96 张，超限、全透明或没有可用实例（例如没有现场实体的模板、NBT 无法复原）时只保留类型/坐标/NBT 与空 `box`。日志「结构实体预览：贴片 N，失败 M」按本次快照计数（贴片路径无三维主模型计数）。维度切片采样范围内若存在非玩家实体，也会写入 `entities` 并尝试生成贴片；玩家实体不采集。以上只做了离线编译与网页脚本验证，未在游戏客户端实测。
- 物品默认条目是不带 NBT 的默认 ItemStack；NBT / 元数据变体从创造物品栏与搜索页抓取，抓不到就不展开。1.8.9 的搜索页由创造栏界面自行组装，这里复刻同样的收集逻辑（遍历物品注册表对每个有创造栏的物品调用 `getSubItems(item, null, list)`，再补上全部附魔书），只收集带 NBT 的栈；补充候选只保留带 NBT、且所有请求尺寸的完整图标编码（含动图标志）与同物品已有条目都不同的项，同图、缺图或无可比基准的候选不写入 JSON/索引/计数，分类页来源不会被搜索项覆盖。
- 配方、附魔暂不导出：1.8.9 未接入配方导出（1.13+ 的 Forge 端提供只含配方数据的最小导出）。

## 许可

- 本仓库代码：MPL-2.0。
- 物品贴图 `assets/meowarchive/textures/items/miao_wu_ji.png` 为项目作者自制素材，随本仓库以 MPL-2.0 授权。
- 图标导出的「一帧一个 + 离屏 FBO + 像素读回」做法来自作者自己的 ZHR_SuperDBG，按 MPL-2.0 重新授权。

## 第三方组件与许可义务

随 jar 打包（非运行时依赖）：

- **webp-imageio 0.3.3**（Apache-2.0）：`com/luciad/imageio/webp/**` 类与 `native/**` 原生库；许可证全文见 jar 内 `META-INF/licenses/APACHE-2.0-webp-imageio.txt`。
- **libwebp**（BSD-3-Clause）：随 webp-imageio 分发的原生二进制；全文见 `META-INF/licenses/BSD-3-Clause-libwebp.txt`。

运行时不打包：Fabric API（Apache-2.0）。汇总声明与其它说明见仓库根目录 `NOTICE` 及 jar 内 `META-INF/THIRD-PARTY-NOTICES.txt`。
