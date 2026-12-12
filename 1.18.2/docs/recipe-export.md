# 配方导出（1.18.2）

> 适用：Minecraft 1.18.2 / Fabric + Forge
> 字段说明见 [`recipe-json.md`](recipe-json.md)，其它导出类型见 [`export-json.md`](export-json.md)

---

## 1. 定位

给站方资料页的「合成表」区块供数据，只回答一个问题：**这个模组的目标物品是怎么来的？**

- **索引键在产出侧**：一条配方的 `outputs` 里命中目标命名空间的物品，这条配方就整条导出（含别家机器加工它的配方）。
- **一条配方只导一次**：同一条配方产出两个目标物品时不复制行，用 `targets` 数组承载。
- 不做「本模组物品能做成什么」的反向导出，也不做自动上传。

## 2. 依赖反转（硬约束）

`common` **不 import 任何 JEI/REI 类型**。配方枚举、类别、画面重放全部由外部「助手模组」实现，通过
`io.github.zgxhzhr.meowarchive.exporter.recipe.api.RecipeExportApi` 注册进来：

| 角色 | 谁做 |
|---|---|
| `RecipeExportProvider` 实现（枚举配方、绘制类别画面） | 助手模组（fork 过的 JEI 等） |
| 分帧调度、离屏取图、写 JSON/底图 | 本模组 `RecipeBatchExport` |
| 入口可见性 | `RecipeExportApi.available()`：没注册提供方就**不显示**「导出配方」按钮 |

因此：**没有助手模组时，配方入口整体隐藏，物品/实体/效果/流体的导出与 job 自动化完全不受影响。**

## 3. 架构

```text
枚举（提供方）   RecipeManager → 配方 id / 有序性 / Ingredient；助手模组的类别与催化剂
      ↓
重放（提供方）   逐配方把类别画面画到离屏 FBO：1.18.2 传入 PoseStack（本版本没有 GuiGraphics）
      ↓
记录（本模组）   RecipeCollector 记录槽位坐标、物品、文字；RecipeAsset 按内容哈希定键
      ↓
落盘（本模组）   <ns>_recipes.json / <ns>_guis.json / guis/<hash>.png|gif / 预览页
```

`RecipeBatchExport` 每帧只处理固定条数配方（`step(3)`），保证导出期间界面仍然响应；
进度通过 `ExportService.progressFraction()` 暴露给导出界面与 HUD 进度条。

## 4. 平台接线（本版本）

### Forge（1.18.2）

| 环节 | 实现 |
|---|---|
| tick | `TickEvent.ClientTickEvent`（END）：`installStarter` / `installStarterWithMods`、读触发文件、推进导出 |
| 帧内推进 | `RenderGameOverlayEvent.Post`（仅 `ElementType.ALL` 阶段）：`RecipeBatchExport.begin/step/finish` + 画进度条 |
| 触发文件 | 游戏目录 `jei_export.txt`：首行命名空间、次行条数上限、第三行联动模组（逗号分隔）、第四行 `gui` 表示只导底图；读完即删 |
| 命令 | `/meowarchive recipes <命名空间>`（1.18.2 有 `RegisterClientCommandsEvent`） |
| 强制原版纹理 | 导出前清空 `options.resourcePacks` 并 `reloadResourcePacks()`，结束恢复；`-Dmeowarchive.forceVanilla=false` 关闭 |

### Fabric（1.18.2）

同一套流程，事件换成 `ClientTickEvents.END_CLIENT_TICK` + `HudRenderCallback`（每帧 PoseStack）。

### 与 1.19 的 API 差异

1.18.2 的文本组件是 `TextComponent`（`Component.literal` 从 1.19 才有），提示与命令返回值都按本版本 API 构造。

### 为什么必须在帧内

图标与底图要靠离屏 FBO 渲染后读回像素，帧外读回的 framebuffer 是空的，所以 `begin()` 只在渲染回调里调用。

## 5. 流体变体

1.18.2 **没有 1.21 的数据组件**，原版也不存在「药水流体」。能枚举的只有模组自建的变体流体
（典型是 Create 的药水流体）：

- `ForgePlatformHelper.fluidVariants(Fluid)` 只处理注册名为 `*:potion` 的流体；
- 用反射探测 Create `PotionFluidHandler` 的工厂方法（`getPotionFluid` / `getFluidFromPotionItem`），
  再遍历 `ForgeRegistries.POTIONS` 逐个药水类型生成一条变体；
- 变体标识写药水注册名（旧版没有组件 SNBT），`color` 取 `PotionUtils.getColor(...)`；
- **探测失败一律返回空列表**，并在日志写 `FVARIANT|...` 记录原因，绝不伪造变体；
- Fabric 端 `FabricPlatformHelper` 未覆盖 `fluidVariants`，走接口默认实现（空列表）——Fabric 上不存在该模组流体。

## 6. 已知缺口（如实记录）

1. **提供方不在本仓库**：`neoforge`/`forge`/`fabric` 模块都不实现 `RecipeExportProvider`，配方入口在纯净环境下恒为隐藏；这是设计使然（依赖反转）。
2. **底图捕获 API 不同**：1.18.2 的界面绘制是 `PoseStack`，提供方需要按 `RecipeCollector.RecipePainter.paint(PoseStack)` 适配；1.21 的 `GuiGraphics` 在本版本不存在。
3. **药水流体依赖第三方存在性**：Create 未安装或 API 名字不同时，变体列表为空（有 `FVARIANT` 日志可查），不写假数据。
4. **`variant` 不是组件 SNBT**：本版本只能给注册名，跨版本比对时不要与 1.21.1 的 `potion_contents` 混用。
5. **底图动图默认关闭**：`RecipeExportApi.setAnimatedEnabled` 由确认页开关写入；`force-animated.txt` 的逐条强制由提供方读取（本仓库只提供 `setForceAnimated` 入口与 `*_animated-report.txt` 报告）。
