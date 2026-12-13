# Android 端用户体验与产品逻辑优化详细实施计划（审校终稿）

> **制定与审校日期**：2026-12-12  
> **前置依据**：[Android 端用户体验与产品逻辑优化初步调研报告](../2026-12-12-android-ux-logic-optimization-report.md)  
> **联合制定与深度审阅**：Antigravity 主控 × Codex `gpt-6.3-astra (high)`（两轮全量源码交叉审计、27 项技术缺陷收敛与契约对齐）  
> **工程基准**：`Android/app/src/main/java/com/nanahoshi/audioplayer/`（Room `2.8.5` / Schema `v25`、Media3 `1.10.1`、Jetpack Compose）、[`DESIGN.md`](../../../DESIGN.md)、[`AGENTS.md`](../../../AGENTS.md)  
> **状态说明**：本计划已冻结架构契约与分批顺序，待你下令后按阶段推进编码，目前**未改动任何应用源码**。

---

## 1. 已拍板产品决策与全局硬性约束

### 1.1 五项锁定产品决策（`1A / 2A / 3B / 4A / 5B`）

| 决策项 | 锁定方案 | 对方案与数据模型的刚性约束 |
| --- | --- | --- |
| **决策 1：点击音频队列规则** | **1A** | ① **列表上下文**（作品目录、普通目录、库内/在线分 P 列表、自建歌单、B 站合集）→ 替换队列并从点击项起播，切换前先持久化旧曲目进度；若原队列曾被人工修改或长度 `> 1`，弹出撤销安全网完整恢复原队列与现场；② **离散单曲**（音频库根目录散曲、在线搜索单曲、已下载单曲、剪贴板/系统分享「立即播放」）→ 插入当前正式队列播放项之后（下一首）并立即播放，播完自动续播原队列；③ **明确试听**（DLsite 试听等）→ 进入独立临时试听态，绝不覆写持久化队列。 |
| **决策 2：作品详情页组织策略** | **2A** | 保留 `WorkFileBrowser` 目录树视图；顶部新增「继续收听」主卡；支持显式设置「默认收听目录」（与上次收听目录分离）；仅在正向显式进入满足“唯一有效子目录、本层无其他可播音频或附件、不跨来源”时自动穿透冗余包装层，且支持 Back/面包屑回退不回环。严禁启发式自动混排版本。 |
| **决策 3：下载/听写与自动入库** | **3B** | 下载可在单次计划卡中默认勾选同时入库并明示范围；**临时在线听写绝不默认无提示永久入库**——Phase 1G/2C 通过只读检查与「将此作品加入音频库并生成字幕」一步组合确认完成闭环；Phase 3 `C10` 再拆分独立临时媒体生命周期，避免弄脏正式音频库。 |
| **决策 4：四底栏信息架构演进** | **4A** | 保留四底栏数量；「播放列表」渐进升级为「收藏与列表」（顶部：最近播放 / 喜欢 / 稍后听 / 书签；下方分区：我的播放列表 ｜ 收藏的在线合集）；「我的」重构为个人资产中心（DLsite 已购 / B 站收藏夹 / YouTube 列表 + 离线摘要 + 异常红点直显，登录/Cookie/退出退居二级 `AccountSettingsScreen`）。同时将 `MiniPlayer` 与底栏显隐解耦（**需在 Phase 2A/2B 同步修订 [`DESIGN.md`](../../../DESIGN.md) 对应耦合条款**）。 |
| **决策 5：收听进度与历史隐私策略** | **5B** | **真正三者解耦**：独立控制「曲目/作品续听进度」（默认开）与「最近播放列表」（默认开，支持单独关闭/清空）；「搜索历史」默认关闭（仅用户显式启用后记录，只存本机）；通过备份规则排除整库确保历史与进度不出设备，严禁记录剪贴板原文、签名 URL 或凭据。 |

### 1.2 项目硬性红线（所有阶段严守）

1. **数据库与迁移红线（`AGENTS.md` §3.2）**：
   - `AppDatabase` 当前 `version = 25`、`exportSchema = false`，所有 `MIGRATION_*` 继续使用 Room 2.8.5 的 `androidx.sqlite.SQLiteConnection`（`connection.execSQL(...)`），不支持降级。
   - 向已有表 `ALTER TABLE ... ADD COLUMN` 新增可空列时**绝不写 SQL `DEFAULT`**，对应 Kotlin 实体字段**绝不写 `@ColumnInfo(defaultValue)`**。
   - **保留曲目身份与字幕关联**：严禁通过删建曲目实现文件复用；作品填充与导入保持串行、取锁后重判查重并在同一事务提交。
   - **RJ 号前导零红线**：`WorkIds.canonical()` 会去掉前导零（`RJ01234567` → `RJ1234567`），`DlsiteClient.canonicalWorkno()` 与 `DlsiteOriginalStore` 历史逻辑亦曾以去零键存储归档根目录；因此新身份体系中**严禁使用 `canonical()` 持久化主键或展示编号**，新身份须通过 `WorkIds.parts()` 与保留前导零的原始 `sourceId` 构建，并**独立保留 `RJ` / `VJ` / `BJ` 命名空间**；既有去零键仅作为查找别名。
2. **存储与删除红线（`AGENTS.md` §3.3）**：
   - 严格隔离下载（`filesDir`，含 `WhisperStaging` 暂存）与缓存（`cacheDir`）；「清理缓存」仅清理 `cacheDir`（复用 `CacheStore` 保护机制）。
   - 外部 `content:`/`file:` 的 `localUri` 仅解除关联，绝不删除用户源文件/目录；禁止从音频库单独删除作品内部曲目、文件或子文件夹。
3. **备份、安全、UI 与文案红线（`AGENTS.md` §3.1, §3.3 & [`DESIGN.md`](../../../DESIGN.md)）**：
   - 禁止在 Kotlin 中硬编码用户可见中文 UI 文案与无障碍标签，全部写入 `res/values/strings*.xml`（通用文案在 `strings.xml`，「我的」相关在 `strings_online.xml`，导航标题如 `nav_playlists` 在 `strings.xml`）。
   - 修改 `AndroidManifest.xml` 中 `backup_rules.xml` 与 `data_extraction_rules.xml` 现行配置，将数据库从云端备份与换机迁移排除，防止局部 URI、队列、收听历史泄露到云端。
   - 口令、Cookie、`SESSDATA`、`refresh token`、API Key、剪贴板原文及签名临时地址严禁写入日志、报错、搜索历史、进度快照或导出包；DLsite 试听与 YouTube 媒体 CDN 请求严禁携带登录凭证（保留 `BiliPlaybackDataSource.kt` 既有隔离）。
   - 严禁未经用户明确授权向模拟器或真机（Realme RMX5010）安装 APK，严禁执行 `git commit` 或 `git push`。

---

## 2. 跨阶段核心架构契约（经两轮源码审计冻结）

> **原则**：复用 `TrackSource`、`DownloadTargetResolver`、`SubtitleOffsetWriter`、`SubtitleResolver`、`PreferenceFlow`、`AppGraph`、`WorkFolderLocation` 等现有基础设施，**不另起炉灶造第二套平行的播放/字幕/偏好引擎**。

### 2.1 统一内容身份、`resolvePlayable` 与稳定目录契约

> 涉及/新建：`data/ContentIdentity.kt`（新）、扩展 `QueueDaos.kt`（`observe()` 与 `snapshot()` 同构投影 `folderId`、`fileHash`、`asmrWorkId` 及保留的 `workSourceId`）、`PlaylistDaos.kt`（保留 `folderId` 并补齐 `fileHash` / `asmrWorkId`）、`data/DlsiteOriginalStore.kt`、`data/LibraryLocalTreeMatcher.kt`

#### A. `ContentIdentity` 模型与四类解析器

```kotlin
data class ContentIdentity(
    val contentKey: String,
    val workKey: String,
    val source: TrackSource, // 直接复用 LOCAL / BILIBILI / ASMR / DLSITE / YOUTUBE / JAPANESE_ASMR
)
```

必须先实现并单测覆盖 4 个统一解析入口（**禁止在播放心跳每次查库**，列表加载或建队时批量加载映射）：
1. `resolve(track: TrackEntity, folderWorkSourceId: String?)`
2. `resolve(remote: RemotePlayable)`
3. `resolve(queued: QueuedTrack)`（若 `queue_items` 缺必要远端身份字段，在 `v26` 为 `queue_items` 按 `AGENTS.md` 规范新增**无 SQL DEFAULT 的可空列**以持久化远端 `workSourceId` 等字段，并同步扩展 `QueueDao.observe()` 与 `snapshot()`）
4. `resolve(stored: StoredAudioRequest)`

#### B. 按 `TrackSource` 划分的 `workKey` 与 `contentKey` 精确映射规则

| 来源（`TrackSource`） | `workKey` 规则 | `contentKey` 规则 | 关键边界规则 |
| --- | --- | --- | --- |
| `BILIBILI` | `"bili:work:${bvid}"` | `"bili:${bvid}:cid:${cid}"`（远端缺失时回落 `workno + fileKey`） | **绝不用分 P 序号 `page` 替代 `cid`** |
| `YOUTUBE` | `"yt:${videoId}"` | `"yt:${videoId}"` | 严格区分大小写 `videoId`；绝不用临时签名 URL 或下载路径 |
| `ASMR` | 保留前导零的 `"rj:${preservedCode}"`（由原 `asmrSourceId`/展示编号构造） | `"asmr:${preservedCode}:key:${normalizedRawFileKey}"`（缺 hash 回落来源相对路径） | 严禁以数字 `asmrWorkId` 直接代替 `RJ/VJ/BJ` 展示编号；生成远端项时携带原始 `sourceId` |
| `DLSITE`（Play & 原包） | 保留前导零的 `"dlsite:${namespace}:${preservedCode}"` | Play 版用 `"dlsite:${preservedCode}:play:${fileKey}"`；原包在关联无歧义时复用对应 Play 映射，否则用 `"dlsite:${preservedCode}:orig:${normalizedRelPath}"` | **绝不使用带 `generation` 的本地解压路径** |
| `JAPANESE_ASMR` | `"ja:post:${postId}"`（若已关联作品根保留既有 `rj` 别名联动） | 在线/原包用 `"ja:${postId}:${resolvedMediaKeyOrRelPath}"`；章节切分用 `"ja_split:${rj}:${sourceKey}:${contentVersion}"` | **章节切分必须带含源校验和与实际切分边界的 `contentVersion`**，且区分旧保留切分与新替代切分 |
| `LOCAL`（纯本地） | 本地多轨文件夹：稳定来源键（不直接当 `workKey` 依赖 `FolderEntity.treeUri`，因为 `FolderEntity` 无此列；采用稳定文件根定位或本地标识，目录 ID 仅作本机导航提示） | `"local:${normalizedDocOrPathIdentity}"`（外部文件优先规范化 `content:` 文档定位，内部下载副本不与外部 URI 混为一谈） | 若后续用户触发 `LibraryLocalTreeMatcher.adoptLocalWork()` 将局部作品收编为 `ASMR`/`DLSITE`（`track.id` 不变但 `source` 变化），**必须在同一事务内将受影响的 `listening_progress` 与 `subtitle_offset_prefs`（v27 后扩展至 `user_bookmarks`、`system_collections`、`hidden_work_entries`）同步迁移到新键，并定义双边均存在进度时的保留较新/较大冲突规则**。暂不引入泛化 `identity_alias` 冗余表（YAGNI）。 |

#### C. 稳定目录键（支撑 `B11`、`B19` 与 `1A → 2B` 衔接）

为解决作品「移除并重新导入」后 `hidden_work_entries` 与「默认收听目录」不失效：
- 在 `1A` 阶段一并定义纯函数 `FolderIdentity`：对在线来源作品子目录使用 `来源命名空间 + 保留大小写与前导零的规范化相对路径分段（结构化编码防分隔符冲突）`；对 JA 文章/切分目录使用 `postId + 相对目录身份` / `sourceIdentity + 切分角色`；纯无稳定定位本地目录才回落安装内 `folder:${folderId}`。
- 当重新导入后某目录无法无歧义匹配时，**安全降级为显式展示（fail-open）**，绝不误隐藏无关目录。

#### D. `resolvePlayable(identity)` 与原子跳转 `PlayAtPosition`

- 最近播放（`B14`）、书签（`B09`）与全文检索跳转（`C02`）可能指向“未入库/已脱离原队列/已被删单曲”的项；仅存 `titleSnapshot` 与 `seekTo(ms)` 会导致播错歌或无法重放。
- 在 `1A`/`1F` 落地统一 `resolvePlayable(identity)`：依次检查现存已入库曲目 → 本地有效离线副本（使用带 `Context` 校验读权限的 `LocalAudio.hasStoredCopy(context, uri)`）→ 可重建远端描述符（严禁持久化过期媒体 URL）→ 否则返回明确「内容不可用/需重连来源」。
- 书签点击与关键词跳时统一走 **`PlayAtPosition(target, positionMs)`**：同一事务与状态机选中或插入该媒体发生项，并以最高位置优先级原子落点到 `positionMs`。

---

### 2.2 统一播放意图、队列同步、试听隔离、状态机与音频管线

> 涉及：`playback/QueuePlayable.kt`、`playback/PlayerClient.kt`、`playback/PlaybackService.kt`、`playback/MediaItemFactory.kt`、`playback/StereoChannelAudioProcessor.kt`（新）、`data/LibraryPlaylistQueueOps.kt`、`AppGraph.kt`

#### A. 单一队列变更与持久化协议（消除 `queueMutex` 与 Media3 竞态）

Kotlin `Mutex` 不可重入，严禁在持锁块内部嵌套调用另一个 `queueMutex.withLock`。所有改队操作严格走统一 `QueueMutationCoordinator`：
1. **锁外探测**：先完成文件存在性、`content:` URI 可读性检查与目标项准备；
2. **锁内重验与抓拍快照**：在 `queueMutex.withLock` 中重新核对当前正式队列顺序（按**发生项 `queueItemId`**，支持队列内重复出现同一曲目），同步从 `player` 主线程捕获即将切离的 **`ProgressSnapshot`**：
   - 字段：`queueGeneration: Long`、`queueItemId: Long`、`contentKey: String`、`workKey: String`、`positionMs: Long`、`durationMs: Long`、`reason: SnapshotReason`、`sequence: Long`。
3. **单事务提交 Room**：在 `db.withTransaction` 内同时提交新 `queue_items` 顺序、新 `PlaybackStateEntity`（选中 `queueItemId` 与目标位置）及需写入的独立进度；
4. **Media3 主线程同步**：递增 `queueGeneration`，按事务返回的具体 `queueItemId` 构建 `MediaItem` 下发 `MediaController`；若提交失败则复用现有 `withRevalidatedQueue()` 从已提交 Room 状态重建。
5. **过时回调丢弃**：后台序列化写入 `listening_progress` 时，丢弃一切 `queueGeneration < currentGeneration` 的过期/异步延迟快照。

#### B. 全入口 `PlaybackIntent` 与混合插播

- 在 `LibraryPlaylistQueueOps` 新增：
  `suspend fun insertMixedQueueAfter(anchorQueueItemId: Long?, items: List<QueuePlayable>): QueueInsertionResult`
  返回真实插入位置与新生成的 `queueItemId` 列表；**严禁按 `trackId` 或 `contentKey` 去重**，允许队列 `A#11 → B#12 → A#13` 中按用户意图在 `B#12` 后新增发生项 `A#15`；若 `anchorQueueItemId` 在准备期间失效，锁内重读现队列再定，绝不静默插在索引 `0`。
- 扩展 `replaceAndPlayItems` 支持任意 `startIndex` 与起始毫秒位置 `startPositionMs`，修复当前只从索引 `0` 起播的限制。
- **`QueuePlayable.Remote.playbackTarget()`（`QueuePlayable.kt:23-26`）修复**：统一播放入口时**绝不绕过 `PlayerClient.kt:418-425` 针对 JA 作品的本地离线副本解析逻辑**。
- **`PlaySingleNext` 与循环模式配合**：当前若处于 `REPEAT_MODE_ONE`，在播完这次单曲插播前**临时抑制单曲循环**以保证播完能自然回到原队列下一首，离开该插入项后自动恢复先前的循环模式；若当前处于 `TrialSession`，先经策略退出试听恢复正式队列再插播到当前正式索引 `+ 1`。
- **选中当前队列项（合并 `Q02` 修复两处死角）**：只保留一个公开选中操作 `selectQueueOccurrence(queueItemId: Long, restartIfCurrent: Boolean = false)`，**同时覆盖 `PlayerClient.tryPlayFromPlayer()` 与 `playQueueItemFallback()`**，UI 层点选中后收起弹窗，不再各自判断谁是当前项。

#### C. 临时试听态（`TrialSession`）与启动竞态状态表

- **MediaItem 隔离**：试听专用构造分支使用 `"trial:${uuid}"` 作为 `mediaId`（支持独立 builder 或 `buildUpon().setMediaId(...)`）；强约束：**若当前处于试听态，严禁执行任何正式 `queue_items` 与 `PlaybackStateEntity` 覆盖（含定期心跳及 `onDestroy` 直接落盘）**。
- **启动竞态解决（`restoreJob` vs `TrialSession`）**：`PlaybackService` 的冷启动 `restoreJob` 与试听入口共享同一 `queueGeneration` 与 `trialOwnershipToken`；若用户在控制器就绪但 `restoreJob` 尚未落定期间点开试听，`restoreJob` 拿锁后检测已切换为试听所有权时**立即放弃覆写播放器**，改由 `SuspendedQueueSnapshot` 从正式持久化行记录恢复位置；冷启动恢复后不自动强播。
- **试听期间全操作转换矩阵**：
  - 再点另一首试听：保持原始冻结的正式队列快照不变，仅替换临时试听项；
  - 发起正式 `ReplaceContext`：先退出试听并按新上下文替换正式队列；
  - 发起 `PlaySingleNext`：先按试听前快照还原正式队列，再插播至 `currentIndex + 1`；
  - 队列单曲追加 / 队列弹窗排序 / 移除：试听期间弹窗内禁用整队重排或显式提示切回正式队列后编辑；
  - **JA 文章刷新/清理防护**：试听期间 `PlayerClient` 向 `refreshJaArticle()` 等后台清理传递**被挂起的正式 `queueItemId`**（而非试听期的 `-1`），防止正在挂起的正式曲目被误清；
  - **试听期间挂起轨被删**：退出试听前先重校验原队列 `trackId`，若已被删则安全回退邻近合法曲目；
  - **试听强制不单曲循环**：试听进入时强制播放器 `repeatMode = REPEAT_MODE_OFF`，退出时还原原有循环模式；若试听期间触发睡眠定时到期，覆写挂起快照的 `playWhenReady = false`，退回正式队列时不意外重播。

#### D. 队列替换撤销安全网（`QueueUndoSnapshot`）

- **精准触发条件（严格对齐 `1A`）**：旧正式队列非空且 `(previousItems.size > 1 || previousQueueManuallyModified)` 时触发 Snackbar；
- **防串台与外键重校验**：
  - 引入单调递增 `replaceToken: Long` 与 `previousQueueItemId: Long`；发生再次队列替换、用户清空队列、手动重排/删除队列或过期失效时，**立即作废旧撤销令牌**；
  - 用户点「撤销」前，**先检查 `previousItems` 中全部 `trackId` 在 `tracks` 表中是否仍存在**（避免 `queue_items.trackId` 外键失败）；确认可恢复后再停新队列、单事务回写原 `queue_items`（保留未冲突发生项）、恢复 `PlaybackStateEntity` 与原位置/播放暂停态；
- **呈现方式**：复用 `MainShell` 现有高优先级 Snackbar 通道（不叠设独立弹窗宿主）；**移除“强制 8–10 秒关闭无障碍超时”的错误设计**，尊重系统 `AccessibilityManager` 无障碍延长时长。

#### E. `PlaybackPhase` 纯函数状态机 & `ResumePolicy`

- **纯状态归约器**：保留 `PlaybackService` 既有的 `PlaybackRecovery`、JA/B 站本地兜底及自动重试，**绝不在瞬态错误重试途中直接把错误界面推成死状态**；明确区分：`IDLE` / `PREPARING`（首帧就绪前） / `BUFFERING` / `PLAYING` / `PAUSED` / `ENDED` / `SUPPRESSED`（如焦点丢失） / `RECOVERING` / `ERROR(recoverable, hasOfflineFallback)`。主按钮图标与点击行为依据“期望播放意图（`playWhenReady` 与状态）”驱动，点加载中转入 `PAUSED`（取消继续播放意图，而非底层强制断 TCP）。
- **多档位时长精确 `ResumePolicy`**（消除断点区间冲突与手滑拖到结尾误完成）：

| 音频总时长 `durationMs` | 最小断点阈值 `minResumeMs` | 末尾容差 `endToleranceMs` | 行为细节 |
| --- | --- | --- | --- |
| `< 30_000ms`（极短语音） | 不自动断点续播 | `1_000ms` | 仍记录最近进度，点击播放默认从 `0` 开始 |
| `30_000ms .. < 600_000ms` | `5_000ms` | `5_000ms` | `position >= 5s && position < duration - 5s` 时续播 |
| `≥ 600_000ms`（长音频） | `10_000ms` | `15_000ms` | `position >= 10s && position < duration - 15s` 时续播 |
| 未知时长（`duration <= 0`） | `10_000ms` | 无上界截断 | 依赖事件确认自然结束，不做算术完成 |

- **完成态判定与位置优先级**：仅在真实自然结束（需校验存在合法 outgoing 媒体发生项，防 Media3 空列表 `STATE_ENDED` 误判）或自动连播切走时置 `completed = true`，**手动拖动进度条到末尾不自动标为已完成**（仅自然播到尾才标）；手动回拖回可续播区间并继续播放后自动清除 `completed`。
- **起播位置优先级阶梯**：`显式书签/指定毫秒 > 显式从头播放 > 队列恢复/试听退回/撤销还原 > 自动 ResumePolicy > 0`。

#### F. ASMR 声学管线 & 服务化 `SleepTimerCoordinator`

- **声道处理器（适配 Media3 `1.10.1`）**：在 `PlaybackService.kt` 构建 `ExoPlayer` 时通过自定义 `DefaultRenderersFactory`（完整保留现有自定义 `MediaSourceFactory`、重试策略、AudioAttributes、Noisy 与 WakeMode），重写 `buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean)`，接入 `DefaultAudioSink.Builder(context).setAudioProcessors(arrayOf(stereoProcessor)).build()`。
  - 处理器 `@OptIn(UnstableApi::class) StereoChannelAudioProcessor : BaseAudioProcessor()` 优先面向 **16-bit PCM 双声道路径**（并严密加括号校验双声道条件与小端字节序、残帧安全、数值饱和防爆音），对不支持声道数或浮点直通/offload 路径安全退让并在 UI 提示受硬件输出限制；
  - 保持处理链在支持格式上常驻激活，通过原子 `@Volatile` 字段切 `NORMAL / SWAP_LR / MONO_MIX`，**严禁 UI 线程调 `audioSink.flush()`**；`A-B` 循环完全放在外层播放器跳转实现，不塞进音频处理器。
- **睡眠定时服务接管**：定时状态迁移至 Service 端 `SleepTimerCoordinator`，附带单调 `timerGeneration: Long`；进入最后 30 秒渐弱时先快照原音量，暂停/取消/替换/销毁/自然到期时在**校验 `generation` 匹配的 `finally` 块中恢复原音量**（同时覆盖通知栏、耳机线控、桌面控制重启播）；`本曲结束` 考察优先复用 Media3 `setPauseAtEndOfMediaItems(true)`（精准作用于单次 occurrence 后重置）；`本章结束` 在启动定时即锁定目标 JA 章节边界及当前发生项 ID（不以字幕断句猜章节）。

---

### 2.3 数据库 Schema 演进与隐私备份隔离（Room `v25 → v26 → v27`）

> 涉及：`data/db/Entities.kt`、`AppDatabase.kt`、`Migrations.kt`、`HistoryAndAssetsDaos.kt`（新）、`res/xml/backup_rules.xml`、`res/xml/data_extraction_rules.xml`  
> **严格写法**：Room 实体主键值统一使用 `INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL`（绝不写成 `AUTO_INCREMENT`）；所有列可空性与索引均经过查询路径验证。

#### A. Android 自动备份与传输彻底排除（5B 硬落地）

在 [`backup_rules.xml`](../../../Android/app/src/main/res/xml/backup_rules.xml) 与 [`data_extraction_rules.xml`](../../../Android/app/src/main/res/xml/data_extraction_rules.xml) 中，除保留现有 `sharedpref` 的 `bili_secret_prefs.xml` 排除外，新增数据库目录级排除（同时覆盖 `-wal` / `-shm`）：
```xml
<exclude domain="database" path="." />
```
（`<cloud-backup>` 与 `<device-transfer>` 两节同步配置）。明确取舍说明：全量数据库本机留存意味着换机不自动云恢复本地歌单，未来由 Phase 3 `C09` 开放备份承担用户可控、脱敏的便携迁移。

#### B. `MIGRATION_25_26`（Phase 1B 核心基础设施）

1. **`queue_items` 可空扩展列**（无 SQL `DEFAULT`、无 `@ColumnInfo(defaultValue)`）：按需补齐缺失的远端来源保留键（如 `workSourceId: String?` 等，确保 `QueuedTrack` 不丢 `RJ` 前导零）。
2. **`listening_progress`**（仅管续听断点与完成状态）：
   - `contentKey: TEXT PRIMARY KEY NOT NULL`
   - `workKey: TEXT NOT NULL`
   - `trackId: INTEGER`（可空参考，**外键 `ON DELETE SET NULL` 并建索引，绝不 `CASCADE`**）
   - `positionMs: INTEGER NOT NULL`
   - `durationMs: INTEGER NOT NULL`
   - `completed: INTEGER NOT NULL`
   - `lastPlayedAtMs: INTEGER NOT NULL`
   - `titleSnapshot: TEXT NOT NULL`
   - `subtitleSnapshot: TEXT`（可空，兼容原作者缺失）
   - `artworkUrlSnapshot: TEXT`（严禁存签名/过期直链）
   - `sourceKind: TEXT NOT NULL`（存 `TrackSource.name`）
   - 索引：`(workKey, lastPlayedAtMs)`、`(trackId)`
3. **`recent_playback`**（独立历史表，解决 `5B` 开关独立与清除不损断点）：
   - `workKey: TEXT PRIMARY KEY NOT NULL`（无作品归属的离散单曲按 `contentKey` 衍生键填充）
   - `contentKey: TEXT NOT NULL`
   - `playedAtMs: INTEGER NOT NULL`
   - `titleSnapshot: TEXT NOT NULL`
   - `subtitleSnapshot: TEXT`
   - `artworkUrlSnapshot: TEXT`
   - `sourceKind: TEXT NOT NULL`
   - 索引：`(playedAtMs)`
   - **语义**：受 `recentHistoryEnabled` 独立控制；恢复冷启动队列、试听退出、Undo 恢复均不记为新的「最近播放」事件。
4. **`work_listening_prefs`**（不含冗余 `isFavorite`，统一由 `v27` `system_collections` 管收藏）：
   - `workKey: TEXT PRIMARY KEY NOT NULL`
   - `lastContentKey: TEXT`
   - `lastFolderId: INTEGER`
   - `lastTrackId: INTEGER`
   - `defaultFolderId: INTEGER`（安装内或稳定目录键联动校验后使用）
   - `defaultFolderKey: TEXT`
   - `playbackSpeed: REAL`
   - `updatedAtMs: INTEGER NOT NULL`
5. **`subtitle_offset_prefs`**（统一在 `v26` 建立，双列复合主键避免拼接分隔符冲突）：
   - `contentKey: TEXT NOT NULL`
   - `subtitleSourceKey: TEXT NOT NULL`（手动绑定复用目标标识/指纹而非数据库自增行 ID，生成字幕复用已有内容指纹而非写死 `"v1"`）
   - `offsetMs: INTEGER NOT NULL`
   - `updatedAtMs: INTEGER NOT NULL`
   - `PRIMARY KEY (contentKey, subtitleSourceKey)`
   - **单一偏移应用规则**：播放字幕计算时始终基于 `unshiftedCues` **应用一次**偏移（兼容并优先过渡既有 `TrackSubtitleBindingEntity.offsetMs`，绝不重复叠加两份偏移）。

#### C. `MIGRATION_26_27`（**调至 Phase 2A 首步执行**，支撑 `B01`/`B09`/`B14`/`B19`/`B24`）

1. **`user_bookmarks`**（`B09` 时间点书签，`C01`/`C03` 预留）：
   - `id: INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL`
   - `contentKey: TEXT NOT NULL`、`workKey: TEXT NOT NULL`
   - `positionMs: INTEGER NOT NULL`、`endPositionMs: INTEGER`（可空，片段预留）
   - `note: TEXT NOT NULL`、`subtitleExcerpt: TEXT`
   - `createdAtMs: INTEGER NOT NULL`
   - 索引：`(contentKey, positionMs)`、`(workKey, createdAtMs)`
2. **`system_collections`**（`B14` 喜欢 / 稍后听）：
   - `collectionType: TEXT NOT NULL`（`FAVORITE / WATCH_LATER`）
   - `targetKey: TEXT NOT NULL`、`targetKind: TEXT NOT NULL`（`TRACK / WORK`）
   - `titleSnapshot: TEXT NOT NULL`、`subtitleSnapshot: TEXT`、`artworkUrlSnapshot: TEXT`、`sourceKind: TEXT NOT NULL`
   - `addedAtMs: INTEGER NOT NULL`
   - 复合主键 **`PRIMARY KEY (collectionType, targetKey, targetKind)`**（防止 YouTube `yt:id` 同键跨轨/作品碰撞）+ 索引 `(collectionType, addedAtMs)`
3. **`hidden_work_entries`**（`B19` 稳定组合非破坏性隐藏）：
   - `workKey: TEXT NOT NULL`、`targetKind: TEXT NOT NULL`（`TRACK / FOLDER`）、`targetKey: TEXT NOT NULL`
   - `hiddenAtMs: INTEGER NOT NULL`
   - 复合主键 `PRIMARY KEY (workKey, targetKind, targetKey)`
4. **`search_history`**（`B24` 本机搜索历史，隐私默认关闭）：
   - `id: INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL`
   - `sourceScope: TEXT NOT NULL`、`query: TEXT NOT NULL`、`searchedAtMs: INTEGER NOT NULL`
   - 唯一索引 `(sourceScope, query)` + 索引 `(sourceScope, searchedAtMs)`
   - **准入拦截**：拒绝将类 URL、类 Token、类剪贴板自动识别值写入搜索历史；仅接收搜索栏显式提交文本。

### 2.4 偏好、字幕渲染与听写准备三段式协议

- **偏好存储**：全应用基于 `data/PreferenceFlow.kt`（`appPreferences(context, ...)`）+ `PreferenceFlow<T>` 统一暴露开关（`resumeProgressEnabled` 默认 `true`、`recentHistoryEnabled` 默认 `true`、`searchHistoryEnabled` 默认 `false`、`clipboardAutoDetectEnabled` 等），随 Phase 1B 落盘即先提供开关与清空动作。
- **字幕结构复用**：直接扩展现有 `playback/SubtitleCues.kt` 的 `SubtitleCue`（已具备 `text / translation / sourceCount`）与 `playback/CurrentSubtitles.kt` 中的 `SubtitleSelection`（以 `SubtitleDisplayMode { ORIGINAL, TRANSLATED, BILINGUAL }` 替换 `chinese: Boolean`），不另建冗余 `BilingualLine`；调轴保存直接复用并泛化 `ui/components/SubtitleOffsetWriter.kt` 的乐观串行+epoch 撤回机制（支持跨轨切歌未落盘竞态与防抖，变更偏移时内存基于 `unshiftedCues` 重算而不重拉远端字幕文件）。
- **听写准备三段分离（彻底避免 Compose 重组误启动副作用）**：
  - `inspectReadiness(target)`（纯只读查询音频、入库、下载、引擎、模型、局域网权限、翻译就绪度，**绝不调用 `WhisperCenter.startIfLocal()` 或 `startAfterDownload()`**）；
  - `confirmPlan(plan: ConfirmedSubtitlePlan)`（携带不可变目标标识、`contentKey`、请求时间、翻译与重生成标志、选定模型与端点、下载与 DLsite 模式、明确单次云端授权而非永久布尔偷渡）；
  - `executeConfirmedPlan(plan)`（在跳去设置返场后按冻结目标 `contentKey` 复检并在原目标仍有效时执行入库与提交现有听写调度队列）。

---

## 3. 重构后分阶段实施路径（`0A/0B → 1A..1G → 2A → 2B → 2C → 3`）

> 所有用户可见文案全部写入对应 `strings*.xml`；所有涉及 UI 层改动须同步核对 [`DESIGN.md`](../../../DESIGN.md)。

### Phase 0A｜零 Schema 变更快速修复（真实调用点对齐）

| 编号 | 精准改造点与调用位置 | 关键细节与验收 |
| --- | --- | --- |
| **Q01** | `ui/library/LibraryViewModel.kt:491-524`、`LibraryListings.kt`、`LibraryScreen.kt:245-257`、`data/WorkIds.kt`、`LibrarySearchTest.kt` | **保留既有本地 RJ 匹配行为**，仅移除 350ms 自动联网与弹窗；定义严格在线提示识别 `^(?:RJ)?\d{6,8}$`（保留前导零）；更新 `LibraryScreen` 无本地结果分支，确保没有本地命中时底部仍能渲染非模态「在线查找」胶囊卡片。 |
| **Q02** | `playback/PlayerClient.kt:243-270, 554-565`、`ui/player/NowPlayingScreen.kt:875-891` | **同时修复 `tryPlayFromPlayer()` 与 `playQueueItemFallback()`** 中的 `seekTo(index, 0)`；统一收口至当前项不归零逻辑，点队列当前项仅关闭队列（暂停则恢复），旁设「从头播放」入口。 |
| **Q03** | `playback/PlayerClient.kt:142-146, 199-227`、`AppGlobalOverlays.kt:42-43, 75-95` | 删除到点 `dismissOnOutside = false` 强阻塞框，**同时清掉关联的 `sleepFinished` 遗留状态与两处阻塞剪贴板检测的守卫条件**（否则剪贴板能力会隐性死锁）。 |
| **Q04 & Q05** | `res/values/strings_player.xml:45, 96`、`ui/player/SubtitleReader.kt`、`ui/components/SubtitlePickerSheet.kt` | 将 `"日文"` 改为 `"原文"`（仅源元数据可信确认语种时格式化带具体语种）；`"Whisper 生成字幕"` 改为 `"AI 生成字幕"` 并统一排查其它语言标签。 |
| **Q06** | `MainShell.kt:247-257, 276` | 直接复用 `AppRoutes.kt:51-53` 既有的 `Routes.SubtitleTasks`（`AppNavHost.kt:389-395` 已对接 `initialSubtitles = true`），保留现有 `pendingBiliSubtitle` 与 `TranslateMark` 计数逻辑，仅修正 `MainShell` 跳转分支。 |
| **Q07** | `ui/library/FavoriteScreen.kt:168-194, 327`、`bilibili/BilibiliClient.kt:80-85` | 移除成功 `onBack()`；按视频粒度的导入结果只清成功项勾选项、保留失败项供重试；参考 `BiliBrowserViewModel.kt:68-83` 响应式刷新局部已入库数，未知总分 P 数时先标「已加 N P（未知总数）」，**禁止做 N+1 列表请求**。 |
| **Q08** | `ui/player/SubtitleReader.kt:355-375`、`NowPlayingScreen.kt:229-245, 628-675` | **保留“正在生成中”与“用户主动隐藏/关闭字幕”语义分支**，仅在普通空状态下展示生成原文/生成中文/选字幕胶囊动作，复用封面页现有权限包装与选择快照逻辑。 |
| **Q09** | `ui/asmr/OnlineSearchScreen.kt:143-154, 573-618`、`OnlineSearchViewModel.kt` | 将弹窗内单选态改为本地草稿多选集合 `draftSelectedTags`（筛选框内关键词过滤时保留已选标签），确认时一次性回传草稿，仍由外层统一持有触发搜索的所有权（单次开关不重复搜索）。 |

### Phase 0B｜情境权限引导统一化

| 编号 | 精准改造点 | 关键细节与验收 |
| --- | --- | --- |
| **Q10** | `AppGlobalOverlays.kt:49-56`、`MainActivity.kt`、所有任务发起 UI（下载、音频重试触发下载、AI 听写、翻译触发、离线模型下载） | 删除冷启动 `LaunchedEffect(Unit)` 申请通知权限；建立统一的前台权限发起协调器，仅在用户主动触发后台任务前情境说明并申请（**后台 Service 与失败自动重试流严禁弹窗**），拒权仍放行播放与后台任务。 |

### Phase 1｜P0 核心播放信任基石（`1A → 1G`）

- **`1A` 身份、兼容、定位与备份策略**：落地 `ContentIdentity`（四类解析器、各源 `workKey`/`contentKey` 与 `FolderIdentity`）、`resolvePlayable`、`WorkIds` 兼容别名（`RJ/VJ/BJ` 保留前导零）；配置 `backup_rules.xml` 与 `data_extraction_rules.xml` 排除整库；完成各源多态解析单测（覆盖未入库 → 入库 → 下载 → 解绑 → 重导，以及 `adoptLocalWork()` 互不丢进度）。
- **`1B` 数据库 `v25 → v26` 与独立历史/进度仓库**：实现 `MIGRATION_25_26`（含 `queue_items` 可空列扩展、`listening_progress`、`recent_playback`、`work_listening_prefs`、`subtitle_offset_prefs`）；建 `ListeningProgressRepository`；实现 `ResumePolicy`；暴露 `5B` 三开关与独立清空历史控制并测试全部四种组合状态。
- **`1C` 混编队列事务与 Media3 同步协议**：实现 `QueueMutationCoordinator`（无锁探测 + 持锁重验 + 事务落库 + Media3 同步）、`insertMixedQueueAfter`、`replaceAndPlayItems(startIndex, startPositionMs)`、`selectQueueOccurrence(queueItemId, restartIfCurrent)`（修完两边复位问题），处理 `PlaySingleNext` 下的单曲循环抑制与 `QueuePlayable.Remote` 的 JA 本地副本不旁路。
- **`1D` 完整播放器状态机与高可信进度快照**：实现纯函数 `PlaybackPhaseReducer`（保留 `PlaybackRecovery` 与 JA 检查）与不可变 `queueGeneration` 印记 `ProgressSnapshot`，覆盖自动切换、手动跳曲、拖拽不误完成、进程重启恢复。
- **`1E` 临时试听隔离与高可信撤销安全网**：落地 `TrialSession`（`"trial:${uuid}"`、与 `restoreJob` 抢锁防覆写、完整操作矩阵、JA 挂起轨保护、`repeatMode` 隔离）与 `QueueUndoSnapshot`（单调 `replaceToken`、外键存活性校验、`modified || size > 1` 触发、复用 `MainShell` Snackbar 与原无障碍时长）。
- **`1F` 全入口迁移 + `A07` 继续收听**：一次性切换全部 **13 处** 散落播放调用点至 `PlaybackIntent`（`LibraryViewModel.kt:568-570, 823-867`、`LibraryScreen.kt:264-301`、`LibraryWorkScreen.kt:324`、`OnlineWorkScreen.kt:482, 585, 637, 668, 691`、`OnlineWorkViewModel.kt:732-747, 870-906, 933-952`、`BiliBrowserViewModel.kt:162-205, 220-240`、`BiliCollectionViewModel.kt:409-440`、`BiliVideoScreen.kt:63-67`、`PlaylistViewModel.kt:48-65`、`DownloadScreen.kt:175-189`、`StoredFilesScreen.kt:131-144`、`YouTubeScreens.kt:182-193, 230-238, 422`）；抽象单一共享上下文序列构建器（统一排序、来源筛选、JA 切分顺序、后续隐藏/离线过滤，并在过滤后重算选定索引）；落地音频库顶部 1–3 张与作品顶部「继续收听」。
- **`1G` `A06` 一体式字幕生成准备与授权工作流（`3B`）**：落地 `inspectReadiness` / `confirmPlan` / `executeConfirmedPlan` 三段工作流、`ConfirmedSubtitlePlan` 与单步组合「入库并缓存后生成」确认（严格保留既有本地已读文件直用、JA 报错区分、字面 IP 局域网权限检查及显式单次云端授权），通过 `AppGraph.kt:118-203` 串联依赖。

### Phase 2A｜P1 收听与字幕深度体验（**首步先执行 `MIGRATION_26_27`**）

> **依赖前置**：`MIGRATION_26_27` 必须在本批次最前完成，确保 `B01` 与 `B09` 所需的 `user_bookmarks`、`system_collections`（+ 同步更新 `adoptLocalWork()` 事务延伸至 v27 表）、`hidden_work_entries`、`search_history` 全部就绪。同时根据 `4A` 同步更新 [`DESIGN.md`](../../../DESIGN.md) 对 `MiniPlayer` 显隐与工具栏解耦的规范。

- **`B01`**：`NowPlayingScreen.kt` 统一「更多」菜单与「返回所属作品/视频/目录」（按来源与离线态裁剪），直连已落库系统集合与书签。
- **`B02` & `F12`**：扩展 `SubtitleCue` + `CurrentSubtitles.SubtitleSelection(displayMode: SubtitleDisplayMode)` 支持原文/译文/双语同屏（无译文不重复）与字号/行距调节；**补齐 `F12` 字幕阅读器高危管理操作菜单分层**（将删原文/删译文/解绑/重生成折叠进字幕管理子区，与日常阅读分离，紧缩紧凑阅读器排版并守住 `<160dp` 高度要求）。
- **`B03`**：基于 `unshiftedCues` + 独立 `subtitle_offset_prefs(contentKey, subtitleSourceKey)` + 复用 `SubtitleOffsetWriter.kt` 实现阅读器非遮挡响应式 **`FlowRow` 内联调轴栏**（±0.1s / ±0.5s / 归零），彻底兼容自动、AI 生成与手动绑定三类字幕并绝不叠加双份偏移。
- **`B04`**：播放页直控悬浮字幕开关、`@Composable` 醒目「已锁定 · 点击解锁」常驻入口、`PlaybackService.kt` 注册 Media3 **`SessionCommand` / `CommandButton`** 在支持系统上暴露通知解锁（应用内按钮永远为必达兜底），并在锁定前在系统可见处提示解锁路径；样式调节保持 Android 12+ 锁定透明度逻辑。
- **`B05`**：修复 `BiliVideoScreen.kt:252` 硬编码 `hasSubtitle = false`，补齐分 P 字幕徽章查询与绑定入口。
- **`B06`**：接入 Service 侧 `SleepTimerCoordinator`（15/30/45/60/本曲结束/本章结束，秒数输入折叠进「自定义时长」，30 秒渐弱与代际保护音量复原）。
- **`B07`**：Media3 `REPEAT_MODE_OFF/ONE/ALL` + 按 `workKey` 记忆的倍速（0.75×–2.0×）。
- **`B08`**：`DefaultRenderersFactory.buildAudioSink` 接入 16-bit PCM 常驻 `StereoChannelAudioProcessor`（原始立体声 / 左右交换 / 单声道合并）。
- **`B09`**：播放页与字幕行长按快速建书签，落地 `PlayAtPosition` 原子跳时；完善 `PlaylistScreens`（或「收藏与列表」）书签列表页。
- **`B10`**：解耦 `showBottomNavBar` 与 `showMiniPlayer`：在 `Stored`、`Downloads`、`Routes.SubtitleTasks`、`Routes.Favorites`、`Purchases`、`Routes.YouTubeList` 等可发起播放的二级页隐藏底栏 Tab 时独立保留 `MiniPlayer` 与底部导航手势区 insets 适配，保持共享元素与 `LocalReduceMotion` 一致性，同步更新 `DESIGN.md` 与 `AppNavigationTest.kt`。

### Phase 2B｜P1 音频库、列表与个人资产重构

- **`B11`**：`WorkFolderLocation`（复用请求标识与来源筛选）补充「默认收听目录」偏好与校验（若目录不存在或跨源安全退回）；冗余唯一子目录自动穿透**仅限显式正向进入，且完整校验目录树已加载、无同层附件及隐藏字幕附件、保留全部跳过祖先节点、防循环 ID，按下系统 Back 或点击祖先面包屑时禁止再次自动下穿**。
- **`B12`**：音频库搜索作品归并卡下方内联展开最多 3 条命中音轨（可展全量），单曲走 `PlaySingleNext`，旁配直达目录按钮。
- **`B13`**：更新共享 `PlaylistPickDialog` 签名与**全部调用点**（`LibraryRows.kt:223-250`、`LibraryShared.kt:126-139, 178-187`、`LibraryScreen.kt:145-159`、`LibraryWorkScreen.kt:157-170`、`BiliVideoScreen.kt:266-267`），支持顶部单事务「＋ 新建播放列表并加入」与空歌单直接加歌；保持在线合集只读。
- **`B14` & `B15`**：系统集合（喜欢 / 稍后听 / 独立 `recent_playback` / 书签）上线；底栏「播放列表」渐进升级为短标签（如「列表」/「收藏夹」，**须按 `DESIGN.md` 在 `360dp` 窄屏与 `2.0×` 字体缩放实测无折行截断**），内部重划顶部系统快捷区 + 「我的播放列表」+「收藏的在线合集（只读）」。
- **`B16`**：同步更新 [`DESIGN.md`](../../../DESIGN.md) 关于 `MineScreen` 设置组条款；精简重构「我的」为资产卡片区 + 状态条（状态正常用语义 `StatusTone.Success`，过期直显异常警示与修复钮）+ 新建二级 `AccountSettingsScreen` 承载账号登录/Cookie/退出。
- **`B17`**：`PurchasesScreen` 使用 `DlsitePurchase.workno` 与 `WorkIds.candidates()` 标注本地入库与离线状态、筛选未入库/未下载与多选批量加入/缓存。
- **`B18`**：`FavoriteScreen` 标注分 P 本地入库进度并接入 `A04` 临时试听。
- **`B19` & `F18`**：
  - `B19` 落地非破坏性 `hidden_work_entries` 隐藏/连播跳过与视图开关；
  - **补齐 `F18` 作品混选范围修复**：在 `LibraryScreen.kt:140-151` 与 `LibraryShared.kt` 取消“混选作品就静默全灭音频操作”的反直觉逻辑，清晰提示并支持对选中作品+单曲按作用域发起批量下载或显式引导入歌单。

### Phase 2C｜P1 离线中心、分享搜索与批量听写

- **`B20`**：合并为「下载与离线中心」（进行中任务〔下载 / 字幕子页〕｜ 已下载文件 ｜ 存储与缓存），**严格保留 `WhisperStaging` `filesDir` 保护、`CacheStore` 保护及 `filesDir` vs `cacheDir` 清理隔离**。
- **`B21`**：整合下载计划发起交互（保留 `LibraryCacheFlow.kt:138-295` 必要的 JA 校验/重切覆盖提示及 DLsite 完整原包提示不简化过度），明确统一全端三类删除术语文案。
- **`B22`**：音频库新增「可离线播放」与「有字幕」筛选，离线检测强制使用 **`LocalAudio.hasStoredCopy(context, uri)`** 检查 `content:` 授权有效性；离线队列点播跳过不可播条目并明确播报跳过数。
- **`B23`**：`AndroidManifest.xml` 增加 `ACTION_SEND`（`text/plain`）；`MainActivity.kt` 同时兼容冷启动与 `onNewIntent` 热启动单次消费 shared text 并**抑制同次切入前台的剪贴板弹窗竞争**；重构导入卡支持「立即播放 / 加入音频库 / 稍后听·下载」，严格区分可直播单曲与多 P B 站视频/多轨 RJ 作品（不盲选随机第一首）。音频库「＋」菜单补齐「粘贴链接或 RJ 号」。
- **`B24`**：三来源统一直接输入搜索框 + 顶部筛选触发 `shouldSkipAsmrSearch` 一键重置条 + 受 `searchHistoryEnabled` 控制的本机搜索历史（仅记录手工检索词，拒收链接与剪贴板原文）。
- **`B25`**：`LibraryWorkScreen` 多选/当前目录批量听写，**底层直接调用 `1G` 定义的通用 `inspectReadiness` 聚合并行评估每条轨道后串行排入现有 `WhisperCenter` 调度队列**，绝不再造新队列或整部多版本递归云端听写。
- **`B26`**：`ModelSettingsScreen.kt` 顶部三条清晰引导路径（本机离线 / 云端大模型 / 局域网自部署），高级处理参数折叠收纳。

### Phase 3｜P2 垂直护城河与长期演进（删除重复 `C12`）

- **`C01` A-B 区间循环**（外层播放器位置监听器实现，不进音频处理器，换曲自动清理）；
- **`C02` 字幕全文检索与 `PlayAtPosition` 跳时**；
- **`C03` 字幕片段收藏与纯文本书签导出**；
- **`C04` 响度增强**（默认关 + 按 `audioSessionId` 附着 + 上限与销毁防爆音保护，不动系统音量）；
- **`C05` 睡前锚点记录与次日快速回溯**；
- **`C06` 长语音暂停回退（3–10 秒，ASMR 默认关闭）**；
- **`C07` 多来源播放失败本地/它源可信恢复提示**（明示版本差异，绝不暗中跨版本硬切）；
- **`C08` 跨来源分三区聚合搜索**；
- **`C09` 开放白名单格式本地导出/迁移包**（自建歌单/进度/书签/手动偏移，显式可选隐私历史，绝不含凭据与签名地址，预留 `DesktopDemo` 互通）；
- **`C10` 独立临时媒体与 `cacheDir/temp_media/` 生命周期**（最终兑现 `3B`，保证不与 `WhisperStaging` `filesDir` 冲突）；
- **`C11` 播放页封面区专属下滑收起手势**（严格避让 `SubtitleReader` 与底部弹窗）；
- ~~原 `C12`（B 站合集复制为本地播放列表）~~：**已通过源码审计确认在 `BiliCollectionScreen.kt` 与 `BiliCollectionViewModel.kt:353-388` 完整存在（“复制为自建播放列表”）**，故移出新增特性列表，仅作发现性微调与现有 `BiliCollectionAndroidTest` 回归保护。

---

## 4. 两轮联合评审（`gpt-6.3-astra high`）核心修正摘要

1. **拆分 `listening_progress` 与 `recent_playback` 并全库排除 Android Auto Backup**：解决进度开关、历史开关、清空历史与恢复队列四者耦合冲突，封堵 `audio_player.db` 随系统云备份外泄风险。
2. **补齐可 reconstruct 的身份体系与迁移适配**：以 `TrackSource` 精确规则 + 4 类解析器 + `QueueDao` 投影扩展 + `adoptLocalWork()` 同事务资产迁徙解决离线/在线/收编断链；补齐 `hidden_work_entries` 的稳定来源相对路径键，修正 `SQLite` 自增语法与复合主键撞车。
3. **封死播放并发与试听/撤销竞态**：引入 `queueGeneration` 防呆快照、试听 vs `restoreJob` 启动竞态防御、JA 清理护栏、撤销令牌失效与外键校验、`insertMixedQueueAfter` 多发生项不误去重、双端 `seekTo(0)` 死角齐修、音频处理器对齐 Media3 `1.10.1` 真实 sink 构建路径及服务接管睡眠渐弱与 `SessionCommand` 通知解锁。
4. **修正错位阶段与冗余/遗漏项**：`MIGRATION_26_27` 前置至 Phase 2A 开头；补回 `F12`（阅读器高危菜单分层）与 `F18`（混选作品操作范围）；明确对 [`DESIGN.md`](../../../DESIGN.md) 的伴随式修订及 `Q01/Q03/Q06/Q07/Q08/Q09/Q10` 真实代码调用修正；剔除已存在的 `C12`。

---

## 5. 验证矩阵与文档同步计划

### 5.1 必跑自动化编译与单测门禁（保留 `--no-configuration-cache`）

```sh
cd Android
export GRADLE_USER_HOME="$HOME/.gradle"
./gradlew :app:compileDebugKotlin --no-configuration-cache
./gradlew :app:lintDebug --no-configuration-cache
./gradlew :app:testDebugUnitTest --no-configuration-cache
# 仪器测试 APK 编译预检（安装或运行设备测试前必过；安装模拟器/真机须另经用户明确授权）：
./gradlew :app:assembleDebugAndroidTest --no-configuration-cache
```

### 5.2 按阶段补充与扩展现有测试矩阵

- **数据库迁移测试（必在 `androidTest` 执行）**：基于项目现有的原生 SQLite 降版本 Fixture 模式（无需另引入 `room-testing` / `exportSchema`），同步升级覆盖 `v25 → v26`、`v26 → v27`、`v25 → v27` 及既有 `Migration24To25AndroidTest`、`Migration23To24AndroidTest` 等全部 **11 个硬编码检验版本号 25 的迁移/集成测试文件**（先剥除 v26/v27 新表与列后再降版本回升验证数据保留、索引及 `NULL` 默认约束）。
- **扩展现有 JVM 单测与 Compose 测试**：
  - `LibrarySearchTest`（本地 RJ 匹配保留 + 零网搜触发）、`WorkFolderLocationTest`（穿透、隐藏字幕附件与 Back 防回环）、`CurrentSubtitlesTest`（`DisplayMode` 与不双倍偏移）、`MixedQueueTest` / `PlaybackRestoreSelectionTest` / `PlaybackQueueRefreshTest`（同曲目双发生项中插、Trial/Restore 竞态、中断写恢复、Undo 令牌失效与外键校验、`ResumePolicy` 四档阈值与拖动防误判、`StereoChannelAudioProcessor` 16-bit 字节序/残帧/饱和夹紧）、`AppNavigationTest`（二级页 `MiniPlayer`、`360dp + 2.0×` 大字号底栏无溢出、`LocalReduceMotion`）。
- **扩展现有仪器测试（按 [`Android/docs/testing.md`](../testing.md) 单类过滤运行）**：
  - `DownloadLibraryGateAndroidTest`、`SubtitleBindingAndroidTest`、`BiliPlaybackSecurityAndroidTest`、`JaChapterSplitIntegrationAndroidTest`、`BiliCollectionAndroidTest`，并补充系统分享 `ACTION_SEND` 冷/热启动及旋转状态恢复验证；真机声学输出、耳机线控及 OEM 通知栏行为须在获真机授权后单独实测声明。

### 5.3 文档同步计划（仅于各阶段功能合入并通过后执行）

- 总体能力与架构演进：[`Android/README.md`](../../README.md)
- Schema `v26/v27`、排除备份策略、隐藏目录键与存储边界：[`Android/docs/data-and-downloads.md`](../data-and-downloads.md)
- 四底栏演进、「收藏与列表」、「我的」、系统分享与统一搜索：[`Android/docs/ui-and-library.md`](../ui-and-library.md)
- 视觉规范伴随修订（`B10` / `B16` 解耦条款）：[`DESIGN.md`](../../../DESIGN.md)
- 字幕双语、内联微调与批量准备引导：[`Android/docs/whisper-api.md`](../whisper-api.md)
