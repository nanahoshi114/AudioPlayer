# UI Design System (`DESIGN.md`)

> 本文档提炼自 Android 端现有 Jetpack Compose Material 3 实现（`Android/app/src/main/java/com/nanahoshi/audioplayer/ui/theme/` 与 `ui/components/`），作为**本仓库最高优先级 UI 设计与实现规范**。在本仓库内进行任何界面、样式、组件、布局、图标或动效修改，都必须优先严格遵守本文档；禁止脱离语义 Token 硬编码色值、字号、圆角或中文文案。

---

## 1. 色彩系统（Color System）

应用基于 Material 3 `ColorScheme`，由 `AudioPlayerTheme`（`ui/theme/Theme.kt`）统一供给，并通过 `LocalDarkTheme`（应用实际深浅模式，不可使用 `isSystemInDarkTheme()` 替代）与 `LocalSourceColors` 暴露扩展语义色。

### 1.1 主题色来源（`ThemeAccent`）
- `ThemeAccent.System`：Android 12+（`API >= 31`）使用系统动态取色（`dynamicDarkColorScheme` / `dynamicLightColorScheme`）；低版本回退至内置蓝紫主题。
- `ThemeAccent.Default`：使用内置蓝紫主系（`LightColorScheme` / `DarkColorScheme`）。
- `ThemeAccent.Seed(color)`：由 11 档预设强调色（`AccentPresets`：`indigo #4F5FD6`、`blue #1E88E5`、`teal #00897B`、`green #43A047`、`amber #F9A825`、`orange #F4511E`、`red #D32F2F`、`pink #D81B60`、`purple #8E24AA`、`brown #795548`、`slate #607D8B`）或封面取色 `rememberCoverAccent` 经 `seedColorScheme(seed, dark)` 按固定 HSL 明度档位生成整套配色，切换时通过 `Motion.long`（450ms）过渡。

### 1.2 内置默认色板与语义变量（`Color.kt` / `Theme.kt`）

| 语义角色（`MaterialTheme.colorScheme.*`） | 浅色 Token & 色值（Day） | 深色 Token & 色值（Night） | 用途 |
| --- | --- | --- | --- |
| `primary` | `DayPrimary` (`#3A4AD0`) | `NightPrimary` (`#B8C4FF`) | 主操作按钮、高亮字幕行、激活指示、搜索光标 |
| `onPrimary` | `DayOnPrimary` (`#FFFFFF`) | `NightOnPrimary` (`#0C1B6B`) | `primary` 底上的图标/文字（如主播放键图标） |
| `primaryContainer` | `DayPrimaryContainer` (`#DEE2FF`) | `NightPrimaryContainer` (`#2C3EBE`) | 强调容器底色、播放页顶部渐变起点 |
| `onPrimaryContainer` | `DayOnPrimaryContainer` (`#00115A`) | `NightOnPrimaryContainer` (`#DEE2FF`) | `primaryContainer` 上的文字/图标 |
| `secondary` | `DaySecondary` (`#00687A`) | `NightSecondary` (`#7AD7F0`) | 次级强调、辅助控件 |
| `onSecondary` | `DayOnSecondary` (`#FFFFFF`) | `NightOnSecondary` (`#003640`) | `secondary` 上的内容 |
| `secondaryContainer` | `DaySecondaryContainer` (`#B4EBFF`) | `NightSecondaryContainer` (`#004E5E`) | 次级容器（Segmented / FilterChip / TonalButton） |
| `onSecondaryContainer` | `DayOnSecondaryContainer` (`#001F27`) | `NightOnSecondaryContainer` (`#B6ECFF`) | 次级容器内容 |
| `tertiary` | `DayTertiary` (`#6C4E94`) | `NightTertiary` (`#D7BAFF`) | 第三强调色、成功状态徽章（`StatusTone.Success`） |
| `onTertiary` | `DayOnTertiary` (`#FFFFFF`) | `NightOnTertiary` (`#3E2068`) | `tertiary` 上的内容 |
| `tertiaryContainer` | `DayTertiaryContainer` (`#F0DBFF`) | `NightTertiaryContainer` (`#56387F`) | 第三容器底 |
| `onTertiaryContainer` | `DayOnTertiaryContainer` (`#27084C`) | `NightOnTertiaryContainer` (`#F0DBFF`) | 第三容器内容 |
| `background` / `surface` | `DayBackground` / `DaySurface` (`#F6F7FB`) | `NightBackground` / `NightSurface` (`#10141C`) | 页面主背景与默认顶栏底色 |
| `surfaceContainer` / `surfaceVariant` | `DaySurfaceContainer` (`#E8EBF4`) | `NightSurfaceContainer` (`#1C2433`) | 分组卡片（`SettingsGroup`、`WorkCard`、`AccountCard`、`TaskRowScaffold`）、无图封面占位底、抬升顶栏、禁用态输入框 |
| `surfaceContainerLowest` | `#FFFFFF` | `#0B0E14` | 最浅沉浸表面容器 |
| `surfaceContainerLow` | `#F0F2F9` | `#151B26` | 轻抬升辅助区容器 |
| `surfaceContainerHigh` | `#E2E6F0` | `#222B3C` | `MiniPlayerCard`、`SearchField`、`PlayerCollectionAction`、未激活 `PlayerDockAction`（`0.72f` 透明）、弹窗 / 底栏 / BottomSheet 高阶表面 |
| `surfaceContainerHighest` | `#DCE1EE` | `#293447` | 最高层级开关轨道 / `HeroInteractivePill` 默认底色（深 `0.72f` / 浅 `0.82f`） / 按压容器底 |
| `outline` / `outlineVariant` | `#747B8C` / `#C4CAD8` | `#8B94A6` / `#3A4356` | 输入框边框、`AppOutlinedButton` / `AppOutlinedIconButton` / 未选中 `AppFilterChip` / `AppAssistChip` / `PlayerCollectionAction` 1dp 描边、`MiniPlayerCard`（`0.65f`）与未激活 `PlayerDockAction`（`0.45f`）描边、分割线 |
| `onSurface` / `onBackground` | `DayOnSurface` (`#171C26`) | `NightOnSurface` (`#E6E9F2`) | 一级正文、主标题（文字最高层级） |
| `onSurfaceVariant` | `DayOnSurfaceVariant` (`#434B5C`) | `NightOnSurfaceVariant` (`#B7C0D0`) | 次级描述、作者/副标题、次要图标；静音提示等弱化引导可叠 `.copy(alpha = 0.6f)`，非激活字幕行 `.copy(alpha = 0.55f)` |
| `error` | M3 标准 `error` | M3 标准 `error` | 错误提示、校验失败提示、危险确认操作（删除/移除/取关）确认文字与图标 |

> 种子色模式（`seedColorScheme`）进一步细分 `surfaceContainerLowest`（浅 `#FFFFFF` / 深 `L=0.06`）→ `surfaceContainerLow` → `surfaceContainer` → `surfaceContainerHigh` → `surfaceContainerHighest` 以及 `outline`、`outlineVariant`。

### 1.3 来源与状态语义色（`LocalSourceColors` / `StatusTone`）

- **内容来源色板（`SourcePalette`，通过 `LocalSourceColors.current` 读取）**：
  - `bilibili`：浅色 `#C2185B` / 深色 `#FF9BB8`
  - `youtube`：浅色 `#B3261E` / 深色 `#FFB4AB`
  - `asmr`（含 `asmr.one` / `Japanese ASMR`）：浅色 `#4E3BB5` / 深色 `#C9BEFF`
  - `dlsite`：浅色 `#0B63B6` / 深色 `#8ECAFF`
  - `local`：浅色 `#3E4C5A` / 深色 `#C5D0DC`
- **任务状态徽章（`StatusTone`）**：
  - `Neutral` → `onSurfaceVariant`；`Active` → `primary`；`Success` → `tertiary`；`Error` → `error`。
- **徽章（`LabelBadge`）配色公式**：文字色 `color`，胶囊背景固定 `color.copy(alpha = 0.16f)`。
- **特定场景色彩约束**：
  - 播放页（`NowPlayingScreen`）在 `background` 之上叠加双径向环境光晕：主光晕为 `primaryContainer.copy(alpha = if (LocalDarkTheme.current) 0.34f else 0.42f)`（中心 `(0.2w, 0.14h)`，半径 `0.62 * maxDimension`），辅光晕为 `tertiaryContainer.copy(alpha = if (LocalDarkTheme.current) 0.22f else 0.26f)`（中心 `(0.85w, 0.56h)`，半径 `0.52 * maxDimension`）。
  - 迷你播放条（`MiniPlayerCard`）以 `surfaceContainerHigh` 为底，内层叠加水平浅渐变：`primaryContainer.copy(alpha = if (LocalDarkTheme.current) 0.16f else 0.22f)` 至透明。
  - 二维码弹窗（`BiliQrDialog`）图片容器强制白底 `Color.White` 与外围静区，禁止在深色模式下透出暗底。
  - 卡片内嵌 `ListItem`（如 `SettingsGroup` 内部）必须显式传入 `colors = ListItemDefaults.colors(containerColor = Color.Transparent)`，防止遮盖卡片 `surfaceContainer` 底色。
  - 所有用户可见中文文案与无障碍标签必须放在 `res/values/strings*.xml`，禁止 Kotlin 硬编码中文 UI 字符串。

---

## 2. 字体排版规范（Typography Scale）

全应用统一使用系统默认无衬线家族 `FontFamily.Default`（`ui/theme/Type.kt`），不引入额外自定义字体文件：

| 语义样式名 | 字号（`fontSize`） | 字重（`fontWeight`） | 行高（`lineHeight`） | 典型场景 |
| --- | --- | --- | --- | --- |
| `MaterialTheme.typography.titleLarge` | `22.sp` | `FontWeight.SemiBold` (600) | `30.sp` | 页面分区标题、作品详情主标题、章节弹窗头 |
| `MaterialTheme.typography.titleMedium` | `16.sp` | `FontWeight.SemiBold` (600) | `24.sp` | 卡片/列表项主标题、`MiniPlayer` 标题、设置项标题、弹窗标题 |
| `MaterialTheme.typography.bodyLarge` | `16.sp` | `FontWeight.Normal` (400) | `24.sp` | 常规正文阅读与输入内容 |
| `MaterialTheme.typography.bodyMedium` | `14.sp` | `FontWeight.Normal` (400) | `21.sp` | 默认说明文字、次要列表摘要、操作提示 |
| `MaterialTheme.typography.bodySmall` | `12.sp` | `FontWeight.Normal` (400) | `18.sp` | 次级辅助信息、时间戳、技术摘要、行内补充说明 |
| `MaterialTheme.typography.labelMedium` | `12.sp` | `FontWeight.Medium` (500) | `16.sp` | 徽章（`LabelBadge`）、次级按钮标签、进度条起止时间 |
| `SubtitleLarge`（自定义扩展） | `20.sp` | `FontWeight.Medium` (500) | `32.sp` | 播放页当前居中字幕展示 |
| `SubtitleReader`（自定义扩展） | `18.sp` | `FontWeight.Normal` (400) | `30.sp` | 全屏字幕阅读器逐行字幕（当前高亮行叠 `FontWeight.SemiBold` + `primary`） |

**排版与溢出铁律**：
- 徽章、分段按钮、页签标签和单行标题统一 `maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis`；卡片标题最多 `maxLines = 2, overflow = TextOverflow.Ellipsis`。
- 含多标签/时长元数据的列表行（如 `TrackRow`）必须使用 `FlowRow` 自动换行，确保 `360dp` 宽 + `2.0x` 字体缩放下不裁切。
- 播放页与 MiniPlayer 副标题（作者）为空时不渲染空占位 `Text`。

---

## 3. 间距与圆角规范（Spacing & Shape）

### 3.1 圆角体系（`AppShapes`，`ui/theme/Shape.kt`）

| 语义变量 / 场景 | 圆角半径 | 典型组件 |
| --- | --- | --- |
| `MaterialTheme.shapes.extraSmall` | `8.dp` | 小型控件、内置微容器 |
| `MaterialTheme.shapes.small` | `8.dp` | 列表缩略封面（`WorkPreviewRow` / B 站 / YouTube / 播放列表行）、标题点击裁剪 |
| `MaterialTheme.shapes.medium` | `12.dp` | `CoverImage` 默认圆角、`WorkCard` 封面、二维码白底容器、次级功能按钮点击区域 |
| `MaterialTheme.shapes.large` | `20.dp` | 主卡片（`SettingsGroup`、`WorkCard`、`AccountCard`） |
| `MaterialTheme.shapes.extraLarge` | `28.dp` | 播放页主封面阴影容器、大弹窗、大型圆角容器 |
| **特例固定圆角** | `20.dp` / `24dp↔36dp` | `MiniPlayerCard` 外框固定 `20.dp`；播放页主播放键 `PlayButton`（`72.dp`）在暂停 `36.dp`（圆形）与播放 `24.dp`（超椭圆）间弹簧变形 |
| **胶囊形 / 全圆角** | `CircleShape` / `99.dp` | `SearchField`、搜索触发栏、`AppButtons` 体系、`HeroInteractivePill`、`PlayerCollectionAction` 与 `PlayerDockAction` 均采用 `CircleShape`；`RoundedProgress`（`99.dp`，高 `6.dp`）；`MiniPlayer` 底部进度条（`CircleShape` 裁剪，高 `2.5.dp`）；`LabelBadge` 固定 `8.dp` |

### 3.2 间距、内边距与触控尺寸

- **页面水平边距**：全应用列表及内容区统一 `16.dp`（顶栏内左右保留 Material 规范）；全屏空/加载提示内边距 `24.dp`；字幕阅读器行水平内边距 `24.dp`、垂直 `12.dp`。
- **卡片与容器内边距**：
  - `WorkCard`：外框 `12.dp`，封面（`84.dp`）与文字区间距 `12.dp`，徽章列距上 `8.dp`。
  - `AccountCard`：顶部外距 `16.dp`，内边距 `16.dp`。
  - `MiniPlayerCard`：外部 `padding(horizontal = 12.dp, vertical = 6.dp)`（须在 `graphicsLayer` 与 `.pressScale()` 之前应用）；内部行 `start = 10.dp, end = 6.dp, top = 8.dp, bottom = 6.dp`，封面 `44.dp`，底部进度条左右内距 `12.dp`、高 `2.5.dp`。
- **元素间距步进**：以 `4.dp` / `6.dp` / `8.dp` / `12.dp` / `16.dp` 为基准网格：
  - 徽章列与 `TrackRow` `FlowRow`：水平 `6.dp`，垂直 `4.dp`。
  - 弹窗正文段落与操作组、播放页底部 `PlayerDockAction` 动作栏：间距 `8.dp`。
  - 播放页 5 键控制栏（上一首 / 快退10s / 播放 / 快进10s / 下一首）：常规按钮间距 `6.dp`、主播放键（`72.dp`）左右各加 `10.dp` 呼吸边距；当可用宽度 `< 340.dp` 时自适应收紧为间距 `2.dp`、主播放键左右 `4.dp`；其余 4 键固定 `48.dp` 触控区（快进快退图标 `28.dp`，切歌图标 `32.dp`）。
- **列表底部安全留白（`contentPadding`）**：
  - 无悬浮操作按钮（FAB）的列表页（含 `LibraryWorkScreen`、`OnlineWorkScreen`、`MineScreen`、`SettingsScreen` 等）：`PaddingValues(bottom = 24.dp)`。
  - 带 FAB 的页面（`LibraryScreen`、`PlaylistListScreen`）：`PaddingValues(bottom = 96.dp)`。
  - 字幕阅读器（`SubtitleReader`）：`PaddingValues(top = if (embedded) 24.dp else 8.dp, bottom = 72.dp)`，紧凑嵌入态改用顶部 `8.dp`、底部 `48.dp`。章节列表与队列弹层补充 `.navigationBarsPadding()`。网页验证页可在根布局应用 `.imePadding()`，也可加在底栏容器内部，让底栏背景连续延伸至键盘上缘。
- **最小触控目标**：所有交互行、筛选开关行、弹窗单选行、色板选择与 `PlayerDockAction` / `PlayerCollectionAction` 必须满足 `>= 48.dp` 高度/宽度。
- **`BadgeLine` 布局约束**：因内部使用 `BoxWithConstraints`，严禁直接放入 Material 3 `ListItem` 槽位，必须用普通 `Row` / `Column` 承载。

### 3.3 全胶囊按钮与筛选操作层级（`ui/components/AppButtons.kt`）

全应用交互按钮、筛选芯片、辅助芯片与下拉筛选触发器统一采用 **经典全胶囊（`CircleShape`）** 形态、单行省略与 `pressScale` 按压反馈（除 Tier 4 纯字轻动作外），触控目标不低于 `48.dp`（文字按钮 `heightIn(min = 48.dp)`，图标按钮 `sizeIn(minWidth = 48.dp, minHeight = 48.dp)`），并严格按 5 个语义层级选用：

| 层级 | 组件 | 样式与触控要求 | 适用场景与边界 |
| --- | --- | --- | --- |
| **Tier 1** | `AppPrimaryButton` | `Button` + `CircleShape` + `.pressScale()` + `heightIn(min = 48.dp)`（危险态 `error` / `onError`） | 每个视口/卡片最多 1 个主转化动作（播放全部、加入音频库、登录、保存配置、确认清理） |
| **Tier 2** | `AppTonalButton` / `AppTonalIconButton` | `FilledTonal*` + `CircleShape` + `.pressScale()` + `>= 48.dp`（危险态 `errorContainer` / `onErrorContainer`） | 高频次级或强确认动作（下载、追加队列、任务重试、快捷入库、翻译/润色、`SearchField` 提交按钮、`MiniPlayer` 播放键、弹窗取消计时器） |
| **Tier 3** | `AppOutlinedButton` / `AppOutlinedIconButton` / `AppFilterChip` / `AppAssistChip` / `DropdownFilterButton` | `1.dp` `outlineVariant` 边框（危险态 `error`），`CircleShape` + `.pressScale()`（`AppFilterChip` 提供 `label: String` 与 `labelContent` 两个重载；`DropdownFilterButton` 默认 Chip 化、传 `icon` 时切为 `AppOutlinedIconButton`；`AppOutlinedButton` 支持 `compact = true` 紧凑胶囊，视觉高约 `32.dp` 且由 M3 `Surface(onClick)` 保留 `48.dp` 触控区） | 辅助工具动作（关联本地、刷新、选择字幕、浏览器打开、删除任务记录）、条件触发（`AppAssistChip` 章节跳转）与全部筛选/排序芯片；其中 `compact = true` 适用于顶栏、列表区头、状态提示条、横幅、卡片行内及弹窗列表内的轻量/危险辅助操作（如清空历史、清空队列、清除已完成、删除模型、停止、重试、全选、返回原播放等），而全宽按钮、弹窗底栏以及与 `48.dp` `AppPrimaryButton` / `AppTonalButton` 并排的按钮仍保持常规高度 |
| **Tier 4** | `AppTextButton` | 无容器纯字，`CircleShape` 裁剪涟漪，`heightIn(min = 48.dp)` | **严格限流 3 类场景**：① 弹窗中性「取消 / 关闭」；② 路径面包屑；③ 带方向箭头的正文展开/收起 |
| **Tier 5** | `destructive = true` 语义变体 | 仅按钮与图标按钮支持 `destructive` 参数，芯片不支持 | 退出登录、清空配置、删除模型、删除下载副本、放弃任务、清空队列、移出播放列表 |

### 3.4 搜索栏、详情 Hero 模板、主导航与播放器规范

- **通用搜索框（`ui/components/SearchField.kt`）**：采用填充 `CircleShape` 容器（常规 `surfaceContainerHigh`、禁用态 `surfaceContainer`、透明指示线），前置 `Icons.Default.Search`，单行 `ImeAction.Search`；有输入时展示清除按钮（`Icons.Default.Close`），`showSubmitButton = true` 且传入 `onSearch` 时尾部追加 `AppTonalIconButton`（`Icons.AutoMirrored.Filled.ArrowForward`）提交胶囊按钮，另保留可选 `trailing` 槽位。`OnlineSearchScreen` 顶部 `SegmentedTabBar` 承载 4 个来源页签（综合 `ALL` / 作品 / B 站 / YouTube），均统一采用直接可输入的 `SearchField`（作品页尾部保留高级条件 `SearchComposer` 入口），并在跳过 `asmr.one` 时展示 `secondaryContainer` 一键重置条；已选作品搜索条件（标签/声优/社团 `SearchPieceChip`）采用扁平紧凑 `CircleShape` `secondaryContainer` 胶囊（视觉高约 `26.dp`，通过 `Surface(onClick)` 保留 `48.dp` 最小触控区）；「综合」页按作品、B 站、YouTube 三分区独立展示前 5 条预览与独立错误重试，绝不混排，每区「查看全部」以单次可消费 `(token, query)` 交接至目标页签；开启历史隐私开关时展示最近搜索胶囊条（作品搜索历史收纳在 `SearchComposer` 组合检索页内，综合/B 站/YouTube 留在搜索栏下方）。
- **可折叠筛选顶栏（`ui/CollapsingTop.kt`）**：`CollapsingTop` 外层施加 `.clipToBounds()` 裁切越界内容，头部与 `pinned` 区以 `zIndex(1f)` + `.offset` + `background` 随嵌套滚动收起，并通过 `rememberSaveable(resetKey)` 保持状态，回弹动画遵循 `LocalReduceMotion`。
- **详情页 Hero 沉浸模板（`WorkHeader.kt`、`ImmersiveWorkScaffold.kt`、`Bars.kt`、`AppRoutes.kt`）**：
  - `isEdgeToEdgeTopRoute(route)` 为 `Routes.LibraryWork`、`Routes.OnlineWork`、`Routes.BiliVideo`、`Routes.BiliCollection`、`Routes.BiliCollectionPlaylist` 与 `Routes.NowPlaying` 取消顶部 `hostPadding`（`top = 0.dp`），使封面与光晕透入状态栏。
  - `ImmersiveWorkScaffold` 配合 `ImmersiveTopBar`（滚动超过 Hero 可折叠高度 `45%` 后渐显 `surface` 底色，并支持 `fadeTitleWithContainer` 渐显标题）与 `WorkFileBrowser` 双层滚动，多选时切换为 `SelectionTopBar`。
  - `WorkHeader`、`BiliVideoHeroHeader` 与 `BiliCollectionHeroHeader` 共用 5 层 `HeroCoverBackdrop`（语义渐变兜底与高清封面 → 顶栏可读性渐变 → API 31+ `22.dp` 羽化模糊封面 → 磨砂遮罩过渡至 `background` → `topBarInset + 112.dp` 下方前景内容），可点击圈子/声优/标签/UP 主渲染为 `CircleShape` 的 `HeroInteractivePill`（最小 `48.dp` 触控区）。
- **四底栏主导航、个人资产中心与独立设置页（`MainShell.kt`、`AppRoutes.kt`、`MineScreen.kt`、`AccountSettingsScreen.kt`、`PlaylistScreens.kt`）**：
  - 顶层底栏精简为 **4 个 Tab**：`Library`（音频库）、`Playlists`（底栏短标签「列表」，顶栏标题「收藏与列表」，统一 `maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis`，确保 `360dp` 窄屏与 `2.0x` 字体缩放下单行不折行不截断）、`Online`（在线搜索）、`Mine`（我的），采用 **Filled（选中）/ Outlined（未选中）双态图标**（`LibraryMusic`、`QueueMusic`、`Search`、`Person`）。
  - **「收藏与列表」（`Routes.Playlists`）**：顶部为「系统快捷区」（喜欢 / 稍后听 / 最近播放 / 书签，支持点击播放/跳时、直达所属作品/目录、受控清空最近播放与书签删除），下方清晰划分为「我的播放列表」（可新建/重命名/删除）与「收藏的在线合集（只读）」。
  - **「我的」（`Routes.Mine`）重构为只读个人资产中心**：由独立 `MineAssetsViewModel` 驱动（绝不接触密码/Cookie/Token），顶部展示账号健康状态卡（正常用 `StatusTone.Success`、未配置用 `StatusTone.Neutral`、过期/失效用 `StatusTone.Error` 并附直达「账号与登录」修复按钮），下方汇总 DLsite 已购快照（`null` 显式标明未同步，不假显示 `0`）、B 站收藏与视频、YouTube 列表与音轨、已下载离线文件与缓存占用，以及「应用与设置」入口卡片。
  - **「设置」（`Routes.Settings`）与「账号与登录」（`Routes.AccountSettings`）均为独立二级路由**（隐藏底栏与 `MiniPlayer`，顶部为带返回的 `AppTopBar`）：`AccountSettingsScreen` 承载 DLsite 网页/Cookie 登录、YouTube 账号与 B 站扫码/Cookie 配置表单，可从「我的」健康状态卡与「设置」进入。
  - **「下载与离线中心」（`OfflineHubScreen`）**：统一承载 `Routes.Downloads`、`Routes.SubtitleTasks`、`Routes.Stored` 与 `Routes.CacheSettings`（通过 `offlineHubEntry` 精准默认选中一级页签），顶部使用 `SegmentedTabBar` 切换「进行中任务（内含下载 / 字幕任务二级分段）」｜「已下载文件（多选时顶栏切换为 `SelectionTopBar` 并锁定一级切换）」｜「存储与缓存（仅操作 `cacheDir`，展示总缓存占用与临时听写音频缓存分项占用，绝不遍历清空 `filesDir`）」。
  - **数据与迁移（C09）与临时听写缓存模式（C10）**：`SettingsScreen` 新增「数据与迁移」分组（导出迁移包确认弹窗含白名单范围与零凭证/零本地音频说明及默认关闭的最近播放/搜索历史勾选行；导入迁移包预览弹窗展示导出时间、来源平台、各分类条数与按需显式的隐私历史勾选行，完成后汇总合并与跳过条数）；`SubtitlePrepSheet` 在未入库曲目支持临时缓存（`needsLibrarySave && supportsTempMedia`）时展示二选一单选卡（默认选中「仅临时缓存生成（不入库）」，隐藏入库/下载与 DLsite 模式卡并保留云端上传逐次确认；切至「加入音频库并下载后生成」后恢复完整入库与下载确认）。
  - **模型设置 3 路径引导（`ModelSettingsScreen`）**：顶部通过 3 张路径引导卡（本机离线 `ON_DEVICE`｜云端大模型 `CLOUD`｜局域网自部署 `SELF_HOSTED_LAN`，按 `whisperSetupPath` 分组）直观切换对应模型与必填配置；听写/翻译行为等高级调优项默认折叠在可展开区块中，展开动画遵循 `LocalReduceMotion`。
  - 底栏导航（`showBottomNavBar`）与迷你播放条（`showMiniPlayer`）显隐解耦：4 个 Tab 及作品/视频/合集/自建播放列表详情页同时展示底栏与 `MiniPlayer`；已下载文件（`Stored`）、下载（`Downloads`）、字幕任务（`SubtitleTasks`）、B 站收藏夹（`Favorites`）、DLsite 已购（`Purchases`）与 YouTube 列表（`YouTubeList`）等可发起播放的二级页隐藏 `NavigationBar` 但独立保留 `MiniPlayer`（独立态外层追加 `.navigationBarsPadding()` 适配手势条安全区，并通过 `Scaffold` `hostPadding` 衔接内容区，保持单一 `"player-cover"` 共享元素挂载与 `LocalReduceMotion` 退化一致）；播放页、设置及其子页（含 `AccountSettings`）、预览与网页验证页同时隐藏两者。
- **旗舰播放页（`NowPlayingScreen.kt`、`PlayerControls.kt`、`PlayerDialogs.kt`、`SubtitleReader.kt`、`SubtitleSearchSheet.kt`、`BookmarkDialogs.kt`）**：
  - 边缘到边缘双径向环境光晕 + 透明 `AppTopBar`；播放页（`Routes.NowPlaying`）全局 `SnackbarHost` 避让至 `AppTopBar` 下方顶部展示，不遮挡底部播控与队列栏，且队列弹层打开时暂停自动超时并在弹层顶部内嵌可撤销横条；主舞台使用 `AnimatedContent` 在「封面视图」与嵌入式 `SubtitleReader(embedded = true)` 之间**原地切换**（嵌入式顶栏带收起按钮、`40.dp` 小封面与曲目标题，列表上下 `24.dp` 羽化渐变），底部 `SeekBar`、响应式 5 键控制栏与单行 `PlayerDockAction`（`CircleShape`，`heightIn(min = 52.dp)`，含定时关闭 / 字幕切换 / 章节 / 队列）固定不跳动。主舞台高度不足 `160.dp` 时收紧字幕顶栏间距，并将字幕语言切换移入字幕菜单。
  - **A-B 区间循环与播放调优（C01 / C04 / C06）**：`PlayerQuickBar` 提供紧凑 `48.dp` 快捷按钮（`Icons.Default.Loop`），其调音胶囊在倍速、声道、响度增强或暂停回退任一生效时以 `secondaryContainer` 高亮；`SeekBar` 在设 A 或激活态下绘制 `primary` / `tertiary` 起止标记与区间高亮并展示紧凑单行状态条（未设 A 时保持零额外高度）。`AudioTuningSheet` 与 `SettingsScreen`「播放调优」分区同步提供**响度增强**（默认关、`0..+12 dB` 预设芯片/滑块，附音轨音效不改系统音量说明）与**暂停回退**（默认关、`3 / 5 / 8 / 10 秒` 芯片，附时长与试听/A-B 边界说明），`AudioTuningSheet` 内另提供设 A / 设 B / 清除区块。
  - **多来源失败恢复（C07）**：`PlaybackErrorBanner` 在 `errorContainer` 卡片中按优先级展示重试、本地副本直切（`LocalCopy`）、其他来源候选（`AltSourceTrack`，点击弹出显式确认 `AlertDialog` 展示来源、作品/曲目标题、时长差与跨版本警示，严禁静默切换）及所属作品跳转（`OpenWorkDetails`），弹窗打开时同步禁用封面区下滑收起手势。
  - **字幕检索与片段操作**：`SubtitleReader` 支持曲内内联检索（关键词 `primaryContainer` 高亮、命中计数、上下切换及紧凑「搜全库」按钮）、长按字幕行弹出单句收藏 / A-B 循环 / 多句片段选择，并在片段选择态下展示紧凑操作条；全库与作品内检索复用通用 `SubtitleSearchSheet`（300ms 防抖、`AppFilterChip` 范围切换、点击命中跳转并收起）。
  - **书签编辑与纯文本导出**：`BookmarksSheet` 兼容 `endPositionMs` 区间徽章（`tertiary` 语义色），支持编辑备注（`BookmarkEditDialog`）、区间书签一键 A-B 循环与纯文本导出（`BookmarkExportDialog`，仅复制/系统分享已脱敏文本）；「收藏与列表 → 书签」同步兼容区间徽章、备注编辑与纯文本导出。
  - `PlayerCollectionAction` 采用全胶囊 `CircleShape` `Surface`（`surfaceContainerHigh` + `1.dp` `outlineVariant` 描边，`widthIn(max = 260.dp)`，`heightIn(min = 48.dp)`）。
  - `SleepTimerDialog` 在倒计时生效时于顶部展示 `secondaryContainer` 剩余时间卡及全宽 `destructive = true` 的 `AppTonalButton` 取消计时按钮；存在睡前锚点时另展示「上次睡前锚点」回溯卡，定时自然到期横幅（`SleepNoticeBanner`）亦提供紧凑「回到睡前（mm:ss）」按钮。

---

## 4. 阴影、层级与边框风格（Elevation, Shadow & Borders）

- **层级优先策略**：默认采用 **Surface 色阶差**（`background` / `surface` `#F6F7FB` 或 `#10141C` 与 `surfaceContainer` `#E8EBF4` 或 `#1C2433`）区分信息卡片，避免在普通列表卡片上滥用阴影或描边。
- **阴影规范（克制使用）**：
  - 悬浮迷你播放条 `MiniPlayerCard`：`shadowElevation = 6.dp`（配 `1.dp` `outlineVariant.copy(alpha = 0.65f)` 描边）。
  - 播放页主播放键 `PlayButton`：`shadowElevation = 4.dp`；全尺寸专辑封面：`.shadow(16.dp, MaterialTheme.shapes.extraLarge)`（外边距置于共享元素边界之外）。
  - 一般列表卡片（`AccountCard`、`WorkCard`、`SettingsGroup`）不使用额外 `tonalElevation` 或 `shadowElevation`（`OnlineScreens` 个别内部辅助区仅保留 `tonalElevation = 1.dp`）。
- **分隔线与边框**：
  - 同一 `SettingsGroup` 或设置分区内的连续条目使用 Material 3 `HorizontalDivider()`（无额外自定义硬边框）。
  - 桌面悬浮字幕窗（`DesktopSubtitleWindow`）在深色半透明浮层外周使用 `setStroke(dp(1), 0x2EFFFFFF)`（1dp 约 18% 白描边）提升多背景边缘可辨度。

---

## 5. 图标库规范（Iconography）

- **主图标库**：Material Icons Extended（`androidx.compose.material:material-icons-extended`）。
  - 常规使用 `Icons.Default.*`（Filled 风格，如 `PlayArrow`、`Pause`、`SkipPrevious`、`SkipNext`、`Replay10`、`Forward10`、`Search`、`Close`、`MoreVert`、`Check`、`ArrowDropDown`、`Visibility`、`VisibilityOff`、`Tune`、`Refresh`、`SelectAll`、`Deselect`、`LibraryAdd`、`CollectionsBookmark`、`ContentCut`、`KeyboardArrowDown` 等）。
  - 具方向语义的图标优先使用 `Icons.AutoMirrored.Filled.*`（`ArrowBack`、`ArrowForward`、`QueueMusic`、`PlaylistAdd`、`InsertDriveFile`）。
  - 轻量辅助指示与底栏未选中态使用 `Icons.Outlined.*`（如 `Icons.Outlined.Timer`、`Icons.Outlined.Subtitles`、`Icons.Outlined.CollectionsBookmark`、`Icons.Outlined.ErrorOutline`、`Icons.Outlined.Settings`、`Icons.Outlined.LibraryMusic`、`Icons.Outlined.Search`、`Icons.Outlined.Person`、`Icons.AutoMirrored.Outlined.QueueMusic`）。
- **原生视图矢量资源（`res/drawable/`）**：脱离 Compose 的 `WindowManager` 悬浮字幕窗统一使用内置 24dp 可着色矢量图标 `ic_desktop_skip_previous.xml`、`ic_desktop_play.xml`、`ic_desktop_pause.xml`、`ic_desktop_skip_next.xml`、`ic_desktop_lock.xml`、`ic_desktop_close.xml`，禁止直接引用样式不统一的 `android.R.drawable.*`。
- **图标无障碍**：带伴随文字的装饰性图标传 `contentDescription = null`；纯图标按钮与状态操作必须引用 `strings*.xml` 中的 `a11y_*` 字符串。

---

## 6. 动效原则（Motion & Transitions）

基于 `Motion`（`ui/theme/Motion.kt`）统一定义节奏与物理反馈：

- **时长分档**：
  - `Motion.short = 150ms`：元素退场、轻量切换。
  - `Motion.medium = 300ms`：元素入场、底栏/覆盖层显隐、字幕高亮色渐变。
  - `Motion.long = 450ms`：主题种子色（含封面取色）全局过渡。
  - 进度条平滑追随：`tween(400, easing = LinearEasing)`（`RoundedProgress` 与 `MiniPlayerCard`）。
- **缓动与弹簧曲线**：
  - 入场（`enterSpec`）：`Motion.enter = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1f)`（快启稳落）。
  - 退场（`exitSpec`）：`Motion.exit = CubicBezierEasing(0.3f, 0f, 0.8f, 0.15f)`（干脆收尾）。
  - 按压反馈（`pressSpec`）：`spring(dampingRatio = 0.6f)`，配合 `Modifier.pressScale` 缩放至 `0.96f`。
  - 位移弹性（`moveSpec`）：`spring(stiffness = Spring.StiffnessMediumLow)`。
- **交互一致性与手势规范**：
  - **保留水波纹**：所有标准交互按钮（含 `PlayButton`、`PlayerDockAction`、`PlayerCollectionAction`）保留 Material 默认点击涟漪，禁止设置 `indication = null`。
  - **共享元素过渡**：`MiniPlayer` 与 `NowPlayingScreen` 封面共享 `"player-cover"`，间距装饰必须放在 `sharedElement` 修饰符外部，防止过渡跳变。开启系统减少动效时跳过共享元素过渡。
  - **迷你播放条手势（`MiniPlayer`）**：支持水平左右滑动切歌（阈值 `72.dp`，跟手位移 `0.55f` 上限 `56.dp`，松手按 `spring(dampingRatio = 0.72f, stiffness = 420f)` 回弹）与上滑阈值 `48.dp` 打开播放页，均附触觉反馈并遵循 `LocalReduceMotion`（开启减动效时取消跟手偏移与弹簧回弹，手势功能仍保留）。
  - **播放页封面区下滑收起手势（`NowPlayingScreen`）**：仅挂载在封面视图分支（绝不挂到 `SubtitleReader`），且任一弹层/弹窗打开时强制禁用；封面滚动到顶后通过 `NestedScrollConnection` 与顶栏拖拽捕获向下余量，配合 `dampenedSwipeOffset` / `shouldDismissNowPlayingSwipe` 判定收起或回弹，非紧凑高度下在顶栏下方居中显示 `36.dp × 4.dp` 胶囊指示条；遵循 `LocalReduceMotion`（开启减动效时取消位移与透明度动画，松手收起判定仍生效）。
  - **双向嵌套滚动接力**：`WorkFileBrowser` 与 `WorkPageScrollConnection` 使用 Compose 样条衰减曲线（`rememberSplineBasedDecay()`），向下优先折叠外层再带动文件列表，向上优先滚回文件顶部再将剩余速度交给外层。
- **系统减动效尊重（强制）**：所有显式动画必须读取 `LocalReduceMotion.current`（读取系统 `Settings.Global.ANIMATOR_DURATION_SCALE == 0f`），开启减少动效时动画规格立即退化为 `snap()`、转场退化为 `EnterTransition.None` / `ExitTransition.None` 并禁用图片 `crossfade`。
