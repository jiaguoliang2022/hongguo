# UI 约束（短剧之家 · Kotlin 原生版）

> 本文件是硬约束，不是建议。任何 UI 改动必须先满足本文件；与本文件冲突的旧代码，按本文件改。
> 适用范围：`app/src/main/kotlin/com/hongguotv/nativeapp/` 下所有界面与播放器 UI。
> 数据层、播放器内核、下载逻辑不在本文件范围内。

---

## 1. 唯一 Token 源

所有颜色、字号、圆角、间距、动效参数只能来自 `TvStyle.kt` / `UiType.kt` / `UiSize.kt`。

**禁止**在业务文件里出现：

- `Color.parseColor("#...")`、`Color.rgb(...)`、`Color.argb(...)`
- `textSize = 13f`、`textSize = 22f` 这类字面量
- `radius = 7`、`radius = 11` 这类非 Token 圆角
- `Typeface.DEFAULT_BOLD`（伪粗）
- `android.R.drawable.*`、系统 Material 图标

违反一项即视为未完成。

---

## 2. 色板（只保留 dark / light 两套）

| Token | dark | light | 用途 |
|---|---|---|---|
| `background` | `#000000` | `#F5F6F8` | 页面底 |
| `surface` | `#181818` | `#FFFFFF` | 卡片、面板 |
| `raised` | `#242424` | `#EEF0F4` | 浮起、焦点底 |
| `accent` | `#FF7761` | `#D9503A` | 主按钮、选中、进度 |
| `accentPressed` | `#F06650` | `#C24632` | 按压态 |
| `text` | `#FFFFFF` | `#14161A` | 主文字 |
| `muted` | `#B4B5BE` | `#5F6673` | 次级文字，不低于 70% 不透明度 |
| `outline` | `#FFFFFF` @ 10% | `#000000` @ 10% | 1dp 描边 |

规则：

1. 主色只能是 `#FF7761`，不得回到 `#FF5A44`、`#FF6B4A` 等砖红。
2. 背景不得带蓝调；`#090A0D`、`#100E0F` 一律改 `#000000`。
3. 除 dark / light 外，其余 20+ 套主题不参与默认外观，也不得出现在新页面。
4. 渐变色只允许「同色系明度差」，禁止彩色渐变。

---

## 3. 字号与排版

字号只有 6 档，禁止新增：

| 名称 | 值 | 用途 |
|---|---|---|
| `CAPTION` | 12sp | 角标、时间、辅助说明 |
| `BODY` | 14sp | 正文、简介 |
| `LABEL` | 16sp | 按钮、列表主文案 |
| `TITLE` | 20sp | 区块标题、卡片标题 |
| `HEADING` | 24sp | 页面标题、空态标题、播放页标题 |
| `HERO` | 28sp | 首页大标题、运营位 |

排版规则：

1. 标题必须 24sp 起，不得用 `snap()` 把 22/21 压成 20。
2. 所有 TextView 必须 `includeFontPadding = false`。
3. 正文 `setLineSpacing(0, 1.32)`；标题 `1.2`。
4. 标题 `letterSpacing = -0.02em`；正文 `0`。
5. 字重只用字体文件里的 400 / 500 / 700，禁止 `DEFAULT_BOLD` 伪粗。
6. 中文字体统一打包一套（HarmonyOS Sans SC 或思源黑体），不得依赖系统 fallback 混排。

---

## 4. 圆角与阴影

圆角只允许 5 档：

| Token | 值 | 用途 |
|---|---|---|
| `RADIUS_S` | 8dp | 小标签、输入框 |
| `RADIUS_M` | 12dp | 列表行、次级卡片 |
| `RADIUS_L` | 16dp | 海报卡、普通弹层 |
| `RADIUS_XL` | 24dp | 大面板、底部弹层 |
| `RADIUS_FULL` | 999dp | 胶囊按钮、头像 |

规则：

1. 海报卡固定 16dp，取消 2dp 白描边。
2. 胶囊按钮一律 `RADIUS_FULL`。
3. 禁止 7 / 9 / 11 / 18 / 22 / 26 / 30 / 31 这类散值；发现即改。
4. 阴影只用柔光：blur 24dp、y 8dp、alpha 30%；API 31+ 用 `RenderEffect.createBlurEffect`，低版本用 9-patch。
5. `glass()` 必须带真实模糊；只有半透明填充不算玻璃，禁止用它冒充毛玻璃。

---

## 5. 间距与栅格

间距只允许 4 / 8 / 12 / 16 / 20 / 24。

| 场景 | 值 |
|---|---|
| 页面左右 | 手机 20dp，TV 24dp |
| 区块之间 | 20 / 24dp |
| 海报横纵间距 | 12dp / 12dp |
| 标题下 | 16dp |
| 卡片内边距 | 12dp |
| 按钮内边距 | 横向 24dp、纵向 14dp |

规则：

1. 海报比例固定 **3:4（0.75）**，禁止全局 `0.7` 与手机 `0.75` 两套并存。
2. 发现页筛选区收起高度 ≤ 96dp，不得常驻 200dp。
3. 手机竖屏 2–3 列，TV 横屏 6 列；列数变化只改 `UiScale`，不改布局代码。

---

## 6. 组件硬规格

### 6.1 顶栏
- 高度 56dp；左右 20dp。
- 返回按钮 40dp 圆形触摸区 + 24dp 图标。
- 图标间距 24dp；标题与图标间距 12dp。

### 6.2 海报卡
- 圆角 16dp；`centerCrop`；底部 40% 高渐变遮罩（黑 0→70%）。
- 标题 2 行、16sp、行高 1.25；角标 12sp、左上 8dp。
- 按压：0.97 缩放，120ms，弹簧回弹。

### 6.3 胶囊按钮
- 高度：主按钮 52dp，次按钮 44dp，chip 36dp。
- 圆角 `RADIUS_FULL`；主按钮填充 `accent`，次按钮 1dp `outline`。
- 按压：背景变 `accentPressed` + 0.97 缩放。

### 6.4 空态 / 错误态
- 图标 88dp（线性 2dp，`muted`）。
- 标题 24sp / 700；副文案 14sp / `muted`。
- 图标与标题 24dp；标题与副文案 12dp；副文案与按钮 24dp。
- 主按钮 52dp、次按钮 44dp，两按钮间距 12dp。
- 禁止把图标做成 38dp 的「提示条」。

### 6.5 播放器
- 顶栏图标 24dp，间距 28dp；标题 20sp 单行省略。
- 进度条 3dp 圆角；已看 `accent`，缓冲 `#FFFFFF` 30%，底槽 `#FFFFFF` 12%。
- 时间 12sp，等宽数字。
- 中心 HUD：双击暂停、长按倍速、上下滑音量/亮度，反馈 48dp 圆形，停留 600ms。
- 选集面板 24dp 圆角，每组 20 集、每行 10 集，格子间距 8dp。

### 6.6 弹层
- 圆角 24dp；顶部 8dp 拖拽条；背景 `surface`；1dp `outline`。
- 出现 250ms，`cubic-bezier(0.2, 0, 0, 1)`；消失 200ms。

---

## 7. 图标

1. 统一 24dp 网格、2dp 线宽、圆头、圆角连接。
2. 只允许一套自绘 VectorDrawable；禁止 `android.R.drawable` 与 Material 字体图标混用。
3. 选中态用 `accent`，未选中用 `text`；禁用态 40% 不透明度。
4. 新增图标必须同时提供 24dp / 20dp 两个尺寸，不得缩放位图。

---

## 8. 图片加载

1. 必须占位：`surface` 纯色或极淡 shimmer（1200ms 循环）。
2. 必须渐显：`alpha 0 → 1`，240ms。
3. 必须 `centerCrop` + 圆角裁剪，禁止拉伸。
4. 列表快速滚动时取消不可见请求；复用前先清空上一张。

---

## 9. 动效

| 场景 | 时长 | 曲线 |
|---|---|---|
| 卡片按压 | 120ms | spring（stiffness 500 / damping 0.75） |
| 页面转场 | 300ms | easeOutCubic |
| 面板/弹层 | 250ms | cubic-bezier(0.2, 0, 0, 1) |
| 选集展开 | 220ms | easeOutCubic + 高度动画 |
| 图片出现 | 240ms | linear |
| 刷新/加载 | 1200ms | shimmer 循环 |

规则：

1. 禁止 `GONE/VISIBLE` 硬切；必须淡入或位移动画。
2. 禁止新增未登记的动画时长/曲线。
3. 动效不得阻塞主线程，不得影响首帧。

---

## 10. 系统栏与焦点

1. 浏览页与播放页统一 edge-to-edge：状态栏透明、导航栏透明、浅色图标。
2. TV 焦点：1.05 缩放 + 1dp `outline`，禁止 2dp 粗白框。
3. 列表滚动隐藏 edge glow，保留回弹。

---

## 11. 提交前自检（必须全过）

- [ ] 全文搜索无 `Color.parseColor`（`TvStyle.kt` 除外）
- [ ] 全文搜索无 `textSize =` 数字字面量（`UiType.kt` 除外）
- [ ] 全文搜索无 `radius = 7|9|11|18|22|26|30|31`
- [ ] 全文搜索无 `DEFAULT_BOLD`
- [ ] 全文搜索无 `android.R.drawable`
- [ ] 所有 `TextView` 已设 `includeFontPadding = false`
- [ ] 海报比例只有 0.75 一处定义
- [ ] 新增图标为 24dp 网格、2dp 线宽
- [ ] 图片有占位 + 240ms 渐显
- [ ] 点按/转场/弹层三类动效已接入

---

## 12. 验收标准

1. 同页面、同分辨率（1080×2400）截图并排，布局偏差 ≤2dp。
2. 主色/背景/主文字色差 RGB ≤8；其余色 ≤15。
3. 字号误差 ±1sp；标题行高误差 ≤2dp。
4. 圆角只出现 5 档 Token，无散值。
5. 点按、转场、面板、图片淡入四项动效，与 4.6.139 录屏对比误差 ≤50ms。

---

## 13. 代码落点

| 内容 | 文件 |
|---|---|
| 色板、圆角、卡片、玻璃 | `TvStyle.kt` |
| 字号、控件尺寸 | `UiType.kt` / `UiSize.kt` |
| 列数、缩放 | `UiScale.kt` |
| 空态 | `TvEmptyState.kt` |
| 图标 | `TvGlyph.kt` |
| 图片加载 | `ArtworkLoader.kt` |
| 发现页 | `DiscoveryScreen.kt` / `ContinuousCatalogView.kt` |
| 首页/详情 | `HomeScreen.kt` / `HomeFeedScreen.kt` / `CatalogShell.kt` |
| 播放器 | `PlaybackRenderers.kt` / `PlaybackIconButton.kt` / `EpisodePanel.kt` |

改任何一屏前，先改 Token，再改组件，最后改页面；不允许在页面里就地写死样式。

> （注：部分内容由豆包 AI 生成）

---

## 14. 红黑单主题（已定死，不再议）

整站只有一套色板，2026-12-05 起取消浅色/跟随系统，`TvStyle.isLight` 恒为 false。

| Token | 值 | 用途 |
|---|---|---|
| background | `#12100F` | 全站底、启动窗口、状态栏/导航栏、换页遮罩 |
| surface | `#1A1715` | 卡片、弹层、胶囊未选中 |
| raised | `#241F1C` | 卡片浮起、骨架块、占位 |
| accent / selection | `#FF3B30` | 只用于选中态、主按钮、关键数字、角标 |
| text | `#F5F1EC` | 正文与标题 |
| muted | `#B8AFA6` | 次级信息 |
| outline | 16% 白（`#29FFFFFF`） | 1dp 卡边 |

四条硬规则：

1. **红只占一成**：一屏里出现红色的元素不超过三处，且必须是"可以点"或"当前选中"。装饰性红一律不允许。
2. **不引入第二种彩色**：橙、粉、紫、金、蓝全部禁止；需要层级只用黑白灰明暗差。
3. **不用纯黑 `#000000`**：纯黑在 OLED 上发空，只用 `#12100F` 暖玄黑；也不做高光/渐变/描边高亮。
4. **图标与开场同源**：桌面图标、启动页、页面内的品牌位都用同一枚朱红「唐」，不允许再出现第二套 Logo 写法。
