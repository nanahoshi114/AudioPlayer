# 界面、音频库、本地识别与剪贴板约束

## 1. 导航、播放列表与通用交互

- G1 接口：`showBottomNavBar` 与 `showMiniPlayer` 分开判断；后者另含已下载文件、下载、字幕任务、收藏、已购与 YouTube 列表。`MainShell` 直接分别调用 `showBottomNavBar` 与 `showMiniPlayer` 控制底栏和独立迷你播放条（`AppRoutes.showBottomDock` 仅作兼容别名）。`LibraryRepository.workReturnTarget` 仅从库中解析作品、视频或目录，不可定位时返回 null。

- 试听期间不编辑正式队列。普通编辑等待数据库时若暂停或切歌，以最新播放位置和播放意图为准。撤销替换会恢复插播曲目的单曲循环临时抑制状态。
- 继续收听区分普通文件夹、作品和 B 站分 P 视频；选中曲目无法读取时保留当前队列。B 站合集点击保留当前可见顺序，按视频编号和分 P 标识定位。

- 文件夹、作品、多 P 与播放列表从选中的那一次出现开始播放，按显示来源过滤并重算索引；根目录单曲和跨目录搜索命中插入下一首。DLsite 试听不带已购文件键。
- 开启进度记录时，音频库按最后播放时间提供最多三部未听完且能定位到库内曲目的作品；作品页按当前来源定位上次目录和曲目。此功能不读取最近播放历史。

- 底栏精简为四个主 Tab：音频库（`library`）、列表（`playlists`，顶栏标题「收藏与列表」）、在线搜索（`online`）、我的（`mine`），采用 Filled / Outlined 双态图标。设置页（`settings`）独立为二级页面，从「我的」主顶栏右上角设置图标或页面底部「应用与设置」卡片进入（底部卡片另提供「主题与颜色」与「已下载文件」直达入口）。音频库作品页（`library/work/{folderId}`）、在线作品详情（`online/work/{sourceId}`）、自建播放列表详情（`playlist/{id}`）、B 站分 P 页（`library/bilibili/{folderId}`）、在线 B 站合集／系列详情（`bilibili/collection?ref={ref}`）及已收藏 B 站合集／系列详情（`bilibili/collection/saved/{playlistId}`）保留底栏及播放条、隐藏主顶栏；其余独立功能页（含设置及其子页）隐藏主顶栏和底栏。
- 上述作品／视频／合集详情页与播放页（`now`）均启用顶部 `edge-to-edge`（`isEdgeToEdgeTopRoute`）：其中详情页由 `ImmersiveWorkScaffold` + `ImmersiveTopBar` 随滚动渐显顶栏标题与底色，播放页则使用双径向光晕与透明顶栏／嵌入式 `SubtitleReader` 顶栏。
- 未入库内容使用 `PlayerClient.playQueueItem`；仅对 `track.id > 0` 的已入库曲目使用 `playTrack` 追加逻辑。
- 播放列表含自建列表及本地收藏的 B 站合集／系列（首次读取来源后开放点击，分别进入 `playlist/{id}` 与 `bilibili/collection/saved/{playlistId}`）：
  - 在线列表成员独立于曲目，禁止本地改名、拖动改序和增删单项，仓储层也会拦截通过自建列表入口删除收藏合集；支持正序、倒序、随机本地浏览与操作排序（不改远端目录缓存或当前队列，多 P 内部保持 P 序号）；多选时隐藏顶部整合集播放及追加按钮。
  - 刷新全部分页成功后事务替换目录；条数与总数不一致或分页空转时自动重读一次，仍不一致展示已读并标注可能不完整，不覆盖已保存完整目录；取消收藏不删曲目、下载或当前队列。
- 自建播放列表卡片按曲目顺序选取最多 3 个不同作品封面（库内作品按作品根目录、B 站与 YouTube 按视频编号、无归属按曲目编号去重；封面地址与图片内容不参与去重）。
- 播放页（`NowPlayingScreen`）采用边缘到边缘双径向环境光晕与透明顶栏；点击字幕区或底栏字幕按钮通过 `AnimatedContent` 在封面舞台与嵌入式 `SubtitleReader` 之间原地切换，短屏和横屏也固定显示底部进度条、响应式 5 键播控栏与单行 `PlayerDockAction` 动作栏。主舞台高度不足 `160.dp` 时将字幕语言切换收进字幕菜单；`SleepTimerDialog` 在定时生效时展示剩余倒计时并提供直接取消按钮。
- 迷你播放条（`MiniPlayer`）支持左右滑动切歌（阈值 `72.dp`）与上滑打开播放页（阈值 `48.dp`），迷你播放条支持屏幕阅读器激活打开播放页。横向跟手位移、弹簧回弹与播放页的封面共享过渡遵循 `LocalReduceMotion`。
- 队列弹层设置 `sheetGesturesEnabled = false`，隐藏默认把手，仅通过关闭按钮、遮罩或返回键关闭；保留列表滚动及拖动排序。
- 主题与系统栏图标以应用实际主题状态为准，判断深浅使用 `LocalDarkTheme`；封面取色仅在选择该模式后执行，失败保留已有颜色。
- 作品与搜索卡片（`WorkCard`）使用 `LazyRow` 横向展示标签，`LabelBadge` 保持单行；音频库、B 站及 YouTube 搜索使用全胶囊填充 `SearchField`（在线页附提交按钮）与 `CollapsingTop` 折叠筛选栏（`AppFilterChip` / `DropdownFilterButton`），视觉与组件规范以根目录 [`DESIGN.md`](../../DESIGN.md) 为最高准则。

## 2. 音频库与作品页

- 作品页路由 `library/work/{folderId}` 使用独立 `LibraryViewModel`，不复用音频库列表实例；与在线详情共用 `WorkFileBrowser` 两层布局（在线详情保留图库、试听及缩放大图）。
- `WorkPageScrollConnection` 协调两层滚动：向下先滚外层到底后再滚文件列表，向上先滚文件列表到顶后再滚外层；文件标题、来源切换和路径栏位于文件 `LazyColumn` 外，进子文件夹仅重置内层位置。
- 作品页列表、队列及多选顺序固定为 `LibrarySort.NAME`；路径栏以「根目录」起点可跳祖先并自动露出当前目录；返回逐层上移到作品根退出；目标目录与来源列表就绪后恢复内层滚动，预览返回和旋转保留目录、来源及位置。
- 在线详情在 DLsite 未返回简介时可展示入库时保存的简介。浏览已入库的 asmr.one 子目录时，迟到的 DLsite 响应会保留当前目录。
- 作品页「文件」分区「显示字幕文件」开关默认隐藏（关闭时同步从多选移除隐藏字幕）；选中不含可用音频的附件/字幕或纯附件目录时，顶栏隐藏播放、入队、下载与歌单操作，仅保留删除副本或取消关联（及普通目录下移除）操作；顶栏菜单支持按名称/顺序跨目录或外部文件夹批量关联字幕，曲目与字幕支持互相手动关联。
- 多套文件以 `workFileSource`（DLsite Play / asmr.one / Japanese ASMR）为准，「在线作品」筛选覆盖三者共用 RJ 作品根；已有 Play 直接允许切换，否则后台确认购买状态不阻塞开页；来源判定使用 `resolveLibraryFileSource(..., jaFileIds)` 避免 JA 附件误归 `asmr.one`。
- 下载来源选择使用已有购买及收录信息：多来源先选来源（Japanese ASMR 多篇先选篇再选去重入口）；无需选择时作品页用当前来源、作品页外优先 DLsite；选定 DLsite 后直接下载完整原始包并解压，不以 Play 或单曲副本代替。
- asmr.one 下载同目录同名前缀仅扩展名不同的音频时用 `findFormatConflicts` 确认格式组合；DLsite 完整原始包不做格式筛选，保留全部原始文件；普通文件夹维持整目录播放和下载行为。
- 作品内部的曲目、文件及子文件夹禁止单独从音频库移除（所有入口共用归属判断，仓储事务再次校验）；整部作品或包含整部作品的普通父目录仍可移除，批量操作含未被整作品覆盖受限条目时整体拒绝；删除下载副本、播放列表与队列移除不受此限制；多选包含作品时，删除与移除仍遵循上述边界。F18 的播放、下载与加入歌单按 `selectionPlan()` 展开后可用的曲目决定，不再以包含作品为由一律禁用。直接隐藏和继承隐藏均不进入批量结果；旧界面按钮的可见性不代表批量能力。
- 普通文件夹内隐藏来源筛选，显示和递归搜索不受根目录来源限制（范围为当前目录及后代，不返回范围外祖先、不触发在线 RJ 提示，回根恢复筛选）；导入菜单不提供新建文件夹；音频库搜索匹配文件夹名、作品标签、曲目名和文件名（纯数字匹配作品编号），作品内部命中按 `workRootOf` 归并至最近作品根。

## 3. 本地文件识别

- 普通本地文件夹关联为作品时，优先匹配已购买且可访问的 DLsite 文件，失败后匹配 asmr.one，须区分连接失败与内容不匹配；本地目录可少于作品文件但不得多出作品文件树之外内容；关联成功保留曲目编号、本地路径和字幕关联。
- 已入库作品使用 `recognizeLocalTree`，按当前 `workFileSource` 匹配系统选择的目录，仅更新匹配曲目 `localUri`，不新建曲目或删原文件夹；已下载至 App 目录的曲目保留副本，同一本地文件已关联其他曲目时跳过并说明。

## 4. 在线搜索通用与剪贴板导入

- 在线搜索来源顺序为「综合 / 作品 / B 站 / YouTube」（`OnlineSearchSource` 对应 `sourceScope` 为 `all / works / bilibili / youtube`），各自保留输入、结果与滚动位置；提交新查询（含相同条件）、改筛选或排序时重置分页与回顶（作品搜索同时展开折叠栏），追加分页、切来源和详情返回保留位置，旧响应不得覆盖新查询；在线入库统一放入音频库根目录。
- `MainActivity` 每次进入前台仅在 `RESUMED` 且窗口有焦点后读取一次剪贴板；Activity 级 `ClipboardImportViewModel` 保留旋转期间预览和导入状态。
- 剪贴板识别优先级：明确视频链接 > Japanese ASMR 文章链接及标题中编号 > 带 RJ 前缀编号 > 独立 BV 号 > 纯数字候选（连续 6 位或 `01` 开头连续 8 位）。纯数字候选先出底部不显示数字的「查找作品」提示，点击后才开始查询，关闭或超时记为已处理；明确编号与视频链接直接后台查询。
- 仅解析文本和 HTTP(S) URI，禁止打开 `content:` URI、禁止执行 Intent、禁止记录原文、禁止清空用户剪贴板；`clipboard_import` 偏好仅存候选类型、身份与复制时间的 SHA-256 摘要（API 26 以下按类型和身份去重）。
- RJ 号是字符串标识，解析、预览、请求及入库均须保留前导零（如 `RJ01234567`），禁止转整数或去零重建；剪贴板仅对不足六位带前缀简写补零，不截短更长编号，全零无效；接口整数 `id` 与字符串作品编号分别使用、不得混用。
- 剪贴板查询与预览在后台执行，查到后才弹窗，确认导入根目录不自动播放或下载：
  - RJ 查序：音频库 → asmr.one → 确认未收录后查 DLsite 商品及已购记录（已购确认读 Play 文件树，未购仅提供「查看详情页」；主动点「查找作品」无结果给底部提示，自动查询无结果静默；连接失败给对应网络提示）。
  - B 站多 P 进入共用导入选择（分开导入默认全选）；YouTube 预览用 `videoInfo` 官方 oEmbed，不解析媒体或执行脚本；JA 文章核对 RJ、封面与播放器元素后按作品追加。
  - 取消和新候选通过请求代号隔离旧响应，导入中禁止重复确认或替换条目。

## G2

### G3-Fix：2A 播放与字幕接口

- **B04 桌面字幕**：订阅 `PlayerViewModel.desktopSubtitlesEnabled`。调用 `setDesktopSubtitlesEnabled(enabled)`；关闭总是允许，开启时先检查悬浮窗权限，返回 false 表示没有开启，界面应引导授权并在返回后重试。启用、锁定和隐藏解锁提示是三种独立状态。
- **B09 逐句书签**：普通点击使用 `addBookmark()`。长按字幕时保留该行所属内容键、起点与摘录，调用 `addBookmarkAt(expectedContentKey, positionMs, subtitleExcerpt, note)`。不使用点击时的播放进度替代行起点；负值归零。试听、切歌或内容身份改变时不写入。

- 通过 `PlayerViewModel` 订阅 `subtitleDisplayMode`、`subtitleOffsetMs`、`readerFontScale`、`readerLineSpacing`。使用 `setSubtitleDisplayMode` / `cycleSubtitleDisplayMode`、`adjustSubtitleOffset` / `resetSubtitleOffset` 和对应字号、行距 setter。阅读器与选择器共用应用级 180 ms 写入器；调整只移位已有字幕，不重取网络。写前在事务内核对内容、来源和绑定版本。归零时界面为 0，写入回调为 null，来源偏好存 0，覆盖旧偏移。生成字幕不可用时自动字幕只使用自己的来源偏好，缺省为 0。选择器同时观察当前已解析字幕与 Room，来源变化不依赖数据库刷新。提交时重查绑定、内容与实际来源，不重新请求远程字幕。
- 阅读器操作：`deleteOriginalSubtitle`、`deleteTranslatedSubtitle`、`unbindSubtitle`、`regenerateSubtitle`。只删除可管理的生成语言或翻译覆盖，不删除外部原件；重新生成仍走准备与确认。桌面锁定前展示 `desktopLockExplanation`；订阅 `desktopLocked`、`showDesktopUnlockHint`，用 `setDesktopLocked`、`dismissDesktopUnlockHint`、`unlockDesktop`。关闭提示不解锁，应用内解锁入口不得依赖提示是否可见。
- 声道用 `channelMode` / `channelStatus` / `setChannelMode`；循环用 `repeatMode` / `cycleRepeatMode` / `setRepeatMode`，倍速用 `playbackSpeed` / `setPlaybackSpeed`。定时用 `sleepTimerState`、`startSleepMinutes`（分钟）、`startSleepAtTrackEnd`、`startSleepAtChapterEnd`、`cancelSleepTimer`。只有当前 JA 章节边界有效才替换现有定时；试听自然结束不取消分钟计时，过期后恢复队列但不自动播放。
- `addBookmark(note, withSubtitleExcerpt)`、`bookmarksForCurrentItem` 和 `workReturnTarget` 跟随当前队列项；收藏、稍后听在点击时捕获队列项 ID，异步期间切歌丢弃旧操作。脱离曲目关联的 JA 文章按 post ID 回查库内作品。B 站通过 `BiliVideoViewModel.hasSubtitle(track)` 读取分 P 徽标，`bindPartSubtitle(track)` 设置 `bindingTrack`，关闭时调用 `dismissPartSubtitle()`。徽标不主动联网，显式禁用优先，检查手动绑定、生成字幕或本地缓存。库内字幕必须能从本地读出有效字幕行；仅有远程候选标为 REMOTE_UNVERIFIED，不显示为已验证。

### G3-Fix：2B 库与个人资产接口

- 本地识别与作品导入共用 `workImportLock`，事务内复核祖先、完整目录、文件成员与本地 URI。按相同目录和曲目 ID 对照转换前后的索引；隐藏项使用作品根命名空间及含来源的路径，书签与集合使用内容身份。按旧键到目标键的映射分别合并上次收听三元组、默认目录二元组和倍速，不跨 RJ 与 DLsite 复制。仍由其他本地曲目使用的命名空间保留原偏好与作品收藏，不迁走其倍速或无关曲目位置。手动搜索记录也排除剪贴板可识别的编号、链接和敏感内容。

以下为核心能力与 UI 接入契约（Phase 2A 与 Phase 2B Compose UI 已全部接入上线）：

- **2A 播放与字幕 UI**：沿用并接入 `PlayerViewModel.client`、`trialSession`、`subtitlePrepReadiness`、`pendingSubtitlePlan`、`wrongTargetPrompt`，以及 `AppGraph.bookmarks`、`privacyPreferences`、`listeningProgress`。`PlayerClient` 的 `queueUndoEvent`、`sleepTimerState`、`sleepRemainingMs`、`playbackSpeed` 持续独立观察；UI 不自行写队列或模拟试播结束；`MainShell` 通过 `showBottomNavBar` / `showMiniPlayer` 解耦底栏与迷你播放条。
- **B11**：`LibraryViewModel.setDefaultListeningFolder()` 保存当前目录，根目录等价于 `clearDefaultListeningFolder()`。打开作品先选来源再按目录键验证；缺失、歧义、隐藏或不兼容回根。首次正向进入和 `openWorkFolder` 才检查穿透；`upInWork`、`goToWorkAncestor`、来源切换和 Room 刷新不触发穿透。
- **B12**：分组搜索只读本地，`LibraryListing.workHits` 提供预览、总数及展开项。搜索页在协程调用 `openInlineHitFolder(hit)`，按返回的 `InlineHitDestination` 导航。返回 null 表示路径、曲目或来源已失效，不跳转。收到 `Work(workRootId, targetFolderId, source, trackId)` 时导航到 LibraryWork 根路由；目标页沿用 `openWork(folderId)`，该方法内部调用 `consumePendingWorkDestination(folderId)` 一次，复核路径和来源，明确命中优先于默认目录与穿透。不要在界面重复消费。收到 `BiliVideo(folderId, trackId)` 时导航至 BiliVideo 并按曲目定位分 P；`Folder(folderId, trackId)` 用普通目录导航。仅作品目标在跨页面 ViewModel 之间暂存。内联插播 `playInlineHit` 不放行隐藏曲目。
- **B13 / F18**：通过 `LibraryViewModel.selectionPlan()` 获取展开、按来源过滤、去重并排除隐藏项的 `tracks`。每个涉及的作品根独立读取隐藏快照。按 `includeAudioActions` 决定音频操作，不看 `selectsWork`。批量插播、追加、下载和加入歌单共用该计划，下载使用 `downloadable` 子集。总跳过数 `skipped` 已包含 `hiddenSkipped`，后者按曲目 ID 去重，不能重复加算。空结果不创建歌单。使用 `downloadSelection`、`addSelectionToPlaylist`、`createPlaylistAndAdd(name)`；无自建列表时也可打开选择器。
- **B14–B15**：`PlaylistViewModel.systemTabs` 合并 favorites、watchLater、recentPlayback、bookmarks；`play(row)` 按行类型分派，`open(row)` / `openWork(workKey)` 仅返回可定位的库内目标。`editablePlaylists` 与 `collectionSources` 分区，旧 `playlists` 保持兼容。`PlayerViewModel.toggleFavorite(kind)`、`toggleWatchLater(kind)` 默认 TRACK，可传 WORK。有库内作品根时按名称深度优先遍历子目录后再排当前目录曲目，同名按 ID 决定顺序，JA 拆分按章节，B 站按页码和 ID。作品收藏、稍后听和作品历史用 `ReplaceContext`，先过滤隐藏或不可播项，再定位可续听曲目；提示失效回到首个可播项，不沿用失效时间。已有根但全隐藏或不可播时报告不可用，不能退回单曲绕过隐藏。无作品根的在线历史按内容身份查找入库、离线或远程单曲；脱离库的作品收藏须有可恢复的单曲身份，否则报告不可用。单曲用 `PlaySingleNext`，书签或可续听的离散历史用 `PlayAtPosition`。异步探测票据不拥有试听会话；失败、取消或不可用不影响自然结束按原令牌恢复。
- **B16**：独立 `MineAssetsViewModel.assets` 初始为 null，回到页面可调用 `refresh()`。已购数量 null 表示未取得本机快照，不是零。健康状态仅基于本机会话与已知认证/续期失败，不主动联网验证；YouTube 列表数为包含对应曲目的自建歌单数。修复入口指向后续账号设置页。
- **B17**：`PurchasesViewModel.local` 的 `rows` 叠加原搜索、排序和 `filter`；`toggle(workno)` 修改 `selected`，`execute(ADD/CACHE)` 按全部选中项串行处理音声作品。离线标记表示完整有效原包或至少一条仍可读的 DLsite 分曲下载，不保证分曲已下载齐全。CACHE 未入库时先加入，再提交原包任务。订阅 `batchProgress`（总数、完成、失败、跳过）和 `batchRunning`。每次账号相关调用前重查会话代次，包括入库后提交原包前。
- **B18**：`FavoriteViewModel.videoStats` 按 BVID 提供 `importedParts`；`unknownTotal` 时不显示百分比。显式请求 `trialParts(bvid)` 后调用 `playPartTrial(part)`，不自动入库。
- **B19**：`LibraryViewModel.setEntryHidden(kind, id, hidden)`、`hiddenWorkEntries`、`showHiddenEntries`、`toggleHiddenEntries()`。按 `directlyHiddenFolderIds` / `inheritedHiddenFolderIds`、`directlyHiddenTrackIds` / `inheritedHiddenTrackIds` 区分直接与继承隐藏。仅直接项可撤销；继承项用 `hiddenAncestor(kind, id)` 定位最近的直接隐藏父目录。显示隐藏只改变浏览；仅开启显示后经 play / playInWork 明确点播才放行该曲，批量操作无例外，连播继续跳过其他隐藏项。隐藏不改变文件、字幕或曲目 ID。

## Phase 2C

Phase 2C（`B20–B26`）Core 与 Compose UI 已全部接入上线，全部接口均在 app 模块内使用。

### B20–B21：离线中心与下载计划

- 根包 `OfflineHubTab { TASKS, STORED, CACHE }`；`Routes.offlineHub(tab: OfflineHubTab, subtitles: Boolean = false): String`，反向 `offlineHubEntry(route: String?): OfflineHubEntry?` 返回 `tab`、`initialSubtitles: Boolean`。Downloads / SubtitleTasks 分别为 TASKS 的下载 / 字幕，Stored / CacheSettings 分别为 STORED / CACHE。AppNavHost 四个旧地址共用分派，后续替换分派内的页面即可。通知动作不改。缓存页仅调用 CacheViewModel.clear()，不从离线中心遍历目录。
- `LibraryViewModel.cacheFolder(folderId: Long)` 继续观察 `cachePrompt` 并用 `answerCache(answer: Any?)`、`cancelCacheWait(prompt: CachePrompt.JapaneseWaiting)` 应答。不要绕过 JA 多篇、验证、校验、长度重下、覆盖及回退确认或 DLsite 原包计划。单轨与多选用 `downloadTrack(track: TrackEntity)` / `downloadSelection()`，与稍后听共用 `enqueueLibraryDownloads` 的 DLsite 模式选择。
- 下载副本、外部关联、音频库记录动作分别使用 library_action_delete_downloads、library_action_unlink、library_remove_from_library。混合目标取 LocalRemovalPlan.labelRes，保留字幕选项；任务记录删除不属于三者。

### B22：LibraryViewModel

- `offlineOnly`、`withSubtitlesOnly` 均为 `MutableStateFlow<Boolean>`，默认 false；`toggleOfflineOnly()`、`setOfflineOnly(enabled: Boolean)`、`toggleWithSubtitlesOnly()`、`setWithSubtitlesOnly(enabled: Boolean)`、`clearExtraFilters()`。两个条件取交集，直接共享 AppGraph.libraryOfflineOnly / libraryWithSubtitlesOnly，独立作品页自动继承。目录字幕有本地 URI 时须验证副本，不能回退到远端地址；没有本地 URI 时须有非空远端地址。B 站分 P 播放、插播与追加同样复检离线副本，明确点中的分 P 不可用时不改播其他分 P。
- 使用 listing / workListing 的 entries 展示；点播传 `listing.playbackCandidates ?: visibleTracks`，保留离线过滤前的候选用于 IO 复检和计数。隐藏项与来源先排除；点中项不可用不替选，不提交空队列。插播追加复用现有入口。

### B23：Activity 级 ClipboardImportViewModel

- `handleSharedText(raw: String)` 已由 MainActivity 冷热启动调用。手动输入用 `submitManualInput(raw: String)`，勿创建页面级 VM。两者都不写剪贴板去重摘要。
- 观察 `controller.state: ClipboardImportState?`；busy 时禁按。加入库看 canImport，立即播放看 preview.canPlayDirectly，稍后听下载要求非 detailsOnly；分别调用无参 `confirm()`、`playNow()`、`watchLaterAndDownload()`。保留原有多 P 选择、网页验证和仅详情分支。已入库走 playTrack → QueueEdit.PlaySaved；远程走 PlaySingleNext。导入忙碌时新分享或手工输入仅提示重试，不留原文。稍后听按曲目幂等加入，多 P 仅按本次所选 (bvid, cid) 回查，取消下载模式不撤销入库和集合。

### B24：OnlineSearchViewModel

- `searchHistory: StateFlow<List<SearchHistoryEntity>>`、`searchHistoryEnabled: StateFlow<Boolean>`；`selectSearchSource(source: OnlineSearchSource)` 已与当前来源同步。`sourceScope` 依次为 `all / works / bilibili / youtube`。隐私设置用 `graph.privacyPreferences.setSearchHistoryEnabled(enabled)`。
- `recordExplicitSearch(source: OnlineSearchSource, query: String)` 已接三处提交回调，不要在 applyQuery、PendingOnlineSearch、筛选、分页或切换来源时补写。`clearSearchHistory()` 清全部来源；`resetAsmrBlockingFilters()` 恢复 MANIAX / null / false，保留其他条件并刷新一次。applyQuery 按类型和 genreId（缺省时用去首尾空白的名称）去重，保留首项并同步草稿。

### B25：作品页 LibraryViewModel

- `prepareBatchWhisper(selection: Boolean)`：true 仅取当前目录显式选中的音轨和选中文件夹的直接音轨，不递归；false 仅取当前目录直接音轨。切目录、切来源或改变选择会取消在途预检并清除未确认快照。限当前作品和来源，排除隐藏、明确禁用和已有活跃任务，不跨版本。只读检查复用 `SubtitleReadinessInspector.inspectReadiness(row: QueuedTrack): SubtitlePrepReadiness`，最多 4 路。
- 观察 `batchSubtitlePrep: StateFlow<BatchSubtitlePrepSummary?>`。total 是输入数；ready 是音频就绪数，needsDownload 包含 needsLibrarySave；unavailable 含跳过、去重和阻塞。needsLocalNetworkPermission、needsCloudAuthorization、dlsiteModeRequired 是交叠计数，不相加。另有 partialSupported、engineId、titles。权限或模型设置返回后重新预检；未授权不提交对应条目。
- `confirmBatchWhisper(shown: BatchSubtitlePrepSummary, downloadConfirmed: Boolean = false, cloudUploadConfirmed: Boolean = false, dlsiteMode: DlsiteDownloadMode? = null)` 必须传展示的原对象，单次有效。不要自动勾选云端授权。仅处理已有库内轨，失去入库身份时跳过。逐条重查后串行交给 WhisperCenter，不强制重生成，不自动翻译。`dismissBatchWhisper()` 使未确认预检失效。

### B26：ui.settings

`whisperSetupPath(model: String): WhisperSetupPath`：SenseVoice / Parakeet → ON_DEVICE，Qwen3-ASR → SELF_HOSTED_LAN，其余 → CLOUD。仅用于设置分组，不能替代真实端点判定、局域网权限和云端上传确认。

## Phase 3A

Phase 3A（`C01 / C02 / C03 / C05 / C11`）核心与 Compose UI 已全部接入：

- C01：`abLoopState` 以队列发生项为单位，依次标记 A、B、清除。片段至少 500 ms；50 ms 主线程轮询，跳回后冷却 200 ms。主动切换媒体清除，自动跨曲时尝试跳回原发生项；快速重复到达曲末或起点失效时清除循环。书签、检索和睡前回溯跳至区间外时清除循环，暂停只停轮询。循环消耗的 ENDED 不写完成进度。不是采样级循环。界面通过 `PlayerQuickBar` 快捷按钮、`SeekBar` 轨道起止标记与紧凑状态条（未设 A 零额外高度）及 `AudioTuningSheet` 分区控制。
- C05：正式播放启动有效定时时保存起点，只有自然到期才提示。试听不覆盖起点。独立偏好排除备份与设备迁移；含定位信息的键仅保存摘要，恢复时从队列或库匹配，无法反推原路径。恢复或关闭提示后仍保留起点。界面在 `SleepNoticeBanner` 与 `SleepTimerDialog` 内均提供一键回溯入口。
- C02：播放器与库的 `searchLibrarySubtitles` 是挂起函数，由通用 `SubtitleSearchSheet` 负责 300 ms 防抖、取消与范围切换（当前作品 / 全部本地字幕）。只读本地文件、授权 URI、生成字幕和离线副本，不调用在线回退；手动绑定不可读时不回退到其他字幕。检索按作品过滤隐藏曲目，跳转前重新检查；被后续选择取代的请求不提示不可用。每轨最多 5 条、总计 80 条。结果已应用偏移，勿再次叠加。高亮区间为 UTF-16 闭区间。`SubtitleReader` 内同步提供曲内内联搜索与「搜全库」入口，`LibraryWorkScreen` 顶栏菜单提供「搜索字幕」。
- C03：片段摘录按时间与显示语言排列，最多 600 个 UTF-16 单元。无有效结束时间的片段以曲长为终点，曲长未知或不晚于起点时保存为时间点。`SubtitleReader` 长按字幕行支持单句收藏、A-B 循环与多句片段选择。`BookmarksSheet` 与 `PlaylistScreens` 书签区兼容区间徽章、备注编辑（`BookmarkEditDialog`）、区间书签 A-B 循环与纯文本导出（`BookmarkExportDialog`，仅复制或系统分享脱敏文本，疑含地址、路径、凭证的整行会被过滤）。书签跳转仍定位起点，不自动开启 A–B。
- C11：下滑判定使用正向像素和像素/秒；距离达标或满足最小拖动距离且向下速度达标即可关闭。阻尼只用于视觉位移，阈值由界面提供。手势仅挂载于 `NowPlayingScreen` 封面视图分支，不挂载到 `SubtitleReader`，任一弹层/弹窗打开时禁用，并遵循 `LocalReduceMotion`。

## Phase 3B

Phase 3B（`C04 / C06 / C07 / C08`）核心与 Compose UI 已全部接入（沿用 Room v27，零数据库迁移）：

- **C04 响度增强 & C06 暂停回退**：通过 `PlayerViewModel.playbackTuning` / `SettingsViewModel.playbackTuning` 读写 `PlaybackTuningPreferences`（`loudnessBoostEnabled` 默认关、`loudnessBoostLevelMb` 范围 `0..1200` mB 即 `0..+12 dB`；`pauseRewindEnabled` 默认关、`pauseRewindSeconds` 选项 `3 / 5 / 8 / 10` 秒）。`AudioTuningSheet` 与 `SettingsScreen`「播放调优」分区同步展示开关、档位与边界说明（响度增强不改系统音量；暂停回退仅在曲长 ≥ 3 分钟且暂停 ≥ 5 秒后恢复时触发，试听模式不触发且不越过 A-B 起点），`PlayerQuickBar` 调音胶囊在任一调优项开启时高亮。
- **C07 可信多来源失败恢复**：`NowPlayingScreen` 订阅 `PlayerViewModel.recoveryPlan`，在 `PlaybackErrorBanner` 中按优先级呈现 `LocalCopy`（一键切本地副本）、`AltSourceTrack`（点击打开显式确认 `AlertDialog` 展示来源、作品/曲目标题、时长差与 `!sameVersion` 跨版本警示，确认后才调用 `applyRecoveryOption`，绝不静默切换）及 `OpenWorkDetails`（跳转所属作品页），并支持忽略恢复计划与重试当前项；确认弹窗打开时禁用封面下滑收起手势。
- **C08 综合多来源搜索**：`OnlineSearchSource` 扩展为 4 项（`ALL("all") / WORKS / BILIBILI / YOUTUBE`），顶部 `SegmentedTabBar` 展示 4 页签。`ALL` 页由 `AggregatedOnlineSearchViewModel` 驱动，共用 `SearchField` 与 `"all"` 范围 `SearchHistoryBar`（受隐私开关与 `SearchHistoryAdmission` 约束），结果严格按 `WORKS / BILIBILI / YOUTUBE` 三分区隔离展示（每区独立 `Idle / Loading / Empty / Error + 重试 / Success` 最多 5 条预览，绝不混排）：作品点击直达作品详情；B 站点击先调 `inspectBilibili(bvid)`，单 P 直播、多 P 弹出分 P 选择弹窗（绝不盲播 P1）、不可用提示失败；YouTube 点击复用 `QueuePlayable` 零凭证单曲插播；各区「查看全部」调用 `handoff(section)` 并通过单次可消费 `SearchHandoffQuery(token, source, query)` 切换至目标页签执行查询，返回或手动切页不重复触发。

## Phase 3C

Phase 3C（`C09 / C10`）核心与 Compose UI 已全部接入（沿用 Room v27，零数据库迁移）：

- **C09 数据与迁移（`SettingsScreen` / `SettingsViewModel`）**：「设置 → 数据与迁移」提供「导出迁移包」与「导入迁移包」入口，经 SAF `CreateDocument`（默认文件名 `audioplayer-backup-yyyyMMdd.json`）与 `OpenDocument` 读写 JSON。导出前弹出确认窗声明白名单范围与零凭证/零本地音频保证，并提供默认关闭的「同时导出最近播放与搜索历史」复选框；导入先经 `readAndInspectUri` 单次流式解码校验并展示导出时间、平台及各分类条数预览弹窗，仅当 `preview.hasPrivacyData` 为真时呈现默认关闭的隐私历史导入复选框，确认后调用 `importBundle` 合并并弹窗汇报合并条数及 `skippedPlaylistItems`。全程以 `exportingBackup` / `importingBackup` 防重复提交，并通过 `graph.showError` 安全呈现 `PortableBackupException`。
- **C10 临时听写缓存模式与缓存分项（`SubtitlePrepSheet` / `CacheScreen`）**：当 `readiness.needsLibrarySave && readiness.supportsTempMedia` 时，`SubtitlePrepSheet` 展示二选一单选卡（默认选中「仅临时缓存生成（不入库）」，隐藏入库/下载与 DLsite 下载方式卡、保留云端上传确认，提交 `SubtitlePrepOperation.TEMP_MEDIA_ONLY` + `tempMediaConfirmed = true`；切换至「加入音频库并下载后生成」则恢复原有确认流程）。`CacheViewModel` 与 `CacheSettingsBody` 在刷新、调整上限与清理时同步统计 `graph.tempMedia.usageBytes()` 并在存储卡片中展示临时听写缓存分项占用与 24 小时清理边界。
