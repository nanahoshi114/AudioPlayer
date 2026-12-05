# Android 端全量 UI 审校重构、全胶囊按钮统一与播放体验升级实施计划

## 1. 目标与现状体检

### 1.1 全库按钮与组件现状统计

对 Android 端全部 UI 源码（`ui/` 与 `MainShell.kt`，共 259 处按钮/筛选/切换组件调用）进行只读盘点后，核心数据如下：

| 组件类型 | 调用次数 | 占比 / 现状诊断 |
| --- | ---: | --- |
| `TextButton`（无底色、无边框纯文字） | 141 | **54.4%**——被过度当作万能按钮，承担了提交、下载、重试、刷新、搜索触发、收藏等大量本应具备清晰边界的操作 |
| `IconButton`（无底色纯图标） | 46 | 全库 `FilledIconButton`、`FilledTonalIconButton`、`OutlinedIconButton` 均为 **0 处**，导致所有图标操作权重扁平 |
| `Button`（实心圆角主按钮） | 17 | 仅零星出现在部分卡片或空态，同类页面使用不一致 |
| `FilterChip` | 14 | 与无框 `DropdownFilterButton` 并排混用，高度、边框与激活态割裂 |
| `SegmentedTabBar` / `OutlinedButton` | 10 / 10 | 仅局部新页面使用，旧页面仍大量停留在裸 `TextButton` |
| `DropdownFilterButton` | 9 | 内部实现为裸 `TextButton` + 下拉箭头，视觉像漂浮文字链接 |
| `FilledTonalButton` | 8 | 仅零星用于下载失败重试、播放页局部与作品页顶部 |
| `ExtendedFloatingActionButton` | 4 | 音频库、播放列表、在线作品页的展开行为、配色与遮挡控制不统一 |
| `AssistChip` | 1 | 仅用于睡眠定时预设 |

### 1.2 两个底层结构性根因

1. **规范层缺口**：[DESIGN.md](../../../DESIGN.md) 明确了色彩、排版、圆角、阴影、图标与动效规范，但缺少**按钮与筛选操作层级契约**，导致各模块开发时各自混用实心按钮、描边按钮与纯文字按钮。
2. **默认主题 Surface 色阶缺失导致串色**：[Theme.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/theme/Theme.kt) 中的默认 `LightColorScheme` 与 `DarkColorScheme` 只显式定义了 `surfaceContainer`，未定义 `surfaceContainerLowest / Low / High / Highest` 与 `outline / outlineVariant`。这导致默认蓝紫主题下，底栏 `NavigationBar`、弹层 `ModalBottomSheet`、弹窗 `AlertDialog` 以及 `FilterChip` / `OutlinedButton` 边框全部回退到 Material 3 自带偏暖紫灰，与冷蓝灰主背景（`#F6F7FB` / `#10141C`）及容器色（`#E8EBF4` / `#1C2433`）存在色相割裂。

### 1.3 七大样式分裂点与八项布局/人体工学缺陷

- **样式分裂（7 项）**：
  1. 「我的」三张账号卡（DLsite / B 站 / YouTube）三种按钮画风，且 B 站卡片在未登录态仍渲染可点击的「退出登录」。
  2. 在线搜索与已购作品筛选行将带边框 `FilterChip` 与无框 `DropdownFilterButton` 混排。
  3. 播放页空语音态与无字幕态对同一「选择字幕」操作分别使用裸 `TextButton` 与 `OutlinedButton`。
  4. 任务中心下载失败用 `FilledTonalButton`，听写失败与翻译失败退回裸 `TextButton`。
  5. 四大详情页（在线作品、库内作品、B 站分 P、B 站合集）操作栏与下载按钮四套写法。
  6. 模型设置页危险清除/删除操作使用无警示色裸 `TextButton`，缓存页单按钮孤立偏左。
  7. 弹窗与选择弹层混用双 `TextButton`、居中 `TextButton`、裸 `Box.clickable` 与 `ListItem`，多处将「取消」放进 `confirmButton` 槽位。
- **布局与交互缺陷（8 项）**：
  1. 音频库排序键在根目录位于筛选行末尾，进入子文件夹后跳进 `SearchField` 内部右侧与清除键挤在一起；导入 FAB 弹出右下角小菜单且折叠态缺 `contentDescription`。
  2. B 站与 YouTube 搜索页未接入 `CollapsingTop`，头部 5–6 层固定堆叠；「查找」按钮位于计数行右侧；B 站 UP 主主页进入多选后形成双顶栏。
  3. 在线作品搜索 6 个筛选挤在同一横向滚动行，高频「排序」滚出屏幕外；`SearchComposer` 条件按钮行无 `FlowRow` 与换行保护。
  4. B 站/YouTube 视频行右侧 `⋮` 菜单仅含 1 项「加入音频库」（YouTube 已入库时点开更是唯一灰掉的禁用项）。
  5. 播放页底部动作栏 `FlowRow` 因长标题与动态「取消定时」按钮频繁折行抖动；不透明顶栏硬截断顶部渐变背景；全屏 `SubtitleReader` 盖死封面、进度条与播控键。
  6. `WorkHeader` 给不可点击的 `MutedFactLabel` 也加上 `48.dp` 最小高度撑出空白；`LibraryWorkScreen` 把 `48.dp` `FilterChip` 塞进 `SectionHeader` 撑歪分区头；`PlaylistDetailScreen` 空标题 `AppTopBar("")` 白耗 56dp 高度，且曲目删除无确认/撤销保护。
  7. `JapaneseAsmrVerificationScreen` 顶栏左右同时存在不同语义的返回（`controller.leave`）与关闭（`onBack`）；`DlsiteWebLogin` 缺少左栏返回/关闭入口；主完成键挤在顶栏右上角。
  8. `LibraryShared` 多选溢出菜单两个破坏性操作共用完全相同的红色垃圾桶图标；`FavoriteScreen` 缺全选与选中数量反馈且 `ListItem` 与 `Checkbox` 双重绑定点击。

### 1.4 硬性约束（全程不得突破）

- 严格遵守 [AGENTS.md](../../../AGENTS.md)、[DESIGN.md](../../../DESIGN.md) 与 [ui-and-library.md](../ui-and-library.md)。
- **不变更 Room `AppDatabase` v25 表结构**，不破坏已有曲目、作品与字幕绑定关系。
- 禁止在 Kotlin 中硬编码用户可见中文 UI 文案与无障碍标签，全部写入 `Android/app/src/main/res/values/strings*.xml`。
- 所有显式动效必须尊重 `LocalReduceMotion.current`；深浅模式判断统一使用 `LocalDarkTheme.current`；保留 Material 默认点击涟漪（禁止 `indication = null`）。
- 未经用户明确要求，禁止执行 `git commit`、`git push` 或擅自安装至真机/模拟器。

---

## 2. 已确认的设计决策与 5 级全胶囊按钮契约

> [!IMPORTANT]
> 以下 4 项设计与实施决策已由用户确认锁定，后续各阶段严格按此落地：
>
> 1. **经典全胶囊（`CircleShape`）**：全应用所有容器按钮（主按钮、次级 Tonal、描边按钮、图标容器按钮）、筛选芯片（`FilterChip`）及下拉筛选触发器统一采用全胶囊形态（`CircleShape`）。
> 2. **底栏精简 5 Tab → 4 Tab**：底部导航栏收敛为 **音频库 / 播放列表 / 在线搜索 / 我的** 4 个核心 Tab；将「设置」收敛为独立二级页，通过「我的」页顶栏齿轮按钮及页面底部「应用与设置」卡片进入；底栏图标全面升级为未选中 `Outlined` → 选中 `Filled` 双态切换。
> 3. **播放页旗舰级重构**：全透明边缘到边缘氛围光晕舞台 + 同屏「封面模式 ↔ 沉浸字幕模式」无缝切换（下半区 `SeekBar`、5 键播控与固定单行工具坞始终常驻可操作）+ 播放主键形态弹簧形变 + 固定单行工具坞。
> 4. **三阶段渐进实施**：按「阶段 1（设计地基与按钮统一）→ 阶段 2（详情、搜索与库布局重构）→ 阶段 3（播放体验与 4-Tab 壳重构）」依次推进，每阶段完成后独立执行编译、Lint 与单元测试验收。

### 2.1 5 级全胶囊语义按钮契约（写入 `DESIGN.md`）

在 `ui/components/AppButtons.kt` 中封装统一组件，全库禁用散乱样式选择：

| 层级 | 组件名 | 底层样式与容器 | 触控与动效 | 允许使用场景与严格限制 |
| --- | --- | --- | --- | --- |
| **Tier 1** | `AppPrimaryButton` | `Button` + `CircleShape`，`primary` / `onPrimary`（危险态 `error` / `onError`） | `pressScale` + `heightIn(min = 48.dp)` | 每张卡片或每个视口最多 1 个：核心转化动作（播放全部、加入音频库、登录、保存配置、确认清理） |
| **Tier 2** | `AppTonalButton` / `AppTonalIconButton` | `FilledTonalButton` / `FilledTonalIconButton` + `CircleShape`，`secondaryContainer`（危险态 `errorContainer`） | `pressScale` + `>= 48.dp` | 高频次级或重要确认动作（下载整部作品、追加队列、任务重试、生成并翻译、单行快捷入库/下载、强确认弹窗主操作） |
| **Tier 3** | `AppOutlinedButton` / `AppOutlinedIconButton` / `AppFilterChip` / Chip 化 `DropdownFilterButton` | 1dp `outlineVariant` 边框（危险态 `error` 边框与文字），`CircleShape` | `pressScale`（交互按钮）+ `>= 48.dp` | 辅助工具动作（关联本地、刷新、选择字幕、浏览器打开、失败任务删除记录）与全部筛选/排序触发器 |
| **Tier 4** | `AppTextButton` | 无容器纯字，`CircleShape` 裁剪涟漪 | `heightIn(min = 48.dp)` | **严格限流 3 类场景**：① 弹窗中性「取消 / 关闭」；② 路径面包屑；③ 带方向小箭头的正文展开/收起。严禁用于表单提交、搜索触发、重试、下载或收藏 |
| **Tier 5** | `destructive = true` 语义变体 | Tier 1/2/3/4 均支持 `destructive: Boolean` | 同对应层级 | 退出登录、清空配置、删除模型、删除下载副本、放弃任务、清空队列、移出播放列表 |

---

## 3. `gpt-6.2-astra (high)` 异构审阅结论与甄别裁决

在方案定稿前，已通过 `codex-max`（`gpt-6.2-astra`，`effort = high`，只读模式）对照真实源码与测试集完成一轮异构审阅。主控逐条核验代码与测试后，采纳其中 **10 条高价值发现**，同时过滤掉 **4 条过度防御性纠偏**。

### 3.1 已采纳的 10 条高价值发现

| 级别 | 核实位置 | 审阅发现的问题 | 本计划采纳的修正方案 |
| --- | --- | --- | --- |
| **P0** | [AppGlobalOverlays.kt:111](../../app/src/main/java/com/nanahoshi/audioplayer/AppGlobalOverlays.kt#L111) | 若给所有 `alreadyInLibrary` 剪贴板预览都加「查看详情」，已入库的单 P B 站/YouTube 视频也会被送进 `Routes.onlineWork(workno)`，把 BV/YT ID 当成 RJ 号查询报错 | 仅对具备作品详情页的来源（`ASMR` / `JAPANESE_ASMR` / `dlsiteWork != null`）在 `alreadyInLibrary` 态展示「查看详情」按钮；单 P B 站与 YouTube 已入库时只显示「关闭」 |
| **P0** | [NowPlayingScreen.kt:626](../../app/src/main/java/com/nanahoshi/audioplayer/ui/player/NowPlayingScreen.kt#L626) | 固定单行工具坞合并独立「取消定时」按钮后，`SleepTimerDialog` 内原有的取消按钮只负责关弹窗，会导致用户无法关闭生效中的睡眠定时 | 保持底部单定时按钮槽位；定时生效时显示激活态倒计时胶囊，点击打开的 `SleepTimerDialog` 内增加显式破坏性胶囊「取消定时」直连 `cancelSleepTimer()` |
| **P0** | [AppNavHost.kt:297](../../app/src/main/java/com/nanahoshi/audioplayer/AppNavHost.kt#L297) | 删除 `TabGraphs.Settings` 后，若旧版本挂起在「设置」Tab 的进程被恢复，Navigation 2.10.2 还原 `rememberNavController()` 中已不存在的 `tab/settings` 节点会抛出 `IllegalStateException` | 在 `MainShell.kt` 中用 `key("nav-4tab")` 隔离 4-Tab 导航器状态，覆盖安装时旧栈安全回退至音频库根路由，新版本进程重建堆栈完整保留 |
| **P1** | [JapaneseAsmrWebBridge.kt:142](../../app/src/main/java/com/nanahoshi/audioplayer/ui/asmr/JapaneseAsmrWebBridge.kt#L142) | JA 验证页顶栏左箭头 `controller.leave(onBack)` 会先遍历 WebView 历史，而右关闭 `×` 直接 `onBack` 一键退出；直接删掉 `×` 会导致进入多层网盘页面后无法一步退出 | 顶栏收敛为：左 `×`（直连 `onBack` 一键退出）+ 右「刷新」；同时 `BackHandler` 仍保留 `controller.leave(onBack)` 逐页回退网页历史 |
| **P1** | [PlaylistScreens.kt:139](../../app/src/main/java/com/nanahoshi/audioplayer/ui/playlist/PlaylistScreens.kt#L139) | 从「播放列表」点开收藏的 B 站合集走 `Routes.Playlist` 分支嵌入 `BiliCollectionScreen`，若只把 `Routes.BiliCollection` 加入 `isEdgeToEdgeTopRoute`，该入口的沉浸式 Hero 会被状态栏顶下 | 在 `AppRoutes.kt` 中让 `BiliCollection` 支持可选 `playlistId` 参数，从播放列表点开收藏合集直接导航到 `Routes.BiliCollection`，消除双路由套壳与闪烁 |
| **P1** | [OnlineSearchScreen.kt:479](../../app/src/main/java/com/nanahoshi/audioplayer/ui/asmr/OnlineSearchScreen.kt#L479) | `SearchComposer` 在「在线搜索」Tab 内部展开，若直接放置内联 `AppTopBar` 会与外层 `MainTopBar` 叠成双顶栏 | 将 `OnlineSearchSource.WORKS.topBarOwnerKey(entryId)` 传给 `WorkSearchScreen`，处于编辑态时通过 `TopBarOverride` 接管外层顶栏 |
| **P1** | [BiliBrowser.kt:59](../../app/src/main/java/com/nanahoshi/audioplayer/ui/bilibili/BiliBrowser.kt#L59) | B 站浏览包含 4 套滚动状态（视频 / UP 主 / 投稿 / 合集目录），原 `state` 变量未包含 `collectionState`，直接套 `CollapsingTop` 会读错列表导致折叠错位 | 按当前展示分支动态绑定 `CollapsingTop` 的 `canCollapse`、`isEmpty` 与 `resetKey`，确保 4 个分支切换互不干扰 |
| **P1** | [PlaylistScreens.kt:75](../../app/src/main/java/com/nanahoshi/audioplayer/ui/playlist/PlaylistScreens.kt#L75) | `collectionSources` 初始收集状态为 `emptyList()`，Room 首帧发射前的一瞬间会把收藏合集误判为自建列表而闪出重命名/删除菜单 | 改为 `collectAsStateWithLifecycle(null)`，仅当 `sources != null && playlist.id !in sourcesByPlaylist` 时展示用户歌单 `⋮` 菜单 |
| **P2** | [LibraryShared.kt:142](../../app/src/main/java/com/nanahoshi/audioplayer/ui/library/LibraryShared.kt#L142) & [SubtitlePickerSheet.kt:401](../../app/src/main/java/com/nanahoshi/audioplayer/ui/components/SubtitlePickerSheet.kt#L401) | 修正双垃圾桶图标实际位于 `LibraryShared.kt`（而非 `LibraryListings.kt`）；同时避免遗漏字幕选择弹层与作品语言版的原生 `FilterChip` | 纳入阶段 1 与阶段 2 文件清单，全库清零原生 `FilterChip` |
| **P2** | [BiliCollectionUiAndroidTest.kt:65](../../app/src/androidTest/java/com/nanahoshi/audioplayer/bilibili/BiliCollectionUiAndroidTest.kt#L65) | 合集排序测试会连续两次点选「随机」以触发重新洗牌，改造 `DropdownFilterButton` 时不得短路重复选择 | 菜单项保持每次点击必调用 `onSelect(option)`，`active` 属性只控制胶囊视觉高亮 |

### 3.2 已过滤/克制处理的 4 条过度防御纠偏

| Astra 审阅点 | 过度防御表现 | 核实依据与本计划理性取舍 |
| --- | --- | --- |
| [NowPlayingScreen.kt:587](../../app/src/main/java/com/nanahoshi/audioplayer/ui/player/NowPlayingScreen.kt#L587)（5 键播控总宽 332dp vs 280dp） | 要求为 280dp 窄宽重做整套响应式按钮尺寸与测试 | 真实机型设计基线为 [DESIGN.md](../../../DESIGN.md) 规定的 `360dp + 2.0x`；`280dp` 仅为单组件测试 `PlayerCollectionActionAndroidTest` 的测试盒宽度，现网 `332dp` 运行正常。仅在 `maxWidth < 340.dp` 时微调播放键左右外边距（`10.dp → 4.dp`）与间距（`6.dp → 2.dp`）即可，不过度复杂化 |
| [PlaylistScreens.kt:75](../../app/src/main/java/com/nanahoshi/audioplayer/ui/playlist/PlaylistScreens.kt#L75)（要求再在删除逻辑加防线） | 担心收藏合集被 `deletePlaylist()` 误删，要求在列表删除路径重复加校验 | 已在 [LibraryPlaylistQueueOps.kt](../../app/src/main/java/com/nanahoshi/audioplayer/data/LibraryPlaylistQueueOps.kt#L45) 为 `deletePlaylist()` 补上收藏合集只读校验，并在同一事务中检查来源和删除自建列表。界面等待 `sources` 首次返回后再开放行导航和自建列表菜单。 |
| [DeleteAudioDialog.kt:167](../../app/src/main/java/com/nanahoshi/audioplayer/ui/components/DeleteAudioDialog.kt#L167)（担心吞掉「保留字幕」） | 担心两按钮改写丢失 `onConfirm(false)` 分支 | 本计划已明确保留三按钮结果（破坏性确认 Tonal + 描边「保留字幕」+ 文本「取消」），改用 `FlowRow` 保证窄屏与大字号安全，无需额外状态封装 |
| [SubtitleReader.kt:218](../../app/src/main/java/com/nanahoshi/audioplayer/ui/player/SubtitleReader.kt#L218)（担心嵌入态丢失按钮与高度异常） | 担心隐藏工具栏后无法触发翻译/润色，或列表嵌套滚动失效 | 本计划明确在字幕模式顶栏保留翻译/润色/中止/菜单，且字幕 `LazyColumn` 位于外部非滚动上舞台 `Modifier.weight(1f)` 容器内（不进 `verticalScroll`），按设计直写即可 |

---

## 4. 多模型协同分工与并发隔离方案

结合本机已验证的调度环境（[routing.json](/Users/nanahoshi/.gemini/config/plugins/harness-router/skills/harness-router/resources/routing.json) 中 `antigravity`、`claude`、`codex` 均 `enabled: true` 且零配置漂移），三阶段实施采用**主控定契约 → 双轨并行写代码 → 主控整合与验证 → 异构只读二审**的高效流水线。

### 4.1 多模型能力角色矩阵

| 角色分工 | 调度节点与参数 | 擅长场景 | 职责边界 |
| --- | --- | --- | --- |
| **总控与旗舰视觉主笔** | `agy-self` / `agy-deep`（Antigravity 主会话 / `gemini-4-neon-xhigh`） | 全局审美与动效质感、基础组件 API 设计、共享资源落盘、跨分支整合、Gradle 验证 | 负责每阶段 **Gate 0** 公共组件与 `strings*.xml` 落盘；主笔阶段 3 播放页与 MiniPlayer 旗舰视觉；全权负责 diff 合入与最终验证交付 |
| **状态机、导航与测试敏感型主程** | `codex-balanced`（**`gpt-6.2-sol`，`effort = "high"`**，通过 `harness_dispatch_write(..., worker="codex-balanced", effort="high", worktree=true)`） | 多状态流交互、WebView 桥接、导航栈隔离、折叠滚动边界与测试契约守护 | 专攻强状态/生命周期页面（账号中心与二维码态、任务中心多流、WebView 验证页、B 站 4 状态折叠、4-Tab 导航迁移及单测更新） |
| **高吞吐批量页面迁移主程** | `agy-fast`（**`gemini-4-hydrogen-high`**，在启用 `/swarm` 时通过 `model="gemini-4-hydrogen-high", workspace="share"` 派发；未启用 `/swarm` 时使用原生 `invoke_subagent(Model="flash", Workspace="share")` 平替） | 共享契约确定后的大批量页面样式统刷、表单/弹窗对齐、文档批量同步 | 承接各阶段互斥文件集合的胶囊化迁移、详情页模板同步、设置页/弹窗/列表页改造与末尾文档对齐 |
| **独立异构只读二审** | 视主写者交叉选型：`gpt-6.2-sol`（`high`）或 `gpt-6.2-astra`（`medium`/`high`）审 Gemini 代码；`agy-self`/`agy-deep` 审 Codex 代码 | 防止同族盲区、检查红线与未测边界 | 仅以 `read-only` 模式审查 `git diff` 与关键测试；所有审阅结论须经主控核实源码并过滤过度防御后再决定是否修补 |

### 4.2 每阶段标准并发流水线与零冲突隔离铁律

```mermaid
flowchart LR
    G0["Gate 0: 主控 agy-self\n落盘共享基建与 strings*.xml"] --> P1["Slice B: gpt-6.2-sol high\nworktree 独立工作树"]
    G0 --> P2["Slice C: gemini-4-hydrogen-high\nshare 独立工作副本"]
    P1 --> M["主控审查 diff 并合入"]
    P2 --> M
    M --> V["Gradle 编译 + Lint + 单测"]
    V --> R["异构只读二审 & 阶段交付"]
```

**并发写隔离四条铁律：**
1. **单文件单写入者**：同一阶段内，`Slice B` 与 `Slice C` 的文件清单**绝对互斥**，严禁跨清单改动对方文件。
2. **资源文件归主控独占**：所有 `res/values/strings*.xml` 新字符串与 `a11y_*` 标签全部由主控在 **Gate 0** 预先添加；并行 Worker 禁止直接编辑 `strings*.xml`（若发现临时漏键，在汇报末尾列出精确名称，由主控合入时统一补写）。
3. **契约先行**：`AppButtons.kt`、`DropdownFilterButton.kt`、`AccountCard.kt`、`TaskRowScaffold.kt`、`WorkHeader.kt`、`SearchField.kt` 等共享 API 由主控在 Gate 0 编译通过后再启动并行分片，并行 Worker 只做消费，不擅自更改共享签名。
4. **故障与配额降级**：若 `codex-balanced` 遇配额耗尽（`quota_exhausted`），本会话立即熔断 Codex 通道（传递 `exclude_harnesses = ["codex"]`），核查 worktree 半成品后由 `agy-deep` / `agy-self` 接手；每个 `write` 分片合入前必须检查 `git status` / `git diff` 确认无越界改动。

### 4.3 三阶段精确分片与文件所有权清单

| 阶段 | 分片 | 执行模型与隔离模式 | 独占修改文件清单 |
| --- | --- | --- | --- |
| **阶段 1** | **1A（Gate 0 前置）** | `agy-self`（主工作区） | `ui/theme/Color.kt`、`ui/theme/Theme.kt`、`ui/components/AppButtons.kt`（新建）、`ui/components/DropdownFilterButton.kt`、`ui/components/States.kt`、`ui/components/AccountCard.kt`、`ui/download/TaskRowScaffold.kt`、`res/values/strings_*.xml`、`DESIGN.md` |
| **阶段 1** | **1B（并行状态与认证流）** | `gpt-6.2-sol` (`high`, `worktree`) | `ui/asmr/MineScreen.kt`、`ui/youtube/YouTubeScreens.kt`（仅限 `YouTubeAccountCard` 区块）、`ui/download/DownloadScreen.kt`、`ui/download/TaskProgressContent.kt`、`ui/asmr/DlsiteWebLogin.kt`、`ui/asmr/JapaneseAsmrVerificationScreen.kt`、`ui/components/DeleteAudioDialog.kt`、`ui/importing/ClipboardImportDialog.kt`、`AppGlobalOverlays.kt`、`ui/bilibili/BiliImportDialog.kt` |
| **阶段 1** | **1C（并行设置与弹窗统刷）** | `gemini-4-hydrogen-high` (`share`) | `ui/settings/ModelSettingsScreen.kt`、`ui/settings/CacheScreen.kt`、`ui/settings/AboutScreen.kt`、`ui/settings/SettingsComponents.kt`、`ui/download/StoredFilesScreen.kt`、`ui/components/SubtitlePickerSheet.kt`、`ui/components/ConfirmActionDialog.kt`、`ui/components/DlsiteDownloadDialog.kt`、`ui/components/ChapterSplitDialogs.kt`、`ui/player/PlayerDialogs.kt`（仅胶囊按钮样式化）、`ui/library/LibraryRows.kt`（仅 `PlaylistPickDialog` 与 `CachePickDialog`） |
| **阶段 2** | **2A（Gate 0 前置）** | `agy-self`（主工作区） | `ui/components/WorkHeader.kt`、`ui/components/Bars.kt`、`ui/components/SearchField.kt`、`AppRoutes.kt`（`BiliCollection` 直达与 `isEdgeToEdgeTopRoute`）、`AppNavHost.kt`（同步路由参数）、`res/values/strings_*.xml` |
| **阶段 2** | **2B（并行 B 站与搜索流）** | `gpt-6.2-sol` (`high`, `worktree`) | `ui/bilibili/BiliBrowser.kt`、`ui/bilibili/CollectionCatalogue.kt`、`ui/bilibili/BiliCollectionScreen.kt`、`ui/bilibili/BiliVideoScreen.kt`、`ui/playlist/PlaylistScreens.kt`、`ui/asmr/OnlineSearchScreen.kt`、`test/.../ImmersiveHeroLayoutTest.kt`（本阶段更新） |
| **阶段 2** | **2C（并行详情与库统刷）** | `gemini-4-hydrogen-high` (`share`) | `ui/asmr/OnlineWorkScreen.kt`、`ui/library/LibraryWorkScreen.kt`、`ui/library/LibraryShared.kt`、`ui/library/LibraryScreen.kt`、`ui/library/LibraryRows.kt`、`ui/youtube/YouTubeScreens.kt`（仅限 `YouTubeBrowser` 区块）、`ui/asmr/PurchasesScreen.kt`、`ui/library/FavoriteScreen.kt`、`ui/library/FilePreviewScreen.kt` |
| **阶段 3** | **3A（旗舰视觉主笔）** | `agy-self` / `agy-deep`（主工作区） | `ui/player/NowPlayingScreen.kt`、`ui/player/PlayerControls.kt`、`ui/player/SubtitleReader.kt`、`ui/player/PlayerDialogs.kt`（定时取消按钮）、`ui/player/MiniPlayer.kt`、`res/values/strings_*.xml` |
| **阶段 3** | **3B（4-Tab 导航壳重构）** | `gpt-6.2-sol` (`high`, `worktree`) | `AppRoutes.kt`、`MainShell.kt`、`AppNavHost.kt`、`ui/asmr/MineScreen.kt`（顶栏设置图标与设置入口卡片）、`ui/settings/SettingsScreen.kt`（`AppTopBar(onBack)`）、`test/.../AppNavigationTest.kt`、`test/.../ImmersiveHeroLayoutTest.kt` |
| **阶段 3** | **3C（文档与全库清扫）** | `gemini-4-hydrogen-high` (`share`) | `DESIGN.md`、`Android/docs/ui-and-library.md`、`Android/README.md`，并全库只读排查残留裸 `TextButton` / 原生 `FilterChip` 汇报主控清零 |

> [!NOTE]
> `YouTubeScreens.kt` 内含 `YouTubeAccountCard` 与 `YouTubeBrowser` 两个独立板块：阶段 1 仅 `1B` 修改 `YouTubeAccountCard`，阶段 2 仅 `2C` 修改 `YouTubeBrowser`，跨阶段不重叠，同一阶段零并行冲突。

---

## 5. 分阶段详细变更方案

### 阶段 1：设计地基、全胶囊按钮契约与管理/任务/弹窗大一统

#### 5.1 主题色阶补全与 `AppButtons.kt`
- 在 [Color.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/theme/Color.kt) 新增深浅色完整表面阶梯与轮廓 Token（浅色系围绕 `#F6F7FB` → `#FFFFFF` / `#F0F2F9` / `#E2E6F0` / `#DCE1EE` 及 `outline #747B8C` / `outlineVariant #C4CAD8`；深色系围绕 `#10141C` → `#0B0E14` / `#151B26` / `#222B3C` / `#293447` 及 `outline #8B94A6` / `outlineVariant #3A4356`），接入 [Theme.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/theme/Theme.kt)。
- 新建 `ui/components/AppButtons.kt` 实现 5 级全胶囊封装（全部默认 `shape = CircleShape`，内含 `pressScale` 与 `maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis`）。
- 改造 [DropdownFilterButton.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/components/DropdownFilterButton.kt)：文本触发器改为全胶囊 `FilterChip(selected = active, shape = CircleShape)`，保持每次点选菜单项均回调 `onSelect(option)`。
- 改造 [States.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/components/States.kt)：`EmptyState` 主按钮换用 `AppPrimaryButton`；`SkeletonWorkList` 改为 `Surface(shape = shapes.large, color = surfaceContainer)` + `84.dp` 方形封面占位，高度、圆角与 `WorkCard` 一致。
- 改造 [SubtitlePickerSheet.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/components/SubtitlePickerSheet.kt)：来源芯片改 `AppFilterChip`，时间轴步进按钮（`-0.5s` / `+0.5s` / 重置）改 `AppOutlinedButton` / `AppTextButton`。

#### 5.2 「我的」账号中心三卡一统与二维码弹窗修复
- 扩展 [AccountCard.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/components/AccountCard.kt)：支持可选 `sourceColor`（微饰条/状态徽章）、可选平台图标与顶栏 `onHelp` 图标按钮。
- 改造 [MineScreen.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/asmr/MineScreen.kt) 与 [YouTubeScreens.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/youtube/YouTubeScreens.kt) 的 `YouTubeAccountCard`：
  - 三张卡统一为「状态头部 → 说明文案 → 全胶囊动作区」；
  - B 站卡：删除 `L518` 禁用态「登录后查看收藏」按钮，**修复 `L521` 未登录态仍渲染「退出登录」按钮的缺陷**；帮助图标统一入卡片标题栏；
  - YouTube 卡：双等宽 `AppTonalButton`（「喜欢的视频」「稍后观看」）+ 登录态 `AppPrimaryButton` / `AppOutlinedButton` + 仅已登录显示的红色 `AppTextButton("退出登录")`；
  - `BiliQrDialog`：外层 `Column` 补 `Modifier.fillMaxWidth()`；失败与过期态保留 `244.dp` 固定占位区，过期时对原二维码叠加半透明暗层与居中 `AppPrimaryButton("刷新二维码")`。

#### 5.3 任务中心卡片化与失败动作统一
- 改造 [TaskRowScaffold.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/download/TaskRowScaffold.kt)：改为 `Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer)` 卡片（水平外边距 `16.dp`、垂直 `6.dp`、内边距 `16.dp`），头行放标题 + `StatusBadge`，中段放状态/进度/错因，底栏以 `FlowRow(spacedBy(8.dp))` 统一承载操作按钮，不再把两个按钮竖挤在 `ListItem.trailingContent`。
- 改造 [DownloadScreen.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/download/DownloadScreen.kt) 与 [TaskProgressContent.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/download/TaskProgressContent.kt)：
  - 下载 / 听写 / 翻译三类任务全面对齐：`AppOutlinedButton("中止")`、`AppTonalButton("重试/验证/重试翻译")`、`AppOutlinedButton(destructive = true, "删除/放弃任务")`；
  - 「展开详情 / 收起」配 `ExpandMore` / `ExpandLess` 小图标；「查看错误详情」使用胶囊描边/轻按钮。
- 改造 [StoredFilesScreen.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/download/StoredFilesScreen.kt)：`SubtitlePreviewDialog` 顶部删中/日文字幕改为 `AppOutlinedButton(destructive = true)`。

#### 5.4 设置页与 WebView 认证/验证页重构
- [ModelSettingsScreen.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/settings/ModelSettingsScreen.kt)：表单底栏改为 `AppPrimaryButton("保存")` + `AppOutlinedButton(destructive = true, "清除")`；离线模型面板下载/重试改为 `AppPrimaryButton`，取消改 `AppOutlinedButton`，删除模型改 `AppOutlinedButton(destructive = true)`。
- [CacheScreen.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/settings/CacheScreen.kt) & [AboutScreen.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/settings/AboutScreen.kt)：缓存页将用量统计与上限行收进 `SettingsGroup` 卡片并配全宽 `AppPrimaryButton("清理缓存")`；关于页按钮切换为 `AppPrimaryButton` + `AppOutlinedButton`。
- [DlsiteWebLogin.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/asmr/DlsiteWebLogin.kt) & [JapaneseAsmrVerificationScreen.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/asmr/JapaneseAsmrVerificationScreen.kt)：
  - 顶栏收敛为：左侧 `×`（一键退出）+ 右侧单 `Refresh` 图标；JA 验证页系统 `BackHandler` 保持 `controller.leave(onBack)` 逐页返回 WebView 历史；
  - 底部新增吸底 `Surface(color = surfaceContainer)` 操作栏（`.navigationBarsPadding().imePadding()`）：内含引导状态文本 + 全宽 `AppPrimaryButton`（完成登录 / 读取音轨 / 读取下载 / 重试）。

#### 5.5 弹窗与选择弹层标准化
- 改造 [ConfirmActionDialog.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/components/ConfirmActionDialog.kt)、[DlsiteDownloadDialog.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/components/DlsiteDownloadDialog.kt)、[ChapterSplitDialogs.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/components/ChapterSplitDialogs.kt)、[BiliImportDialog.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/bilibili/BiliImportDialog.kt)、[SettingsComponents.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/settings/SettingsComponents.kt)：确认动作升级为全胶囊 `AppTonalButton` / `AppPrimaryButton`（危险操作 `destructive = true`），取消统一为 `AppTextButton` 且严格处于 `dismissButton`。
- 改造 [DeleteAudioDialog.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/components/DeleteAudioDialog.kt)：保持三分支语义不变，在按钮区用 `FlowRow` 排列 `AppTonalButton(destructive = true)`（确认删除）、`AppOutlinedButton`（「保留字幕」）与 `AppTextButton`（「取消」），确保 `LocalRemovalDialogAndroidTest` 全部通过。
- 改造 [ClipboardImportDialog.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/importing/ClipboardImportDialog.kt) 与 [AppGlobalOverlays.kt](../../app/src/main/java/com/nanahoshi/audioplayer/AppGlobalOverlays.kt)：所有详情跳转补 `!state.busy` 防重入；对 `alreadyInLibrary` 状态，**仅当来源为作品详情支持源（`ASMR` / `JAPANESE_ASMR` / `dlsiteWork != null`）时提供 `AppTonalButton("查看详情")`**，单 P B 站与 YouTube 仅展示「关闭」。
- 将 `PlaylistPickDialog`、`CachePickDialog`（[LibraryRows.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/library/LibraryRows.kt)）、浏览器打开方式选择（[OnlineWorkScreen.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/asmr/OnlineWorkScreen.kt)）与单视频分 P 选择（[BiliCollectionScreen.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/bilibili/BiliCollectionScreen.kt)）升级为带 `ModalSheetHeader` + `ListItem` + `.navigationBarsPadding()` 的 `ModalBottomSheet`。

---

### 阶段 2：详情页大一统、搜索减负与音频库 / 歌单布局重构

#### 5.6 详情页统一「旗舰作品模板」
- [WorkHeader.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/components/WorkHeader.kt)：`HeroInteractivePill` 统一改为 `CircleShape` 全胶囊，收紧竖向行距；移除不可点击 `MutedFactLabel` 的 `48.dp` 最小高度，消灭文本空洞。
- [Bars.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/components/Bars.kt)：`ImmersiveTopBar` 增加 `fadeTitleWithContainer: Boolean = false` 可选参数（渐显页头实际标题，不改变 `heroTopBarAlpha` 数值曲线，保障 `ImmersiveHeroLayoutTest` 通过）。
- [OnlineWorkScreen.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/asmr/OnlineWorkScreen.kt)：
  - 移除底部遮挡列表的 `ExtendedFloatingActionButton`，在 `WorkHeader` 下方插入 Hero 操作栏：`AppPrimaryButton`（加入音频库 / 在音频库打开，`weight(1f)`）+ `AppOutlinedIconButton(OpenInBrowser)`（移除单选项顶栏 `MoreVert` 菜单）；
  - 简介折叠按钮改为带 `ExpandMore/ExpandLess` 的 `AppTextButton`；图库展开按钮改为带图片数提示的 `AppTonalButton` 并给缩略图加圆角占位底；试听行增加圆形 `PlayArrow` 徽章底；JA 单轨下载改 `AppTonalIconButton(Download)`；JA 刷新/重试改 `AppOutlinedButton` / `AppTonalButton`；语言/汉化组芯片改 `AppFilterChip`；所有 `Online*Row` 设 `containerColor = Color.Transparent`。
- [LibraryWorkScreen.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/library/LibraryWorkScreen.kt) & [LibraryShared.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/library/LibraryShared.kt)：
  - Hero 操作栏改为 `AppPrimaryButton("下载整部作品")` + `AppOutlinedButton("刷新 JA" / "关联本地目录")`；
  - 将「显示字幕文件」`AppFilterChip` 移出 `SectionHeader` 尾部，放在分区标题下方紧凑筛选行；
  - 在 `LibraryShared.kt:140-159` 区分两个破坏性多选图标：删除下载副本用 `Icons.Outlined.DeleteSweep`，从音频库移除用 `Icons.Default.DeleteForever`。
- [BiliVideoScreen.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/bilibili/BiliVideoScreen.kt)：Hero 操作栏升级为 `AppPrimaryButton("播放全部")` + `AppTonalButton("下载全部音轨")`；全选按钮升级为紧凑 `AppOutlinedButton`。
- [BiliCollectionScreen.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/bilibili/BiliCollectionScreen.kt)、[AppRoutes.kt](../../app/src/main/java/com/nanahoshi/audioplayer/AppRoutes.kt)、[AppNavHost.kt](../../app/src/main/java/com/nanahoshi/audioplayer/AppNavHost.kt)：
  - 将 `Routes.BiliCollection` 扩展为支持可选 `playlistId`（或保留 `PlaylistDetailScreen` 兼容同时从 `PlaylistListScreen` 直跳 `Routes.BiliCollection`），并把 `Routes.BiliCollection` 加入 `isEdgeToEdgeTopRoute`（同步更新 `ImmersiveHeroLayoutTest`）；
  - `BiliCollectionScreen` 接入 `ImmersiveWorkScaffold` + `HeroCoverBackdrop`；保持 `CollectionPlaybackActions` 与 `CollectionSortSelector` 签名与文案不变；收藏按钮改为有态 `AppFilterChip` + `AppOutlinedButton("刷新目录")`；视频行 1 项 `⋮` 菜单升级为直达 `AppTonalIconButton(LibraryAdd)`；内联报错文本改用紧凑错误卡片或 `ErrorState`。

#### 5.7 搜索栏统一与在线搜索 / 已购页减负
- [SearchField.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/components/SearchField.kt)：统一为填充全胶囊形态（`CircleShape`，`surfaceContainerHigh`），支持 `showSubmitButton`（用于 B 站 / YouTube 搜索提交）。
- [OnlineSearchScreen.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/asmr/OnlineSearchScreen.kt)：
  - 筛选行统一全胶囊高度与间距，把「排序」胶囊置于高频前位；
  - `SearchComposer` 通过 `OnlineSearchSource.WORKS.topBarOwnerKey(entryId)` 接入 `TopBarOverride`（杜绝双顶栏），条件添加行改 `FlowRow` 胶囊 `AssistChip`，点击输入卡片空白处自动聚焦 `BasicTextField`。
- [BiliBrowser.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/bilibili/BiliBrowser.kt) & [YouTubeScreens.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/youtube/YouTubeScreens.kt)（`YouTubeBrowser`）：
  - 均接入 `CollapsingTop`：B 站按 4 套状态（`videoState`、`userState`、`uploadState`、`collectionState`）动态切换 `canCollapse` / `isEmpty` / `resetKey`；
  - 「查找」从计数行收进搜索框尾部；修复 B 站 UP 主主页进入多选时保留普通头部导致双顶栏的缺陷；
  - 视频行接入 `SelectableLeading` + 选中态 `secondaryContainer` + `FlowRow` 徽章；单选项 `⋮` 菜单升级为直达 `AppTonalIconButton(LibraryAdd)`（YouTube 已入库展示 `Check` 已入库标记）；保持 `BiliSearchFilters` 签名与文案兼容 `BiliSearchFiltersAndroidTest`。
- [PurchasesScreen.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/asmr/PurchasesScreen.kt)：接入 `CollapsingTop`，显示过滤结果总数，后台同步失败时在列表顶部显示紧凑错误提示条而非大占屏 `ErrorState`。

#### 5.8 音频库、收藏夹、歌单与文件预览打磨
- [LibraryScreen.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/library/LibraryScreen.kt) & [LibraryRows.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/library/LibraryRows.kt)：
  - 排序键不再随进入子目录跳入 `SearchField` 内部，固定位于搜索栏外右侧一致位置；
  - 导入 `ExtendedFloatingActionButton` 补齐折叠态图标 `contentDescription`，点击改为弹出带图标与说明的 `ModalBottomSheet`（导入音频文件 / 导入文件夹 / 去在线发现）；
  - 所有行尾 `IconButton + DropdownMenu` 统一包 `Box`；普通文件夹/单曲/附件行增设协调的水平外边距与圆角选中底，消除与 `WorkCard` 的密度突兀（保护 `BiliVideoRowAndroidTest`）。
- [FavoriteScreen.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/library/FavoriteScreen.kt)：顶栏加全选/取消全选按钮；行点击改为 `Modifier.toggleable` + `Checkbox(onCheckedChange = null)`；吸底 `AppPrimaryButton` 显示实时数量「加入音频库 (N)」并加 `.navigationBarsPadding()`。
- [PlaylistScreens.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/playlist/PlaylistScreens.kt)：
  - `collectionSources` 改为 `collectAsStateWithLifecycle(null)`，仅确认非收藏合集的用户自建歌单行显示 `⋮` 菜单（重命名/删除）；`ExtendedFAB` 随滚动展开/收起；
  - 详情页移除空标题 `AppTopBar("")` 将歌单名直接放进顶栏，操作组改 `AppPrimaryButton("播放")` + `AppTonalButton("加入队列")`；曲目行移除补充「已从歌单移除 · 撤销」Snackbar 或确认保护。
- [FilePreviewScreen.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/library/FilePreviewScreen.kt)：使用 `EmptyState` 与居中的 `AppPrimaryButton` 替代原始左对齐纯文本提示。

---

### 阶段 3：播放页旗舰体验升级、MiniPlayer 手势与 4-Tab 全局导航壳重构

#### 5.9 `NowPlayingScreen` 旗舰级重构
- 修改文件：[NowPlayingScreen.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/player/NowPlayingScreen.kt)、[PlayerControls.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/player/PlayerControls.kt)、[SubtitleReader.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/player/SubtitleReader.kt)、[PlayerDialogs.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/player/PlayerDialogs.kt)、[AppRoutes.kt](../../app/src/main/java/com/nanahoshi/audioplayer/AppRoutes.kt)。
- **全透明氛围背景与顶栏**：
  - 将 `Routes.NowPlaying` 加入 `isEdgeToEdgeTopRoute`；顶栏设 `containerColor = Color.Transparent` + `.statusBarsPadding()`；
  - 背景基于 `MaterialTheme.colorScheme.primaryContainer` 与 `tertiaryContainer` 绘制双层径向氛围光晕（完全遵循 [ui-and-library.md](../ui-and-library.md) 的封面取色触发限制）。
- **同屏「封面 ↔ 沉浸字幕流」无缝切换**：
  - 下半区播控坞（`SeekBar` + 5 键播放控制 + 固定单行工具坞 + `.navigationBarsPadding()`）始终固定可点；上半区 `Modifier.weight(1f)` 通过 `AnimatedContent` 切换封面舞台与嵌入态字幕流（`BackHandler(enabled = showSubtitles)` 返回封面态）；
  - **封面态**：大封面（保留 `"player-cover"` 共享元素且外边距位于 `sharedElement` 外）+ 标题/作者 + 单行上下文胶囊条（含 `PlayerCollectionAction` 保留 `"合集：..."` 文案兼容 `PlayerCollectionActionAndroidTest` + 当前章节胶囊）+ 居中字幕实时预览或统一全胶囊字幕生成操作组；
  - **字幕态**：`SubtitleReader` 新增 `embedded: Boolean = false`（默认 `false` 保持 `SubtitleTranslationActionAndroidTest` 100% 兼容）；嵌入态顶部呈现紧凑播放标题条（44dp 小封面 + 标题 + 完整的翻译/润色/中止胶囊与 `MoreVert` 菜单 + 收起按钮），下方中/日切换 `SegmentedTabBar` + 上下羽化渐隐的滚动字幕流 + 底部悬浮 `AppTonalButton("回到当前")`。
- **Expressive 播放键 + 固定单行工具坞**：
  - `PlayButton` 随播放态在圆角矩形（`24.dp`）与正圆（`CircleShape`）间平滑形变（遵守 `LocalReduceMotion`），并附 `pressScale` 与触觉反馈；`maxWidth < 340.dp` 时紧凑缩放外边距保 `>= 48.dp` 触控区；
  - 底部用固定单行 `Row` 取代原多行抖动的 `FlowRow`：`[定时睡眠(倒计时激活胶囊)]` `[字幕模式/选字幕]` `[章节(有章节时)]` `[播放队列]`；
  - `SleepTimerDialog` 在定时生效时展示当前剩余时长与显式破坏性胶囊按钮「取消定时」（调用 `viewModel.client.cancelSleepTimer()`）。

#### 5.10 `MiniPlayer` 质感与手势升级
- 修改 [MiniPlayer.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/player/MiniPlayer.kt)：
  - 悬浮条升级为 `RoundedCornerShape(20.dp)` + `surfaceContainerHigh` 叠加极淡 `primaryContainer` 氛围染色，播放键改为 `AppTonalIconButton`，进度条内嵌圆角裁底；
  - 新增水平轻扫切歌（`previous` / `next`，带轻微跟手偏移与弹簧回弹）及上滑打开播放页手势（尊重 `LocalReduceMotion`，保持外边距在 `.pressScale()` 与 `sharedElement` 外部）。

#### 5.11 全局 5 Tab → 4 Tab 导航壳重构与文档同步
- 修改 [AppRoutes.kt](../../app/src/main/java/com/nanahoshi/audioplayer/AppRoutes.kt)、[MainShell.kt](../../app/src/main/java/com/nanahoshi/audioplayer/MainShell.kt)、[AppNavHost.kt](../../app/src/main/java/com/nanahoshi/audioplayer/AppNavHost.kt)、[MineScreen.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/asmr/MineScreen.kt)、[SettingsScreen.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/settings/SettingsScreen.kt)：
  - 底栏精简为 4 Tab：`Library`、`Playlists`、`Online`、`Mine`，图标全部采用 `Icons.Outlined.*`（未选中）↔ `Icons.Filled.*`（选中）双态切换；
  - 从 `TabGraphs.all`、`isTab`、`showBottomDock`、`returnsToLibraryOnBack` 移除 `TabGraphs.Settings` / `Routes.Settings`；`SettingsScreen` 增加 `AppTopBar(onBack = onBack)` 成为独立二级页；
  - 在 `MainShell.kt` 以 `key("nav-4tab")` 包装 `rememberNavController()`，隔离旧版残留 `tab/settings` 状态；
  - 「我的」页面通过 `TopBarOverride` 在顶栏右侧增加「设置」齿轮图标按钮（直达 `Routes.Settings`），并在页面底部增加「应用与设置」分组卡片（快捷跳转全部设置 / 外观与主题 / 已下载文件管理）；
  - 同步更新 [DESIGN.md](../../../DESIGN.md)、[ui-and-library.md](../ui-and-library.md)、[README.md](../../README.md) 以及 [AppNavigationTest.kt](../../app/src/test/java/com/nanahoshi/audioplayer/AppNavigationTest.kt)、[ImmersiveHeroLayoutTest.kt](../../app/src/test/java/com/nanahoshi/audioplayer/ui/components/ImmersiveHeroLayoutTest.kt)。

---

## 6. 验证策略、测试保护矩阵与文档同步清单

### 6.1 高频验证命令（每阶段必跑）

```sh
cd Android
export GRADLE_USER_HOME="$HOME/.gradle"
./gradlew :app:compileDebugKotlin --no-configuration-cache
./gradlew :app:lintDebug --no-configuration-cache
./gradlew :app:testDebugUnitTest --no-configuration-cache
# 阶段 3 最终交付前全量打 Debug 包验证：
./gradlew :app:assembleDebug --no-configuration-cache
```

> [!CAUTION]
> 仅当以上命令在本阶段最终代码落盘后全部执行并通过，才可声明对应阶段验证完成；模拟器/真机安装与交互测试须另行取得用户明确授权后再执行。

### 6.2 现有单测与仪器测试契约保护矩阵

| 测试类 | 所在阶段 | 保护的核心契约与注意事项 |
| --- | --- | --- |
| `DeleteAudioDialogSpecTest` / `LocalRemovalDialogAndroidTest` | 阶段 1 | 三按钮文案（「保留字幕」「全部删除」「删除副本并取消关联」「取消」）与 `onConfirm(false/true)` 布尔返回值完整保留 |
| `BiliImportDialogAndroidTest` / `BiliImportRequestsTest` | 阶段 1 | 「按此方式导入」「确认更改并继续」「分开导入」「统一导入」「已选」文案与禁用态逻辑不变 |
| `ClipboardImportTest` / `ClipboardImportAndroidTest` | 阶段 1 | 仅对有详情页的作品来源暴露「查看详情」，单 P B 站/YouTube 已入库不误跳 `Routes.onlineWork` |
| `AboutAndroidTest` | 阶段 1 | 关于页按钮可滚动定位、检查态禁用防连点与 release 页面跳转行为不变 |
| `BiliSearchFiltersAndroidTest` | 阶段 2 | 保留 `BiliSearchFilters` 签名与排序/时长触发文本（「综合排序」「全部时长」） |
| `BiliCollectionUiAndroidTest` | 阶段 2 | 保留 `CollectionPlaybackActions` 与 `CollectionSortSelector` 签名和标签；重复选择「随机」仍触发回调；`OnlinePlaylistSummary` 只读无编辑入口 |
| `BiliVideoRowAndroidTest` / `WorkBrowserAndroidTest` | 阶段 2 | 分组视频行徽章在大字号下不裁切；`WorkFileBrowser` 与 `LibraryBreadcrumb` 滚回/保存状态不变 |
| `CollapsingTopTest` / `TopBarOverrideControllerTest` | 阶段 2 | `CollapsingTop` 折叠条件与 `TopBarOverride` 所有权隔离不回归 |
| `ImmersiveHeroLayoutTest` | 阶段 2 & 3 | `heroTopBarAlpha` 数值曲线不变；阶段 2 纳入 `Routes.BiliCollection`，阶段 3 纳入 `Routes.NowPlaying` 后同步更新断言 |
| `PlayerCollectionActionAndroidTest` | 阶段 3 | 保留 `PlayerCollectionAction` `"合集：..."` 文案与 `280dp / 1.8x` 字体缩放可点击性 |
| `SubtitleTranslationActionAndroidTest` | 阶段 3 | `SubtitleReader` 默认 `embedded = false` 保留全部翻译/润色/中文/日文/中止测试节点；嵌入态新增补充单测/仪器测 |
| `AppNavigationTest` | 阶段 3 | 同步更新为 4 Tab 图断言（移除 `TabGraphs.Settings`、`Routes.Settings` 从 `isTab`/`showBottomDock`/`returnsToLibraryOnBack` 迁至独立页清单） |

### 6.3 文档同步清单（随阶段 1 与阶段 3 更新）

- [DESIGN.md](../../../DESIGN.md)：补全默认色板 `surfaceContainer*` 与 `outline*` Token 说明；新增「5 级全胶囊按钮与筛选控件规范」；更新播放页工具坞与 MiniPlayer 视觉描述。
- [Android/docs/ui-and-library.md](../ui-and-library.md)：更新第 1 节导航栏描述（4 Tab + 设置二级页、播放页同屏封面/字幕模式切换等）。
- [Android/README.md](../../README.md)：同步界面结构与功能入口说明。
