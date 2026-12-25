# 配方导出设计稿

> 目标版本：Minecraft 1.20.6 / Fabric、Forge、NeoForge 三端均已接线
> 状态：设计稿；实装与本文的差异见 §10，产物字段以 `recipe-json.md` 为准
> 上位文档：`architecture.md`（本稿是它的 v1.1 章节展开）

---

## 1. 定位

给站方资料页的「合成表」区块供数据，回答一个问题：

> **这个模组的某个物品，是怎么来的？**

反向不回答。本模组物品能做成什么，不导出。

由此推出的两条硬结论：

1. **索引键在产出侧。** 一条配方的 `outputs` 里只要出现目标模组的物品，这条配方就整条导出——包含别的模组的机器加工它的配方。
2. **一条配方只导一次。** 同一条配方若同时产出两个目标物品，不复制两行（单行几十 KB，复制代价过高），用 `targets` 数组承载。

### 非目标

- 不做「本模组物品能做成什么」的产出方向；
- 不做服务端导出、不做自动上传、不做页面正文；
- 不吞并 JEI / REI（见 §9 末行的取舍记录）；
- 不反射游戏类，不静态解析配方 jar / 数据包文件——配方走**运行时** `RecipeManager`（见 §3.1），不自己解包读 JSON。

---

## 2. 已定决策

| 决策点 | 结论 |
|---|---|
| 索引键 | 产出侧 |
| 读取端 | JEI + REI 双支持，运行时择一；不吞并，走门控绘制拦截 |
| 配方真值 | `RecipeManager`（1.13 数据包改革的产物）优先：`recipeId`、`shapeless`、`pattern`、item/tag 判定以它为准；JEI/REI 只补它没有的 |
| 两层关系 | 并集，不是主从：RM 有而 JEI 没画的照导（标 `displayedBy:"none"`） |
| 素材 | 资产表：背景与物品图都按字节/内容哈希定键；配方行只留引用 |
| 资产落地形态 | 默认单文件双段（`kind: asset` + `kind: recipe`），另留 `sidecar` / `inline` 两种配置 |
| 背景去重 | 仅当捕获出的背景图**字节完全一致**时才只存一份 |
| 物品图去重 | 按**内容哈希**（渲染结果 PNG 的 sha256），与背景图同一套键；实测 3997 次渲染 → 2107 张不同的图 |
| 图标尺寸 | 输入与机器只出 32；产出物出 32 + 128 |
| 有序/无序 | `shapeless` 三态字段，只在能判定的类别出现；缺失 = 不适用或未知，禁止反推 |
| 输入 | 数组可多个，每条带 `slot`；物品自带标签（`itemTags`）与标签型输入（`tag`）严格分开 |
| 产出物 | 数组可多个，一律写具体 `registerName`，不接受矿物词典；标签输出展开并标 `expandedFromTag` |
| 机器 | 每条配方记录机器名、所属命名空间、模组显示名、`vanilla`/`mod` 判定、机器图标 |
| 物品图 | 拦截到 `ItemStack` 后按 32/128 重渲，不从截图抠 |
| 标签输入 | 保留 `tag` 并枚举全部候选 |
| 隐藏配方 | 全部导出，标 `hidden` 字段，由站点决定是否展示 |
| 模式 | 全量导出 + 单物品模式 |
| 加载器顺序 | 1.20.6 三端（Fabric / Forge / NeoForge）同时接线 |
| 旧方案 | 无历史包袱，新导出即唯一口径 |

---

## 3. 架构

```text
枚举层 A：配方真值（RecipeManager，1.13 数据包改革的产物）
  客户端 RecipeManager → Collection<RecipeHolder<?>>
  每条给：稳定 id（<ns>:<path>）、recipe 对象、recipe type、codec 里的 pattern / ingredients
        ↓ 数据驱动配方以它为准：id、shapeless、item·tag 判定、格子
枚举层 B：可见集合与类别（JEI / REI）
  JEI:  IRecipeManager.createRecipeCategoryLookup / createRecipeLookup
  REI:  CategoryRegistry / DisplayRegistry
        ↓ 只补"RM 里没有的"（不进配方系统的模组机器）+ 可见性 + 类别与机器
捕获层（一份，与 JEI/REI 无关）
  逐 category × 逐 recipe 主动重放：
    构造 slots view / display → category.draw(GuiGraphics, …) → 离屏 FBO
    门控 mixin 在捕获窗口内记录 renderItem / drawString / blit / fill
        ↓ 得到：格子坐标、实际 ItemStack、画上去的文字、背景贴图路径与矩形
产出层（复用现有管线）
  ItemIconRenderer 重渲 32/128（带缓存）
  ArchiveWriter 写 <ns>/<ns>_recipes.json
```

### 3.1 权威性排序

两层是**并集**，不是主从：

| 层 | 管什么 | 缺了会怎样 |
|---|---|---|
| `RecipeManager` | 数据驱动配方的内容真值：`recipeId`、`shapeless`、`pattern`、`item` / `tag` 的判定 | 只能靠槽位哈希和几何猜，`shapeless` 直接判不出 |
| JEI / REI | ① 不进配方系统的模组机器配方；② 可见性（`hidden`）；③ 类别、机器、背景 | 那批机器配方整块丢失 |
| 绘制拦截 | 条件文字、背景位图、真实槽位坐标 | 只有结构没有画面，条件全部缺失 |

具体规则：

- **RM 里有的、JEI 没画的**：内容仍然是真的，照导。这类没有画面，`displayedBy: "none"`、`machine` 缺省、无背景。
- **JEI 能画、RM 里没有的**：照导，结构字段（`shapeless` 等）缺失或留空，不猜。
- **两边都有**：RM 出结构，JEI 出画面与可见性。JEI 的配方对象通常就是 RM 里同一个 `value()` 实例，对齐成本低。
- **`hidden` 取自 JEI 的可见性**，但**不参与过滤**——已定隐藏配方全部导出，JEI 只是被问"你藏没藏"。

### 3.2 为什么必须「主动重放」

旁观真实界面等于要求有人坐在那儿翻页，job / 无人值守模式直接死掉。所以是由导出器自己调用 `category.draw(...)` 渲染进离屏 buffer，mixin 只负责记录，不依赖界面当前显示第几页。

### 3.3 降级路径

少数类别的 `draw()` 会摸 `Minecraft.getInstance().screen` 或依赖真实布局状态，离屏重放可能抛异常。策略是**按类别隔离**：这类类别降级为「打开真实配方界面逐页翻」的慢路径，并写 `recipe_category_fallback` 事件，不中断整体导出。REI 的 display 渲染语义与 JEI 差别较大，降级路径大概率先在 REI 上用到。

### 3.4 门控 mixin

四个注入点，**仅在捕获会话窗口内启用**，正常游戏零开销、零行为改变：

| 注入点 | 用途 |
|---|---|
| `GuiGraphics.renderItem` / `renderItemDecorations` | 格子实际显示的 ItemStack + 精确像素坐标 |
| `GuiGraphics.drawString` / `Font.drawInBatch` | 画上去的文字 + 坐标 + 颜色（「20%」「EU/t」「温度」） |
| `GuiGraphics.blit(...)` | 背景贴图的 ResourceLocation + 目标矩形 |
| `GuiGraphics.fill` | 槽位高亮框、进度条、箭头区域 |

这条是对 `architecture.md` §8「v1 尽量零 Mixin」的**明确破例**，理由与边界都写在本节，实现时不得扩散到导出流程之外。

### 3.5 已核对的 JEI 19.76.1.481 API 事实

用 `javap` 直接读 jar 得到的签名，不是记忆。容易记错的几条：

| 事实 | 影响 |
|---|---|
| `RecipeType.createFromVanilla(...)` 返回 `RecipeType<RecipeHolder<R>>` | JEI 手里的配方对象**本身就是 `RecipeHolder`**，`recipeId` 与 `RecipeManager` 天然对齐，不用哈希 |
| `IRecipeCategory.getRegistryName(T)` / `getSourceRecipeIds(T)` | 拿不到 `RecipeHolder` 时的 id 兜底 |
| 催化剂不在 category 上，走 `IRecipeManager.createRecipeCatalystLookup(RecipeType)` | 旧 API 的 `getRecipeCatalysts()` 已不存在，照旧写会编译不过 |
| `IRecipeSlotView.getTagKey()` 返回 `Optional<TagKey<?>>` | `tag` / `any` / `item` 三分**有官方判据**，不用从候选数量反推。**但这是 19.42+ 才有的方法**，19.39 及更早没有 |
| `IRecipeSlotView` **没有坐标 getter** | 槽位坐标只能靠绘制拦截；API 只给顺序（`getSlotViews()` 的列表序），正好当 `slot` 索引 |
| `IRecipeCategory.getTooltipStrings(recipe, slotsView, mouseX, mouseY)` 需要鼠标坐标 | 想用 tooltip 抓条件就得网格扫描，进一步说明拦截是更划算的路 |

---

## 4. 数据格式

### 4.1 文件名

`<output>/<ns>/<ns>_recipes.json`，JSON Lines，与 items / entities / fluids 同构。

### 4.2 行结构

```json
{"kind":"recipe","targets":["example:ruby"],
 "recipeId":"example:ruby_from_iron",
 "shapeless":false,
 "machine":{"categoryId":"minecraft:crafting","name":"工作台","englishName":"Crafting Table","namespace":"minecraft","modName":"Minecraft","source":"vanilla","icon":"icon:minecraft:crafting_table@32","catalysts":["minecraft:crafting_table"]},
 "outputs":[{"registerName":"example:ruby","name":"红宝石","englishName":"Ruby","count":2,"icon32":"icon:example:ruby@32","icon128":"icon:example:ruby@128"}],
 "inputs":[{"slot":0,"kind":"item","registerName":"minecraft:iron_ingot","name":"铁锭","englishName":"Iron Ingot","count":2,"itemTags":["c:ingots/iron"],"icon32":"icon:minecraft:iron_ingot@32"},
           {"slot":1,"kind":"tag","tag":"minecraft:planks","count":4,"candidates":["minecraft:oak_planks","minecraft:spruce_planks"],"icon32":"icon:minecraft:oak_planks@32"},
           {"slot":2,"kind":"fluid","fluid":"minecraft:water","amount":1000,"icon32":"icon:minecraft:water@32"}],
 "slots":[{"role":"INPUT","index":0,"x":30,"y":17,"w":16,"h":16}],
 "texts":[{"text":"20%","x":80,"y":40}],
 "background":"bg:a1b2c3d4e5f60718",
 "hidden":false,
 "displayedBy":"jei",
 "source":{"provider":"jei","providerVersion":"19.21.0"}}
```

`icon:*` 与 `bg:*` 是资产表里的引用键，资产行本身见 §4.5。

字段说明：

| 字段 | 说明 |
|---|---|
| `kind` | 固定 `recipe`，与资产行的 `asset` 区分 |
| `targets` | 本条配方命中的目标模组物品；下游按它建索引。**同一物品出现在多行是正常的**——一个物品常有多种获取方式，导出器不做物品级聚合 |
| `recipeId` | **优先 `RecipeHolder.id()`**（`<ns>:<path>`，稳定且可追溯）；RM 里没有的（模组自维护配方）退回 `sha256(categoryId + 槽位内容规范串)` 前 16 位 |
| `shapeless` | 有序 / 无序。**只对能判定的类别出现**，判定边界见 §4.6；字段缺失 = 不适用或未知，不等于 `false` |
| `machine.categoryId` | 配方类别的 uid（JEI `RecipeType.getUid()` / REI `CategoryIdentifier`），是机器身份的主键 |
| `machine.name` | 机器显示名，`zh_cn` 优先，回退 `en_us` |
| `machine.englishName` | 机器英文名 |
| `machine.namespace` | 机器所属命名空间；**可能与目标模组不同**（别家机器加工本模组物品正是要导的场景） |
| `machine.modName` | 所属模组显示名，走现有 `IPlatformHelper.modName(ns)`，无需新平台代码 |
| `machine.source` | `vanilla` / `mod`：命名空间为 `minecraft` 即 `vanilla`，其余 `mod`。站点据此区分「原版工作台」和「XX模组压矿机」 |
| `machine.icon` | 机器图标引用（32）。取首个催化剂物品；无催化剂时用类别图标兜底，都没有则空串 |
| `machine.catalysts` | `IRecipeManager.createRecipeCatalystLookup(recipeType)`——**1.21.1 的催化剂不在 category 上**，旧 API 的 `getRecipeCatalysts()` 已经不存在 | 空数组 |
| `alsoDisplayedBy` | 同一配方被多个类别收录时，除主类别外的其余类别 id（字典序）。绝大多数行为空数组或缺失 |
| `outputs` | 数组，可以多个。**一律写具体 `registerName`**，不出现矿物词典；输出本身是标签时的处理见 §4.6 |
| `outputs[].icon128` | 只给产出物出 128 图（站点资料页的主图）；输入只出 32，省掉九成冗余渲染 |
| `inputs` | 数组，可以多个；每个条目**必须带 `slot`** |
| `inputs[].slot` | 指向 `slots[]` 的 `index`。有序配方靠它定格子，无序配方靠它定显示顺序——不能依赖数组下标隐式对齐 |
| `inputs[].kind` | `item` / `tag` / `any` / `fluid` / `energy`，见 §4.6 |
| `inputs[].itemTags` | **该物品自身携带的标签**（原矿物词典），纯元数据，**不代表这条配方接受整个标签**。没有为空数组 |
| `inputs[].candidates` | 仅 `tag` / `any` 才有：该槽位接受的全部候选，**不折叠成单个代表**；`icon32` 取首个候选 |
| `slots` | 来自拦截到的绘制坐标，不靠反推 |
| `texts` | 类别自绘的全部文字；`chanceText` 是从中按输出槽矩形内正则抽出的百分比，抽不到则缺省 |
| `hidden` | 隐藏配方 / 信息类展示标记。**取自 JEI/REI，但不参与过滤** |
| `displayedBy` | `jei` / `rei` / `none`。`none` = 配方在 `RecipeManager` 里有、但没有任何界面画它：结构是真值，画面没有 |
| `source` | 产地指纹，便于复现 |

**`itemTags` 与 `tag` 是两个不同的东西，不能混：**

| | 含义 | 字段 |
|---|---|---|
| 物品自带标签 | 这块铁锭属于 `c:ingots/iron`；换一块铁锭来配方照跑，但配方本身写的就是铁锭 | `inputs[].itemTags` |
| 标签型输入 | 这个槽位接受 `minecraft:planks` 里任意一种；配方本身没指定具体物品 | `inputs[].kind="tag"` + `tag` + `candidates` |

有些模组只写具体注册名，JEI 给的 Ingredient 只有一个元素——这种一律是 `kind:"item"`，**不能因为该物品恰好带标签就升级成 `tag`**。

### 4.3 机器来源

「机器」和「配方类别」在 JEI/REI 里是两件事，必须分开取，否则跨模组的场景会串：

| 取什么 | 从哪取 | 缺失时 |
|---|---|---|
| `machine.categoryId` | 类别 uid | **无类别时整个 `machine` 不出现**（RM 有配方但没界面画它），此时 `displayedBy` 必为 `none` |
| `machine.name` | 类别标题 | 回退 `categoryId` |
| `machine.catalysts` | `createRecipeCatalystLookup(recipeType)`（1.21.1 催化剂不在 category 上） | 空数组 |
| `machine.icon` | 首个催化物物品的 32/128 渲染图 | 回退类别图标的渲染图；再缺写空串 |
| `machine.namespace` | 催化物 id 的命名空间；无催化物时退回类别 uid 的命名空间 | — |
| `machine.modName` | `IPlatformHelper.modName(ns)` | 回退命名空间 |
| `machine.source` | `namespace.equals("minecraft")` → `vanilla`，否则 `mod` | — |

要点：

- **原版判定看命名空间，不看名字**。别用「工作台」「熔炉」这种中文名做判断，站点改译名就崩。
- **`machine.namespace` 允许不等于被导模组**。本模组物品被别的模组机器加工时，导出的正是别家的机器与别家的背景——这是价值最高的一部分，不要过滤掉。
- 少数类别没有催化物（信息类展示、纯逻辑类别），此时 `icon` 为空串、`source` 仍按命名空间给出，站点自己决定怎么显示。
- 站点侧可以按 `machine.namespace` + `machine.categoryId` 分组，用 `machine.icon` 做分组表头。

### 4.4 背景去重

键 = **捕获出的背景 PNG 字节 sha256** 前 16 位，写进资产表，引用键形如 `bg:a1b2c3d4e5f60718`。

前提是不变量：捕获时鼠标置于 `(-1,-1)`、关闭 hover 高亮、固定 GUI scale = 1。否则同一背景两次捕获不可能逐像素一致，哈希永不相等，去重等于没做。

### 4.5 资产表（已定）

**一张表同时承载两类键**，这是本节的核心，也是「一个表能不能同时解决背景和物品图重复」的答案：

| 资产 | 键 | 说明 |
|---|---|---|
| 背景图 | `bg:` + 字节 sha256 | 捕获来的位图，字节一致才算同一张 |
| 物品图 | `icon:` + 字节 sha256 | 重渲出来的位图，同样按内容定键 |

**为什么物品图也按内容定键（2026-12-08 实测推翻的方案）**：最初设计是"按身份键（注册名 + 数据组件 + 尺寸）"，理由听起来成立——重渲是幂等的，同一物品必然出同一张图。但实机数据是反的：

- `stack.getComponents()` 反映的是**运行时组件补丁**，不是外观。同一个物品的不同实例算出不同哈希，不同物品（`acacia_boat` 与 `acacia_chest_boat`）又共用一个哈希。
- 结果 3997 个图标只对应 2113 张不同的图，近一半是同一张图存了多份。
- 改成内容哈希后降到 2107 个资产（渲染数不变），文件从 9.08 MB 降到 6.89 MB，悬空引用 0。

内容键还有个附带好处：`key` 就是内容哈希，天然可做站点图床文件名，重复上传幂等。

只做「类别侧车」解决不了物品图——物品图是跨配方、跨类别重复的（`minecraft:iron_ingot` 会在上千条配方里出现），必须靠资产表。

#### 落地形态：默认单文件双段

> 实装已偏离本节：当前固定 `INLINE`，且底图按布局归并进 `<ns>_guis.json`，不使用 `kind:"asset"` 行。以 §10 与 `recipe-json.md` 为准。

| 形态 | 结构 | 启用条件 |
|---|---|---|
| **A 单文件双段（默认）** | 同一个 JSONL：前 N 行 `"kind":"asset"`，其余 `"kind":"recipe"` | 保住了「一个文件搞定」的初衷，站点只需能读一个文件；仍可流式 |
| B 侧车文件 | `<ns>_recipes.json` + `<ns>_recipe_assets.json` | 站点确认能读两个文件后再切；重跑时可按哈希增量重传，只传变了的资产 |
| C 全内联 | 资产 base64 直接写回每个配方行 | 仅当下游解析器完全不认 `kind` 字段时的兼容模式，体积大一个量级 |

由配置项 `recipeAssetLayout: dual | sidecar | inline` 控制，默认 `dual`。三种形态的配方行结构完全一致，只是资产引用后面跟不跟 base64。

#### 资产行结构

```json
{"kind":"asset","key":"bg:a1b2c3d4e5f60718","type":"background","format":"png","w":176,"h":166,"image":"<b64>"}
{"kind":"asset","key":"icon:minecraft:iron_ingot@32","type":"icon","format":"png","w":32,"h":32,"image":"<b64>"}
{"kind":"asset","key":"icon:example:ruby@128","type":"icon","format":"png","w":128,"h":128,"image":"<b64>"}
```

- `type` 仅两种：`background` / `icon`；
- `key` 全局唯一，同一文件内不重复出现；
- 图标只出实际被引用的尺寸：输入与机器 32，产出物 32 + 128。

#### 体积账（2000 条配方、同类背景 30 KB、每条 9 输入）

| 形态 | 粗算 |
|---|---|
| C 全内联 | ≈ 90 MB |
| A / B | 背景 30 KB × 类别数 + 约 500 个不同物品图标 × 1.5 KB ≈ 0.75 MB + 配方行 1 KB × 2000 = 2 MB → **≈ 3 MB** |

差 30 倍。两个附带收益比省体积更值钱：

1. `key` 是内容哈希，天然可当站点图床文件名，重复上传幂等；
2. 配方行降到约 1 KB 后，人工抽查、`diff` 两次导出的差异才可行——90 MB 的单行文件做不到。

**不要**把资产表写成一行巨型 JSON 数组：流式解析与内存都吃亏，这也是 A 采用「多行资产行」而非「首行一个大对象」的原因。

下游解析顺序（A 形态）：先扫一遍收 `kind=="asset"` 建表，再流式处理 `kind=="recipe"`，遇到未命中引用就报错而不是静默跳过。

### 4.6 有序/无序、输入类型、输出展开

#### 有序还是无序

`shapeless` 是**三态**，不是布尔：

| 值 | 含义 |
|---|---|
| `false` | 有序，格子位置有意义（相对位置不能换） |
| `true` | 无序，格子位置只是显示位，换位不影响配方 |
| 字段缺失 | 不适用（熔炉、压矿机这类本来就只有一个输入槽）或无法判定 |

判定来源，按权威性排序：

1. **`RecipeManager` 的配方对象**（最权威，1.13 数据包改革后配方就是数据）：`RecipeHolder.value()` 是 `ShapedRecipe` 还是 `ShapelessRecipe`，一张 `instanceof` 定死。有序配方还能顺带从 `pattern` 拿到精确网格，连槽位坐标都不用等渲染。
2. **配方 codec 的显式字段**：部分模组的机器配方自己也用 codec 声明了形状（如 `"shapeless": true`），能读到就用——但这是模组自愿暴露的，不是通用契约。
3. **类别画面的槽位**（JEI `createRecipeLookup` / REI `RecipeRegistry`）：只有拿不到配方对象时才退到这里，且**只能判"有多个输入槽"**，判不出有序性。
4. **不猜**。禁止用槽位几何反推——JEI 画无序配方时同样摆成网格，从坐标看不出区别。

所以写死的是：**只有能判定的配方才出这个字段**。站点遇到字段缺失应显示"不做区分"，而不是当成有序。

#### 输入类型

| `kind` | 触发条件 | 独有字段 |
|---|---|---|
| `item` | Ingredient 只有一个具体物品，或配方显式指定了注册名 | `registerName`、`itemTags` |
| `tag` | Ingredient 由标签支撑（JEI/REI 的 tag ingredient） | `tag`、`candidates` || `any` | 多候选但**没有**标签支撑（模组硬编码的"铁锭或金锭"） | `candidates` |
| `fluid` | 流体输入 | `fluid`、`amount`（mB） |
| `energy` | 能量输入（若类别暴露） | `amount`、`unit` |

`tag` 与 `any` 的区别只有一条：**有没有标签可以作为稳定标识**。`any` 的候选列表是硬编码的，模组换个版本可能就变，所以不能当标签用。

`energy` 的 `unit` 是薄弱点：JEI 不统一能量单位（FE / RF / EU / J 都存在），只能从类别名或模组约定猜。默认写 `"unit": ""` 并把原值放 `amount`，站点自己标单位——**不猜单位**。

#### 输出不接受标签

`outputs` 只写具体 `registerName`，这是硬规则。若某个类别的输出 Ingredient 本身是标签（少见，但存在），展开成多个 output 条目，每条一个具体物品，并标来源：

```json
"outputs":[{"registerName":"minecraft:oak_planks","count":1,"expandedFromTag":"minecraft:planks"},
           {"registerName":"minecraft:spruce_planks","count":1,"expandedFromTag":"minecraft:planks"}]
```

这么做有个代价要认：一个包含 20 个成员的标签输出会变成 20 条 output。`targets` 判定不受影响（任一 output 命中即整条导出），但站点侧可能只想显示一条。`expandedFromTag` 就是留给站点折叠用的标记——要不要折叠由站点决定，导出器只保证事实完整。

### 4.7 一个物品多条配方

导出的粒度是**配方**，不是物品。一个物品有几种获取方式就出几行，`targets` 里都是它——导出器**不做物品级聚合**，聚合是站点侧的事（按 `targets` 分组就是「获取方式列表」）。

由此定下三条：

1. **同一 `recipeId` 只出一行。** `recipeId` 现在是 `RecipeHolder.id()`，天然唯一，按它去重即可，不用再比对槽位内容。
2. **同一配方被多个类别收录时，主类别按 `categoryId` 字典序取最小**，其余写进 `alsoDisplayedBy`（同样排序）。**不能取"先遍历到的那个"**——类别遍历顺序不保证，那会让两次导出结果不同，`diff` 和验收全部失效。
3. **输出顺序按 `recipeId` 字典序排列**，不按物品、不按类别。这样同一物品的多条配方在文件里是分散的，但两次导出逐行可比；站点侧建索引是一次扫描的事，不吃亏。

条目数会被放大的地方，站点要有预期：一个矿物粉在粉碎机里可能被十几种矿石各自产出，那就是十几行；这不是重复导出，是十几条不同的配方。

---

## 5. 物品图

- 来源：拦截到「这一格画的是哪个 ItemStack」，交给现有 `ItemIconRenderer` 重渲。
- **不从背景截图抠格子**：抠出来只有 16×16（GUI scale 1），放大到 128 必糊。这正是 `architecture.md` §4.2 对 BUFF/DEBUFF 定下的硬规则（禁止把 16×16 平滑放大），同一个坑不踩第二次。
- 尺寸按角色分配：输入物品**只渲染一张 32×32**，不渲染 128×128；产出物出 32 + 128（站点资料页主图）。输入一律出 128 会让渲染量翻四五倍而收益为零。
- 资产键 = `icon:<内容 sha256 前 16 位>`：枚举期先用临时键占位，渲染出 PNG 后按内容定键并改写引用。同一物品因运行时组件差异算出的临时键再多，只要图一样就只有一个资产（见 §4.5 的实测）。
- 规模：2000 条配方 × 9 输入，不缓存就是一万八千次渲染；资产表本身就是缓存，同一物品只渲一次。

---

## 6. 自动化契约（增量）

- `targets` 新增取值 `recipes`；单物品模式走独立字段 `recipeItem: "example:ruby"`。
- 新增配置项 `recipeAssetLayout`：`dual`（默认）/ `sidecar` / `inline`，见 §4.5。
- JEI 与 REI 都未加载时，`preflight_failed`，退出码 4（沿用现有语义）。
- 新增事件：`recipe_start`、`recipe_category_done`、`recipe_category_fallback`、`recipe_done`、`recipe_capture_failed`。
- `status.json` 计数新增 `recipes`、`categories`、`fallbackCategories`、`assets`、`outputBytes`。
- 配方导出仍需进世界：客户端 `RecipeManager` 登录后才可用，与现有「图标需要 GL 上下文」同一约束。

---

## 7. 验收口径

1. 选一个中等规模的模组，跑全量：`<ns>_recipes.json` 的配方行数 = 命中该模组物品的**去重配方**条数（同一物品有多条配方是正常的，按 `recipeId` 去重）；
2. 随机抽 10 条，与游戏内手动翻到的画面逐项对照：机器、输入、输出、数量、文字条件一致；
3. 同一条配置连跑两次，`recipeId` 与 `bg:` 键完全一致（可复现）；
4. 资产表无重复键：同一背景字节只出现一条 `asset`，同一 `icon:` 键只出现一条；
5. 所有 `kind=="recipe"` 行里的资产引用都能在资产表中命中，零悬空引用；
6. 所有物品图边缘锐利，无放大模糊；
7. 机器字段正确：原版类别 `machine.source` 为 `vanilla`、`modName` 为 `Minecraft`；别家机器加工本模组物品时 `machine.namespace` 不等于导出目录的命名空间，且 `machine.icon` 是那台机器的图；
8. 有序/无序：原版有序配方 `shapeless=false`、无序配方 `shapeless=true`；熔炉、压矿机这类单输入类别**不出现**该字段；
9. 产出物全部是 `registerName`，没有 `tag` 字段；标签输出的每条都带 `expandedFromTag`；
10. 每个 `inputs[]` 条目的 `slot` 都能在 `slots[]` 里命中，无悬空槽位；
11. `recipeId` 对数据驱动配方等于 `RecipeHolder.id()`（形如 `minecraft:iron_ingot`），不是哈希；
12. 三源集合对账：`RecipeManager` 里有、JEI 没画的配方出现在产出里且 `displayedBy:"none"`；JEI 能画、RM 里没有的配方也出现在产出里，且不因缺结构字段而被丢；
13. 同一 `recipeId` 只出现一行；被多个类别收录的配方，`machine.categoryId` 是字典序最小的那个，其余在 `alsoDisplayedBy` 里且有序。

---

## 8. 待确认

1. **`machine.icon` 多催化剂时的取法。** 现在定的是「取首个催化物」。若某个类别有多个催化物（比如工作台 + 多种变体），站点可能想要全部图标。要的话改成 `catalysts: [{id, name, icon}]`，有资产表去重，体积增量可忽略。
2. **`architecture.md` 待更新。** §13 里程碑把配方放在 v1.1、§14 待定第 4 条写的是「v1 不做配方导出」，与本稿冲突，需要我改。

---

## 9. 风险

| 风险 | 处理 |
|---|---|
| 类别 `draw()` 离屏重放抛异常 | 按类别隔离 + 降级真实界面翻页，不中断整体 |
| REI 的 display 渲染语义与 JEI 差异大 | 优先在 REI 上启用降级路径 |
| 文字拦截混入类别标题、页码 | 只保留落在背景矩形内的，边缘按坐标黑名单丢弃 |
| 单文件过大 | 资产表按内容哈希去重：背景与物品图共享一套键；实测 1874 条配方 + 2107 个资产 = 6.89 MB |
| JEI 的配方集合 ≠ `RecipeManager` 的集合 | 取并集：RM 有而 JEI 没画的标 `displayedBy:"none"` 照导；JEI 有而 RM 没有的，结构字段留空不猜 |
| 部分模组机器配方根本不进 `RecipeManager` | 这类只能靠 JEI/REI 枚举 + 拦截；`shapeless` 等字段缺失是预期行为，不是 bug |
| 未来若改主意要 fork JEI/REI | 两者均为 MIT，但需先核对 jar 内 LICENSE 原文；且第三方 `@JeiPlugin` 不会加载进 fork，等于要复刻整层插件 API，成本远高于本稿方案 |

---

## 10. 实现状态（移植自 1.21.1 参考实现；枚举与绘制拦截在配套 JEI fork 内，本仓库只提供 API 与写出端）

### 已实现并验证

| 能力 | 实现方式 |
|---|---|
| 配方枚举 | `RecipeManager` 取 id/有序性；JEI 类别与催化剂走 `createRecipeCategoryLookup` / `createRecipeCatalystLookup` |
| 逐配方出图 | 每条配方单独重放，2 倍分辨率 + 4px 内边距；不再整类共用一张 |
| 干净底图 | 抑制 `renderFakeItem` 与 `renderItemDecorations`，得到不含物品与数字的底板 |
| 槽位坐标 | 先画后读 `IRecipeSlotDrawable.getRect()`；读不到退回按物品身份匹配绘制顺序 |
| 界面文字 | 拦截 `drawString(Font, FormattedCharSequence, …, Z)` |
| 悬停高亮 | 拦截 `RecipeSlot.drawHighlight`（它走 `fillGradient`，拦 `fill` 无效） |
| 物品图标 | `ItemIconRenderer` 重渲，键为内容哈希 |
| 预览页 | 干净底图 + 独立物品图层（悬停晃动/光晕/注册名）+ 数量角标 + 原始背景图 + 脱敏 JSON |

### 实测结论（用来纠正文档正文的旧假设）

- `IRecipeCategory.getBackground()` 对全部 9 个原版类别都画不出像素——背景实际由 `drawRecipe` 内部绘制
- JEI 画物品走 `GuiGraphics.renderFakeItem`，不是 `renderItem`
- `IRecipeSlotDrawable.getRect()` 只有在**画过一次之后**才有效，提前读会拿到空值或重复值
- `layout.setPosition(-2000)` 会把整张图画到画布外，不能用来规避悬停判定

### schema 的实际形态（2026-12-12 更新）

- 底图不再内嵌在配方行：配方行只写 `gui` 引用与 `background` 键，底图本体在 `<ns>_guis.json` 与 `guis/` 目录
- GUI 采用「稳定语义 id + 画面变体」结构：同一布局一条 GUI 记录，不同画面放进 `variants`
- 默认落地形态为 `INLINE`，但内嵌的是文字层与 `guis.json` 里的 `data`，不再产出 `kind:"asset"` 行
- 新增 `stableKey`（`rk:` + 哈希），与注册顺序无关，用于跨导出比对
- 配方行可只写 `gui` 而不写 `slots`；槽位几何统一在 GUI 记录里
- 底图动图默认关闭：确认页开关或 `force-animated.txt` 强制指定，产出 `<ns>_animated-report.txt`
- 导出前默认临时停用全部资源包（`-Dmeowarchive.forceVanilla=false` 可关闭），避免第三方材质影响底图
- 产出物必须命中"本次导出的物品集合"才导出；JEI 自造示例配方（id 形如 `minecraft:/…`）与 `minecraft:anvil` 类别整体跳过

### 未完成

- REI 适配器
- `machine.englishName` 通常为空（类别标题只有一份本地化）
- `hidden` 可见性判定（当前恒为 `false`）
- 配方导出未接入 job / `events.jsonl` / `status.json`，只能界面或 `jei_export.txt` 触发
- 1.20.6 的流体变体只有药水一种（`potion_contents` 组件），其余变体来源未枚举
