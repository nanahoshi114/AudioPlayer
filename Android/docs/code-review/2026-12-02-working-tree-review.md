# Android 未提交代码交叉审阅报告与分阶段修复方案

- **审查日期**：2026-12-02
- **基线提交**：`eafd44d`（`main`）
- **审查范围**：`Android/` 工作区全部未提交改动（110 个已修改文件 + 39 个新增文本文件，约 1.6 万行；不含已有二进制测试音频本身修改）。
- **审阅方式**：按功能域切分为 3 条轨道，由 `GPT-6.2-Astra`（轨道 1 `High`、轨道 2 & 3 `Medium`）与 `Gemini 4 Neon (XHigh)` 独立只读审阅，最终由主控逐行核对源码、验证测试音频（`ffprobe`）并筛除过度防御性纠偏后裁决。
- **验证基线**：`Android/gradlew -p Android :app:testDebugUnitTest :app:lintDebug --no-configuration-cache` 通过（117 个 JVM 单测文件、Lint 全绿）；尚未执行模拟器仪器测试与真机交互验证。

---

## 一、审查总览与裁决摘要

| 轨道 | 覆盖模块 | 审阅模型 | 采纳缺陷统计 |
| :--- | :--- | :--- | :--- |
| 轨道 1 | DLsite 搜索/详情/已购/Play 签名缓存、asmr.one 多语言、在线页与导航 | `GPT-6.2-Astra (High)` + `Gemini 4 Neon (XHigh)` | 1 Critical、1 High、4 Medium、4 Low（驳回 1 项过度防御） |
| 轨道 2 | Japanese ASMR 离线章节、WAV/M4A/MP3 无损切分、Room v25 迁移、库与播放集成 | `GPT-6.2-Astra (Medium)` + `Gemini 4 Neon (XHigh)` | 1 High、3 Medium、2 Low-Medium（音质衔接）、1 Low |
| 轨道 3 | Whisper/Qwen3-ASR、翻译作品上下文、字幕覆盖与任务服务、脚本与配置 | `GPT-6.2-Astra (Medium)` + `Gemini 4 Neon (XHigh)` | 2 Medium、6 Low（驳回 1 项过度防御） |
| **合计** | **全量 Android 未提交变更** | **三轨全量双模型交叉审阅** | **1 Critical、2 High、9 Medium、2 Low-Medium、11 Low（5 项双模型共识；驳回 2 项）** |

> 下文沿用缩写：**JA** 指 Japanese ASMR。

---

## 二、已核实缺陷明细

### P0（Critical）

#### C1. `[双模型共识]` `play.dl.dlsite.com` 签名端点缺少登录 Cookie，升级老用户及粘贴/部分 WebView 登录丢失 Play 付费能力

- **位置**：[DlsiteCookies.kt](../../app/src/main/java/com/nanahoshi/audioplayer/dlsite/DlsiteCookies.kt#L81-L121) · [DlsiteWebLogin.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/asmr/DlsiteWebLogin.kt#L50-L55) · [DlsiteClient.kt](../../app/src/main/java/com/nanahoshi/audioplayer/dlsite/DlsiteClient.kt#L928-L930) · [DlsiteClientTest.kt](../../app/src/test/java/com/nanahoshi/audioplayer/dlsite/DlsiteClientTest.kt#L225) · [DlsiteCookieTest.kt](../../app/src/test/java/com/nanahoshi/audioplayer/dlsite/DlsiteCookieTest.kt#L76)
- **现状与触发**：`DlsiteClient.signOnce` 向 `https://play.dl.dlsite.com/api/v3/download/sign/cookie` 发起带认证签名请求。但 `DlsiteCookieStore.deserialize` 仅将旧版/粘贴 Cookie 以 `hostOnly = true` 种到 `play.dlsite.com`、`www.dlsite.com`、`login.dlsite.com` 三台主机；WebView 登录的 `COOKIE_URLS` 同样未采集 `play.dl.dlsite.com` 且 `fromWebCookies` 将所有 Cookie 降级为 `hostOnly = true`。老用户升级后沿用旧版凭据或重新粘贴 Cookie，调用 `playTree`/`signedPlayFile` 时发不出 `Cookie` 头直接返回 HTTP 401。现有单测也误把缺失 `Cookie` 头写成了断言。
- **修复要点**：
  1. 在 `DlsiteCookieStore.deserialize` 中为 `play.dl.dlsite.com` 额外按精确路径 `/api/`（或 `/api/v3/download/sign/cookie`）补种旧版/粘贴 Cookie，避免向同主机媒体内容路径暴露主站 Cookie。
  2. 在 `DlsiteWebLogin.kt` 的 `COOKIE_URLS` 中加入 `https://play.dl.dlsite.com/api/v3/download/sign/cookie`。
  3. 修正 `DlsiteCookieTest` 与 `DlsiteClientTest`：断言签名端点携带认证 Cookie 且拒绝匿名签名，同时断言非签名媒体路径不携带主站登录 Cookie。

---

### P1（High）

#### H1. `[Neon 轨道 2]` 已听写/翻译的切分章节重切后，旧代音频永久泄漏磁盘且无法清理

- **位置**：[JaChapterSplits.kt](../../app/src/main/java/com/nanahoshi/audioplayer/data/JaChapterSplits.kt#L739-L746) · [JaChapterSplitDao.kt](../../app/src/main/java/com/nanahoshi/audioplayer/data/db/JaChapterSplitDao.kt#L83-L84)
- **现状与触发**：`JaChapterSplitCenter.referencedPaths()` 通过 `dao.whisperPaths()`（`status <> 'FAILED'`）和 `db.translations().all().filter { it.status != FAILED }` 保护路径，包含了已完成的 `DONE` 任务。`DONE` 任务会永久保留旧代 `localPath`/`localUri`（实际字幕文件保存在 `filesDir/subtitles/`），导致已听写或翻译的章节重切后，旧代大体积文件（如无损 WAV）永远不会被 `sweepRetiredPaths()` 或启动 `cleanup()` 删除，且 `StoredCatalog` 只列出当前活跃 `localPath`，用户在存储管理中既看不到也删不掉。
- **修复要点**：将 `JaChapterSplits.kt` 第 743–744 行改为使用 `db.whisper().activeLocalPaths()` 与 `db.translations().active().mapNotNull { it.localUri }`（与 `JaWorkFiles.kt` 一致），收窄或移除 `JaChapterSplitDao.whisperPaths()`；保留 `hasReferences()` 的 `status <> 'FAILED'` 判断不变，以继续保护非活跃切分记录的字幕关联。

#### H2. `[Astra 轨道 1]` 详情页经底栏切至「我的」换号或登出再返回，沿用前账号已购状态与 Play 文件树

- **位置**：[OnlineWorkViewModel.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/asmr/OnlineWorkViewModel.kt#L403-L411) · [AppRoutes.kt](../../app/src/main/java/com/nanahoshi/audioplayer/AppRoutes.kt#L77-L79) · [AppRoutes.kt](../../app/src/main/java/com/nanahoshi/audioplayer/AppRoutes.kt#L107-L112)
- **现状与触发**：在线详情页保留底栏且 `navigateTab` 启用了 `saveState = true` / `restoreState = true`。用户在账号 A 打开已购作品详情后，点底栏「我的」登出或切换账号 B，再点回「在线」Tab，原 `OnlineWorkViewModel` 被恢复，`load()` 命中 `sameRoute && facts != null` 直接返回，页面继续暴露账号 A 的「已购买」、Play 文件树和译者已购徽章。
- **修复要点**：在 `DlsiteClient` 暴露只读的已提交会话代次（仅在登录成功提交或 `logout()` 时推进），在 `OnlineWorkViewModel.load()` 中将其纳入缓存命中键；会话代次变更时强制重拉并清空账号相关状态。

---

### P2（Medium）

#### M1. `[双模型共识]` `verifyLogin` 提前递增 `sessionGeneration`，重登失败或取消中断原有效会话

- **位置**：[DlsiteClient.kt](../../app/src/main/java/com/nanahoshi/audioplayer/dlsite/DlsiteClient.kt#L591-L618) · [DlsiteClient.kt](../../app/src/main/java/com/nanahoshi/audioplayer/dlsite/DlsiteClient.kt#L859-L860)
- **现状与触发**：`verifyLogin` 在发起网络验证前即执行 `sessionGeneration.incrementAndGet()`。已登录用户点击「重新登录」但遇到网络错误、粘贴错误 Cookie 或中途取消弹窗时，原账号凭证未变但代次已被推进，导致后台正在进行的下载、同步、以及正在播放音频的 403/404 `SignedPlayFile` 重签全部误报 `loginExpired()`。
- **修复要点**：引入独立的 `loginAttempt` 计数区分“待验证登录尝试”与“已提交活跃会话代次”；验证期间校验起始代次与尝试编号（并发 `logout()` 或新登录仍可抢占），仅在校验成功提交新会话或 `logout()` 时递增 `sessionGeneration` 并清缓存。

#### M2. `[Neon 轨道 1]` `Instant.parse` 在 Android 7–13（API 24–33）拒绝 `+09:00` 偏移，静默导致 Play 签名缓存失效

- **位置**：[DlsiteClient.kt](../../app/src/main/java/com/nanahoshi/audioplayer/dlsite/DlsiteClient.kt#L1182-L1184)
- **现状与触发**：`Instant.parse` 对非 `Z` 偏移（如 `2026-11-30T09:02:00+09:00`）的支持直到 Java 12 / Android API 34 才加入。本项目 `minSdk = 24`，本机 JDK 25 单测可通过，但在 Android 7–13 真机上会抛 `DateTimeParseException` 且 `LocalDateTime.parse` 同样失败，返回 `null` 使 `signCache` 永不写入。
- **修复要点**：改用 `OffsetDateTime.parse(raw).toInstant().toEpochMilli()`（Java 8+ 及 API 24–37 全版本兼容 `Z` 与 `±HH:MM`），失败再回退 `parseLocalSignExpiry`。

#### M3. `[Astra 轨道 1]` 迟到的 DLsite 响应再次调 `showLibrary`，将子目录用户踢回根目录

- **位置**：[OnlineWorkViewModel.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/asmr/OnlineWorkViewModel.kt#L500-L503) · [OnlineWorkViewModel.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/asmr/OnlineWorkViewModel.kt#L990-L1002) · [OnlineWorkViewModel.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/asmr/OnlineWorkViewModel.kt#L1682-L1685)
- **现状与触发**：打开已入库 ASMR 作品时，若 asmr.one 先返回并调用 `onShowLibrary(rootId)`，用户随即进入子目录（`openLibraryFolder` 不递增 `sourceRevision`）；随后 `dlsiteTask` 完成进入第 1684 行再次调用 `onShowLibrary(rootId)`，触发 `libraryStack.clear()` 把用户直接弹回根目录。`showOriginalLibrary` 已有幂等守卫，`onShowLibrary` 漏了同款守卫。
- **修复要点**：为 `onShowLibrary` 补充与 `showOriginalLibrary` 一致的幂等判断：已在浏览同一 `rootId` 且来源为 `TrackSource.ASMR` 时跳过重置。

#### M4. `[Astra 轨道 1]` DLsite Play 音频吞掉 Media3 的 416 越界 seek `DataSourceException`

- **位置**：[BiliPlaybackDataSource.kt](../../app/src/main/java/com/nanahoshi/audioplayer/playback/BiliPlaybackDataSource.kt#L383-L396) · [BiliPlaybackDataSource.kt](../../app/src/main/java/com/nanahoshi/audioplayer/playback/BiliPlaybackDataSource.kt#L549-L553)
- **现状与触发**：`BrowserHttpDataSource.open` 在 HTTP 416 `position > totalSize` 时抛出 `DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)`，但 `openAuthed` 的 `catch (IOException)` 将其替换为不带 cause 的 `UserFacingIOException`，使 Media3 无法识别越界 seek。
- **修复要点**：在 `openAuthed` 的 `catch (failure: IOException)` 前增加 `catch (failure: DataSourceException) { throw failure }`。

#### M5. `[双模型共识]` 解绑切分队列项未观察 `japaneseasmr_chapter_splits` 变更，且 `STATE_READY` 未清空 `retriedMediaId`

- **位置**：[PlaybackService.kt](../../app/src/main/java/com/nanahoshi/audioplayer/playback/PlaybackService.kt#L189-L202) · [PlaybackService.kt](../../app/src/main/java/com/nanahoshi/audioplayer/playback/PlaybackService.kt#L218-L229) · [PlaybackService.kt](../../app/src/main/java/com/nanahoshi/audioplayer/playback/PlaybackService.kt#L336-L346)
- **现状与触发**：① 队列刷新流仅合并 `queue` 与 `downloads`，未观察 `japaneseasmr_chapter_splits` 表。从存储管理播放已移出库的切分章节（`trackId == null`）后，重新切分或删除文件不会触发 ExoPlayer 主动替换 URI；② 首次 `JaLocalCopyLost` 经 `recoverLocalCopy()` 恢复并进入 `STATE_READY` 后未重置 `retriedMediaId`，同一队列项再次丢失本地副本时会跳过恢复并报误导性的网络错误 `JaFailure.MEDIA`。
- **修复要点**：在 `PlaybackService.kt:336-345` 的 `combine` 中增加 `japaneseasmr_chapter_splits` 表变更快照流；在 `onPlaybackStateChanged(Player.STATE_READY)` 将 `retriedMediaId = null`。

#### M6. `[Astra 轨道 2]` 混合批量下载「DLsite 完整包 + 1 条切分章节」入队成功后误报失败

- **位置**：[DownloadCenter.kt](../../app/src/main/java/com/nanahoshi/audioplayer/data/DownloadCenter.kt#L440-L446) · [LibraryViewModel.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/library/LibraryViewModel.kt#L601-L618)
- **现状与触发**：多选未下载的 DLsite 作品和 1 条 JA 切分章节，选择「下载完整包」时，`downloadTracks` 先提交 DLsite 完整包入队，再将非 DLsite 的剩余 1 条切分章节交给 `enqueue(tracks)`。`enqueue` 用 `tracks.size == 1` 判定为单曲直下并抛出 `ja_split_download_unavailable`，导致完整包已在后台下载却弹出失败提示且不退出多选。
- **修复要点**：将批量入队（始终跳过切分章节，无论列表长度是否为 1）与单曲直下拒绝语义解耦（如 `enqueue(tracks, skipSplits = true)` 或独立批量方法），单曲下载入口显式拒绝切分章节。

#### M7. `[Neon 轨道 2]` 旧版 JA `#basic-chapter-playlist` 章节快照在常规 HTTP 与 WebView 路径均不可达

- **位置**：[DownloadJaWorkRunner.kt](../../app/src/main/java/com/nanahoshi/audioplayer/data/DownloadJaWorkRunner.kt#L91-L99) · [DownloadJaWorkRunner.kt](../../app/src/main/java/com/nanahoshi/audioplayer/data/DownloadJaWorkRunner.kt#L279-L289) · [JapaneseAsmrClient.kt](../../app/src/main/java/com/nanahoshi/audioplayer/japaneseasmr/JapaneseAsmrClient.kt#L94) · [JapaneseAsmrClient.kt](../../app/src/main/java/com/nanahoshi/audioplayer/japaneseasmr/JapaneseAsmrClient.kt#L113)
- **现状与触发**：虽然 `parseJaArticle(..., allowLegacy = true)` 与 `READ_PUBLIC_PLAYER` 实现了旧版帖子 `#basic-chapter-playlist` 提取，但 `JapaneseAsmrClient.article()` 默认 `allowLegacy = false` 遇旧版直接抛 `JaFailure.LEGACY`，`DownloadJaWorkRunner` 捕获后回退 `dlc.php` 跳过 `persistJapaneseChapterSnapshot`；WebView 常规路径也传 `requireMedia = true`。导致旧版帖子下载整作后无法获得离线章节和切分能力。
- **修复要点**：为 `JapaneseAsmrClient.article()` 增加可选 `allowLegacy: Boolean = false`（无媒体旧版结果不写入播放器媒体缓存），供 `DownloadJaWorkRunner.jaWorkEntries` 与 `entryForJob` 提取并持久化 `article.workChapters`。

#### M8. `[Neon 轨道 3]` `WhisperClient.execute` 丢失 `call.isCanceled()` 检查，取消 Qwen3 任务存在竞态污染

- **位置**：[WhisperClient.kt](../../app/src/main/java/com/nanahoshi/audioplayer/data/WhisperClient.kt#L172-L200) · [WhisperClient.kt](../../app/src/main/java/com/nanahoshi/audioplayer/data/WhisperClient.kt#L359-L366) · [WhisperCenter.kt](../../app/src/main/java/com/nanahoshi/audioplayer/data/WhisperCenter.kt#L355-L361)
- **现状与触发**：`WhisperCenter.cancel(id)` 先调用 `calls.cancel("job-$id")`（L355）再取消协程 `runners[id]?.cancel()`（L357）。若 OkHttp 在协程取消前交付 `IOException("Canceled")`，`executePollGet` 中 `ensureActive()` 通过并返回 `null`，触发 `pollQwen3` 写入 `ProgressPhase.REMOTE_UNKNOWN` 与 `retries + 1`（`executeWithoutRetry` 则抛出连接错误）。
- **修复要点**：在 `WhisperClient.execute()` 中捕获 `IOException`，先调用 `currentCoroutineContext().ensureActive()`，若 `call.isCanceled()` 则抛出 `CancellationException()`，否则原样抛出。

#### M9. `[双模型共识]` `TranslationJobEntity.sameTarget` 未同步优先匹配 JA 稳定 URI，导致覆盖层去重失效且不对称

- **位置**：[TranslateCenter.kt](../../app/src/main/java/com/nanahoshi/audioplayer/data/TranslateCenter.kt#L621-L640) · [SubtitleOverlayStore.kt](../../app/src/main/java/com/nanahoshi/audioplayer/playback/SubtitleOverlayStore.kt#L194)
- **现状与触发**：`overlayFileName` 与 `TranslationJobEntity.matches`（L625）均已把 `japaneseasmr://audio?` / `file?` / `split?` 提到 `trackId` 之前，唯独 `sameTarget`（L636）仍先判断 `trackId != null -> trackId == other.trackId`。同一音频分别从音频库（有 `trackId`）和存储管理/在线/重导入（无或新 `trackId`）提交翻译或润色时，去重失效且并发写同一个 `outputFilename`。
- **修复要点**：在 `sameTarget` 的 `trackId != null` 之前增加与 `matches` 一致的 JA 稳定 URI 优先判断。

---

### P3（Low-Medium 音频无缝打磨 & Low 边界清理）

#### 无损切分衔接音质打磨（Low-Medium，按需实施）

- **L-M1. `[Astra 轨道 2，原评 High → 降级 Low-Medium]`** [Mp3ChapterSplitter.kt](../../app/src/main/java/com/nanahoshi/audioplayer/data/split/Mp3ChapterSplitter.kt#L364)：非末章在边界帧截断且 `padding = 0`、无 postroll 帧冲刷 MP3 解码器 529 样本固有延迟，44.1 kHz 下每章尾部少解出约 12 ms（在 ±150 ms 切分容差下属无缝衔接音质打磨，非阻断级缺陷）。**修复思路**：非末章多拷贝 1 帧 postroll 并设置 LAME `padding = header.samplesPerFrame`（保持对外总样本数不变），同步调整 `Mp3ChapterSplitterTest` 帧拼接断言。
- **L-M2. `[Astra 轨道 2，原评 Medium → 定级 Low-Medium]`** [M4aChapterSplitter.kt](../../app/src/main/java/com/nanahoshi/audioplayer/data/split/M4aChapterSplitter.kt#L84)：非首章从首个可听 AAC 包直接冷启，缺少前 1 个 MDCT overlap preroll 包，开头首帧（约 21–23 ms）存在半窗失真风险。**修复思路**：缓存前 1 个 AAC 包作为非首章 preroll 并复用已有 `writeMp4AudioEdit` 写 `delay = pts - prevPts`，同步更新 [M4aChapterSplitter.kt:104-105](../../app/src/main/java/com/nanahoshi/audioplayer/data/split/M4aChapterSplitter.kt#L104-L105) 与 `M4aChapterSplitterTest` 包数断言。

#### Low 级顺手修复项（11 项）

- **L1. `[Astra 轨道 1，原评 Medium → 降级 Low]`** [DlsiteClient.kt:887](../../app/src/main/java/com/nanahoshi/audioplayer/dlsite/DlsiteClient.kt#L883-L905)：`sign()` 中将 `context.ensureActive()` 挪到 `result.getOrThrow()` 之前，避免并发签名在读体取消瞬间将 `DlsiteException` 传播给活跃等待者（1 行调序，零副作用）。
- **L2. `[Astra 轨道 1]`** [OnlineWorkScreen.kt:420-423](../../app/src/main/java/com/nanahoshi/audioplayer/ui/asmr/OnlineWorkScreen.kt#L420-L423)：向 `WorkIntroBlock` 改传 `facts.shortIntro` 与 `facts.fullIntro`，避免 DLsite 不可达时隐藏已回退到本地元数据的作品简介。
- **L3. `[Neon 轨道 1]`** [DlsiteClient.kt:1278-1279](../../app/src/main/java/com/nanahoshi/audioplayer/dlsite/DlsiteClient.kt#L1278-L1279)：将 `EDITION_WORKNO` / `EDITION_HREF` 收紧为 `WorkIds::matches`（仅 `RJ/VJ/BJ`），防止点击旧版 `RE` 前缀芯片被 [WorkIds.kt:48-52](../../app/src/main/java/com/nanahoshi/audioplayer/data/WorkIds.kt#L48-L52) 静默改写为无关 `RJ` 作品。
- **L4. `[Neon 轨道 1]`** [PurchasesScreen.kt:506-535](../../app/src/main/java/com/nanahoshi/audioplayer/ui/asmr/PurchasesScreen.kt#L506-L535)：将 `viewModel.error` 渲染提至 `if (visible.isEmpty())` 之前，避免有缓存但本地筛选结果为空时隐藏刷新/401 错误。
- **L5. `[Astra 轨道 2，原评 Medium → 降级 Low]`** [JapaneseAsmrParse.kt:209-211](../../app/src/main/java/com/nanahoshi/audioplayer/japaneseasmr/JapaneseAsmrParse.kt#L209-L211) + [LibraryWorkImporter.kt:574-578](../../app/src/main/java/com/nanahoshi/audioplayer/data/LibraryWorkImporter.kt#L574-L578)：单播放器页面出现多张有效章节表（歧义刷新）时，`JaMediaRef` 勿将 `null` 折叠为 `emptyList()`，入库时保留 `old[key]?.chapters`，与 [docs/japaneseasmr-api.md:271](../japaneseasmr-api.md#L271) 保持一致。
- **L6. `[双模型共识，轨道 3]`** [SubtitleOverlayStore.kt:114-129](../../app/src/main/java/com/nanahoshi/audioplayer/playback/SubtitleOverlayStore.kt#L114-L129) + [SubtitleSource.kt:277-284](../../app/src/main/java/com/nanahoshi/audioplayer/playback/SubtitleSource.kt#L277-L284)：JA 整作音轨发布新 URL 键 overlay 成功（或删除当前 overlay）时，顺带清理同指纹旧版 `track:<id>` sibling 文件，防止删中文后复活旧译文。
- **L7. `[Astra 轨道 3，原评 Medium → 降级 Low]`** [TranslateCenter.kt:356-359](../../app/src/main/java/com/nanahoshi/audioplayer/data/TranslateCenter.kt#L356-L359)：重试升级前已失败的 JA 整作 overlay 翻译任务时，若 `sourceFingerprint` 匹配且 `job.outputFilename` 命中对应旧版 `legacyJaWorkOverlay` 版本化文件名，则迁移更新为新 `filename` 而不是报“字幕已变更”。
- **L8. `[Neon 轨道 3]`** [WhisperClient.kt:137,153,387](../../app/src/main/java/com/nanahoshi/audioplayer/data/WhisperClient.kt#L385-L392)：为 `readError` 增加 `remoteJobQuery: Boolean = false`，仅在轮询/拉取远端结果时将 404/410 映射为“服务端听写任务已过期”，提交/同步兜底 404 报通用失败。
- **L9. `[Astra 轨道 3，原评 High → 降级 Low]`** [WhisperJobRunner.kt:135-156](../../app/src/main/java/com/nanahoshi/audioplayer/data/WhisperJobRunner.kt#L135-L156)：在 `runQwen3` 入口补充 3 行快速失败判断——当 `Build.VERSION.SDK_INT >= 37` 且 `isLocalNetworkAddress(base)` 且未授予 `ACCESS_LOCAL_NETWORK` 时直接失败并提示 `R.string.whisper_error_local_network`（由下载页既有重试入口触发授权弹窗，不引入额外延迟队列）。
- **L10. `[主控复核]`** [install.sh:21-26](../../install.sh#L21-L26)：`resolve_adb` 逐个候选检查（`local.properties` → `ANDROID_HOME` → `ANDROID_SDK_ROOT`），避免 `local.properties` 指向失效路径时跳过有效的 `ANDROID_HOME`。
- **L11. `[Neon 轨道 3]`** [README.md:32](../../README.md#L32) 将单测数量更新为实际值 `117 个测试类`；[misc.xml:4](../../.idea/misc.xml#L4) 的 `temurin-25 -> jbr-25` 按需确认是否还原。

---

## 三、明确驳回项（过度防御性纠偏，不建议改动）

1. **[DlsiteClient.kt:711-716](../../app/src/main/java/com/nanahoshi/audioplayer/dlsite/DlsiteClient.kt#L711-L716)（Astra 轨道 1，原评 Medium）**：要求在“上次同步缺失标准 HTTP `Date` 头 + 本机时钟偏快超过 60 秒 + 下次恢复 `Date` 头且期间恰好新购”三重异常下自动回退 `last=0` 重拉全量。现实触发概率极低且页面已提供「全量重新同步」按钮，不建议增加复杂度与全量流量。
2. **[WhisperClient.kt:98-103](../../app/src/main/java/com/nanahoshi/audioplayer/data/WhisperClient.kt#L98-L103)（Astra 轨道 3，原评 Medium）**：要求 Qwen3 任务在轮询期间每次请求重读加密偏好以热切换中途更换的网关 API Key。单任务凭证快照与其他客户端一致，换 Key 后重试即可，无需在轮询路径增加不必要的加密存储读取。

---

## 四、已核实稳健的核心区域

- **Room v24 → v25 迁移**（[Migrations.kt](../../app/src/main/java/com/nanahoshi/audioplayer/data/db/Migrations.kt#L36-L73)、[JaChapterSplitDao.kt](../../app/src/main/java/com/nanahoshi/audioplayer/data/db/JaChapterSplitDao.kt)）：新增可空列均未设 SQL `DEFAULT` 或 `@ColumnInfo(defaultValue)`，表结构、复合主键与 4 个索引完全对齐。
- **Play 凭证隔离与缓存安全**（[DlsiteClient.kt](../../app/src/main/java/com/nanahoshi/audioplayer/dlsite/DlsiteClient.kt#L858-L947)、[DlsitePurchaseCache.kt](../../app/src/main/java/com/nanahoshi/audioplayer/dlsite/DlsitePurchaseCache.kt)）：签名 Cookie 仅驻留内存且按路径严格隔离，不回写 `activeJar`/磁盘/日志；试听请求不带凭证；已购缓存落于 `noBackupFilesDir` 并按账户指纹隔离。
- **WAV / MP3 / M4A 无损切分与存储安全**（[WavChapterSplitter.kt](../../app/src/main/java/com/nanahoshi/audioplayer/data/split/WavChapterSplitter.kt)、[Mp3ChapterSplitter.kt](../../app/src/main/java/com/nanahoshi/audioplayer/data/split/Mp3ChapterSplitter.kt)、[M4aChapterSplitter.kt](../../app/src/main/java/com/nanahoshi/audioplayer/data/split/M4aChapterSplitter.kt)、[Mp4ChapterBoxes.kt](../../app/src/main/java/com/nanahoshi/audioplayer/data/split/Mp4ChapterBoxes.kt)）：只读 FD 固定源文件、双摘要防 TOCTOU、单事务保留曲目与字幕身份、不误删外部用户文件。
- **项目红线**：未新增硬编码用户可见中文 UI/无障碍文案、无敏感凭据日志泄漏、JVM 单测无 `org.json` 依赖、`DESIGN.md` 语义 Token 与减动效规范遵守良好。

---

## 五、分阶段修复方案

按**风险优先级与模块内聚度**拆分为 4 个独立可验证的阶段，每阶段结束均运行定向单测与 `:app:compileDebugKotlin`，全部完成后跑全量单测与 Lint。

### 阶段一（P0 + P1）：阻断回归、磁盘泄漏与跨账号隔离

- **包含项**：`C1`、`H1`、`H2`
- **涉及文件**：
  - `DlsiteCookies.kt`、`DlsiteWebLogin.kt`、`DlsiteClient.kt`、`OnlineWorkViewModel.kt`
  - `JaChapterSplits.kt`、`JaChapterSplitDao.kt`
- **测试补齐与回归**：
  - 更新 `DlsiteCookieTest`、`DlsiteClientTest`：验证旧版/粘贴 Cookie 与 WebView Cookie 对 `play.dl.dlsite.com/api/v3/download/sign/cookie` 生效，且对同主机媒体路径与 `media.dlsite.com` 不泄漏主站 Cookie；测试桩拒绝匿名签名。
  - 在 `OnlineWorkProgressiveTest`（或新增 `OnlineWorkViewModel` 状态测试）验证 DLsite 会话代次变更后 `load()` 不复用前账号 `purchased`/`playRoot`/`translatorOptions`。
  - 在 `JaChapterSplitsTest`（及 `JaChapterSplitIntegrationAndroidTest`）验证存在 `DONE` 听写/翻译任务时重切分，旧代音频会被 `sweepRetiredPaths()` / `cleanup()` 回收，且活跃任务路径仍受保护。
- **阶段验收命令**：
  ```sh
  Android/gradlew -p Android :app:testDebugUnitTest --no-configuration-cache \
    --tests 'com.nanahoshi.audioplayer.dlsite.DlsiteCookieTest' \
    --tests 'com.nanahoshi.audioplayer.dlsite.DlsiteClientTest' \
    --tests 'com.nanahoshi.audioplayer.data.JaChapterSplitsTest' \
    --tests 'com.nanahoshi.audioplayer.ui.asmr.OnlineWorkProgressiveTest'
  ```

### 阶段二（P2 — DLsite / 在线详情 / 播放与下载批量语义）

- **包含项**：`M1`、`M2`、`M3`、`M4`、`M6`（可顺带合并同文件低优项 `L1`、`L2`、`L3`、`L4`）
- **涉及文件**：
  - `DlsiteClient.kt`（`M1`、`M2`、`L1`、`L3`）
  - `OnlineWorkViewModel.kt`（`M3`）、`OnlineWorkScreen.kt`（`L2`）、`PurchasesScreen.kt`（`L4`）
  - `BiliPlaybackDataSource.kt`（`M4`）
  - `DownloadCenter.kt`、`LibraryViewModel.kt`（`M6`）
- **测试补齐与回归**：
  - `DlsiteClientTest`：验证失败/取消的 `verifyLogin` 不破坏已有活跃会话的在途请求与 403/404 `failedSign` 重试；验证生产者读体取消时并发等待者正常重试成功。
  - `DlsitePageParseTest`：验证 `parseSignExpiresAtMs` 使用 `OffsetDateTime` 解析 `Z`、`+09:00` 与本地时间格式，且 `EDITION_WORKNO` 忽略 `RE`/`VE`/`BE`。
  - `OnlineWorkProgressiveTest`：验证用户在已入库子目录浏览期间，迟到 DLsite 响应不会清空 `libraryStack`。
  - 新增/补充单测：验证 `openAuthed` 透传 416 `DataSourceException`；验证「DLsite 完整包 + 1 条切分章节」混合批量下载成功入队且跳过切分章节，而单曲直下切分章节仍显式拒绝。
- **阶段验收命令**：
  ```sh
  Android/gradlew -p Android :app:testDebugUnitTest --no-configuration-cache \
    --tests 'com.nanahoshi.audioplayer.dlsite.*' \
    --tests 'com.nanahoshi.audioplayer.ui.asmr.*'
  ```

### 阶段三（P2 — JA 离线章节、播放刷新与听写/翻译并发）

- **包含项**：`M5`、`M7`、`M8`、`M9`（可顺带合并同模块低优项 `L5`、`L6`、`L7`、`L8`、`L9`）
- **涉及文件**：
  - `PlaybackService.kt`（`M5`）
  - `JapaneseAsmrClient.kt`、`DownloadJaWorkRunner.kt`（`M7`）；`JapaneseAsmrParse.kt`、`LibraryWorkImporter.kt`（`L5`）
  - `WhisperClient.kt`（`M8`、`L8`）、`WhisperJobRunner.kt`（`L9`）
  - `TranslateCenter.kt`（`M9`、`L7`）、`SubtitleOverlayStore.kt`、`SubtitleSource.kt`（`L6`）
- **测试补齐与回归**：
  - `PlaybackQueueRefreshTest`：覆盖 `japaneseasmr_chapter_splits` 路径变更触发刷新快照变化，以及 `retriedMediaId` 在恢复就绪后可再次自愈。
  - `JapaneseAsmrParseTest` / `JaChapterResolverTest`：覆盖旧版 `#basic-chapter-playlist` 经 `allowLegacy` 落库，以及双章节表歧义刷新不擦除 `japaneseasmr_media.chapters`。
  - `WhisperClientQwen3Test`：覆盖 `InflightCalls.cancel` 早于协程取消时抛出 `CancellationException` 而不写入 `REMOTE_UNKNOWN`/重试；覆盖非轮询端点的 404/410 错误映射。
  - 新增/补充 `TranslateCenter` 与覆盖层单测：验证 `sameTarget` 对 JA 稳定 URI 的对称去重；验证发布/删除新 JA overlay 后不复活旧 `track:<id>` 译文；验证旧版失败任务指纹一致时可正常重试。
- **阶段验收命令**：
  ```sh
  Android/gradlew -p Android :app:testDebugUnitTest --no-configuration-cache \
    --tests 'com.nanahoshi.audioplayer.playback.PlaybackQueueRefreshTest' \
    --tests 'com.nanahoshi.audioplayer.japaneseasmr.*' \
    --tests 'com.nanahoshi.audioplayer.data.WhisperClientQwen3Test' \
    --tests 'com.nanahoshi.audioplayer.data.SplitSubtitleIdentityTest'
  ```

### 阶段四（P3 — 可选无损衔接打磨与杂项收尾）

- **包含项**：`L-M1`、`L-M2`（按需选择是否本轮合入）以及 `L10`、`L11`
- **涉及文件**：
  - `Mp3ChapterSplitter.kt`、`Mp3ChapterSplitterTest.kt`（`L-M1`）
  - `M4aChapterSplitter.kt`、`M4aChapterSplitterTest.kt`（`L-M2`）
  - `Android/install.sh`（`L10`）、`Android/README.md`、`Android/.idea/misc.xml`（`L11`）
- **注意点**：
  - 若实施 `L-M1` / `L-M2`，需在模拟器上运行 `JaChapterSplitIntegrationAndroidTest`（用户授权后）并补充章首/章尾波形相关性校验，避免仅靠跳过前 150 ms 的旧断言掩盖回归。
- **全量最终验收命令**：
  ```sh
  Android/gradlew -p Android :app:compileDebugKotlin :app:lintDebug :app:testDebugUnitTest --no-configuration-cache
  ```
