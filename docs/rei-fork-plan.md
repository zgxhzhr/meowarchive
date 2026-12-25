# REI 分支路线（配方导出）

> 决策：配方导出改走 **改造后的 REI**，物品图标仍由本模组的物品导出提供。
> 理由：JEI 的绘制坐标混用相对/绝对两套基准，离屏重放必然错位；在 REI 内部
> 直接改造可以获得"原生绘制"控制权，不必再靠 mixin 抑制和差分反推。

## 1. 许可证事实（已核对）

- 上游仓库：`shedaniel/RoughlyEnoughItems`
- `LICENSE`（分支 `26.2` 原文）：**MIT License**，版权行
  `Copyright (c) 2018, 2019, 2020, 2021, 2022, 2023 shedaniel`
- 附加说明：内置的 **Auto Config 为 Apache License 2.0**
- GitHub API 的 license 字段显示 `NOASSERTION`，是因为 LICENSE 末尾
  混有 Apache 2.0 说明导致自动识别失败，不影响 MIT 认定

### 必须遵守的义务

### MIT 的强制义务（只有这一条）

MIT 原文：`The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.`

即**分发时保留版权行与许可声明**。除此之外 MIT 不要求开源、不要求提供源码、
不要求标注修改、不要求衍生作品沿用同一许可——那些是 GPL/MPL 一类的义务。

### Apache 2.0 部分（内置 Auto Config）

需保留其许可文本与归属声明（NOTICE，如有），不得按 MPL-2.0 重新授权。

### 我们主动做的（不是义务）

- 仓库根保留 `LICENSE`（MIT 原文）
- 新增 `NOTICE.md`：fork 来源、上游提交 hash、改动清单、MIT/Apache-2.0 分区
- 改动文件头加一行：`// Modified by MeowArchive on <date>, see NOTICE.md`
- 发布 jar 附 `LICENSE` 与 `NOTICE.md`

理由：这个 fork 会以同名分发，不标注容易让使用者误以为是上游原版。
但必须说清楚：**除"保留版权与许可声明"外，其余都不是 MIT 的要求**。

## 2. 分工边界

| 产出 | 来源 |
|---|---|
| 物品图标 `icon32` / 封面 | 本模组现有导出（`ItemIconRenderer`，已验证稳定） |
| 配方画面（干净底图） | 改造后的 REI 直接渲染 |
| 配方结构（输入/输出/机器/催化剂） | 改造后的 REI 导出 |
| 槽位坐标 | REI 渲染时直接上报（原生坐标，不再反推） |
| 预览页 / JSON 归档 | 本模组现有 `RecipePreviewWriter` / `RecipeArchiveWriter` |

不在 REI 侧做的：图标渲染、HTML 生成、命名空间筛选、产出物过滤。

## 3. 改造点（待逐个确认落点）

1. **物品"渲染为空"开关**
   REI 的槽位渲染入口（`Slot`/`SlotRenderer` 一类）加一个全局标记：
   为真时跳过物品绘制但保留槽位底图。比 mixin 干净，且不会漏掉批量渲染路径。

2. **配方画面捕获接口**
   在 REI 里暴露"把当前显示的配方渲染成图片 + 上报每个槽位的像素矩形"的 API，
   供本模组调用；REI 本来就持有全部布局信息，坐标天然准确。

3. **配方结构导出**
   遍历 REI 的 `RecipeRegistry`/显示类别，输出本模组需要的 JSON 结构
   （输入类型、标签、数量、机器、催化剂）。

4. **触发入口**
   通过 REI 插件 API 或本模组的命令入口触发，避免依赖界面操作。

## 4. 里程碑

- M1：fork 落地，能编译出与上游一致的 1.21.1 产物
- M2：`渲染为空` 开关可用，导出图只含底图
- M3：配方画面 + 槽位坐标导出接口可用
- M4：本模组接上 REI 提供方（`RecipeProvider` 的 REI 实现）
- M5：Create 命名空间全量验证，图像与游戏内一致

## 5. 与现有 JEI 路径的关系

现有 JEI 抓帧路径保留为可用实现（`recipeRenderImages` 控制），
REI 路径作为目标实现并行开发；切换时通过 `RecipeProviders` 选择实现，
不删除 JEI 代码，避免一次改动同时动两套。

## 6. 未决问题

- REI 对应 Minecraft 1.21.1 的上游分支/版本号需确认（当前默认分支为 `26.2`）
- REI 是否已有成熟的"导出显示内容"API，若有则优先复用而不是新增
- fork 仓库放哪（本地路径 / 远端），以及是否作为独立构建产物发布

