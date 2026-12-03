# Android 端 DLsite 搜索、已购同步、详情增强与多语言版本跳转实施计划

## 1. 目标说明

当前 Android 端已打通 DLsite 基础检索（仅 `maniax` 同人音声）、商品详情与图库、`chobit` 试听、WebView 与 Cookie 登录、已购全量读取、Play 优化文件播放/下载及原始压缩包下载解压。对照 [dlsite-api.md](../dlsite-api.md) 与 [asmr-one-api.md](../asmr-one-api.md)，仍存在以下体验与能力缺口：

1. **Play 凭证重复签名**：`download/sign/cookie` 返回的 `expires` 未被缓存复用，同作品连续播放、切歌、预览图/文本或并发下载时每次都会重新签名。
2. **搜索能力受限**：`DlsiteClient.search` 写死 `maniax` 站点，不支持女性向 `girls` 站点，未接入语言筛选（`options`）与 AI 排除（`options_not`）。
3. **已购列表缺乏缓存与筛选**：每次打开均以 `last=0` 全量重拉，且缺少本地搜索、仅音声过滤及购买时间排序。
4. **详情元数据与预告兜底不足**：未解析或展示文件格式/总容量、干净短简介与可折叠长简介；未接入 `/announce/` 预告页兜底。
5. **多语言版本与翻译子项跳转缺失**：`DlsiteClient` 与 `AsmrClient` 均未解析语言关联与翻译子项字段，详情页无法切换到同作品的其它已上架语言或识别语言聚合父项下的已购译者子项。

本计划在**不变更 Room `AppDatabase` v25 表结构、不破坏已有音频库曲目与字幕关联、严格遵守 [DESIGN.md](../../../DESIGN.md) 与 [AGENTS.md](../../../AGENTS.md) 安全红线**的前提下，分五个阶段补齐上述能力。

---

## 2. 已确认的设计决策

> [!IMPORTANT]
> 以下 4 项产品与交互决策已由用户拍板确认（均采用 **选项 A**），实施阶段直接按此执行：
>
> 1. **搜索双源协同（选项 A）**：切到女性向 `girls` 站点或开启「排除 AI」时，跳过 asmr.one 仅搜 DLsite，避免混入不支持对应过滤条件的 asmr.one 结果；语言筛选采用单选，能同步映射到 asmr.one `$lang:...$` 的语言继续双源并发搜索，不支持映射的语言（如 `KO_KR`、`NM` 语言不问）同样跳过 asmr.one 仅搜 DLsite；跳过 asmr.one 时同步跳过 `lookupCatalog` 补查，且将仅作用于 asmr.one 的「有字幕」开关置为禁用状态（保留原勾选状态，切回双源时自动恢复）。
> 2. **已购页默认过滤（选项 A）**：进入「已购买作品」默认开启「仅音声（`work_type == "SOU"`）」，顶部提供一键切换回全部类型；若账号仅购买了非音声作品导致过滤后为空，空态提供一键「显示全部作品」按钮，避免用户误以为已购为空。
> 3. **详情页多语言跳转导航栈（选项 A）**：在 [AppNavHost.kt](../../app/src/main/java/com/nanahoshi/audioplayer/AppNavHost.kt) 中保留 `navController.currentBackStackEntry?.id == entry.id` 防连点守卫，并使用 `popUpTo(entry.destination.id) { inclusive = true }` + `launchSingleTop = true` 以目标 RJ 号替换当前在线详情页，多次互切语言不堆叠返回栈，返回键直接回到上一级列表，且目标页获得全新 `NavBackStackEntry` 与干净的 `OnlineWorkViewModel`。
> 4. **详情页简介展示深度（选项 A）**：优先展示 `product.json` 的干净短简介 `intro_s`（兜底清洗后的网页 `<meta name="description">`）；若从作品页解析出完整长简介（新版 Nuxt `__NUXT_DATA__` 的 `introductions` 或旧版 `.work_parts_container`），在短简介下方提供默认折叠的「展开完整简介 / 收起简介」区域，展开动画遵守 `LocalReduceMotion`。

---

## 3. 整体数据流

```mermaid
flowchart TD
    subgraph P1["阶段一：Play 凭证缓存"]
        S1["playPlay / download / preview / playTree"] -->|"failedSign=null"| S2{"内存缓存命中且未临近 expires？"}
        S2 -->|"是"| S3["复用 directory 与 jarSnapshot"]
        S2 -->|"否 / 并发去重"| S4["GET download/sign/cookie?workno=..."]
        S4 -->|"解析 expires (提前60s, 上限15m)"| S5["写入内存缓存 (按 sessionGeneration 隔离)"]
        S3 & S5 -->|"媒体/ziptree 返回 403 或 404"| S6["携带 failedSign(generation, signId) 条件失效并重签一次"]
    end

    subgraph P2["阶段二：搜索多站点与筛选"]
        Q1["OnlineSearchViewModel"] -->|"无词/无筛选/默认排序/maniax"| Q2["asmr.one popular"]
        Q1 -->|"girls 或 excludeAi 或 仅DLsite语言"| Q3["仅调用 DlsiteClient.search(site, options, options_not)"]
        Q1 -->|"maniax 且 双源兼容条件"| Q4["并发 asmr.one search + DLsite search -> 合并 + lookupCatalog"]
    end

    subgraph P3["阶段三：已购增量同步与本地筛选"]
        B1["进入 PurchasesScreen"] --> B2["读取 noBackupFilesDir/dlsite-cache/purchases-v1.json 异步秒开"]
        B2 --> B3["GET content/count?last=lastSyncSec"]
        B3 -->|"user == 0"| B4["仅更新 lastSyncSec 与权威 owned"]
        B3 -->|"user > 0 或强制全量"| B5["content/sales + 分批并发 content/works -> 合并落盘并发布 owned"]
        B4 & B5 --> B6["本地过滤 (严格仅 SOU) + 关键字搜索 + 排序"]
    end

    subgraph P4P5["阶段四 & 五：详情增强与多语言跳转"]
        W1["OnlineWorkViewModel.load(sourceId)"] --> W2["并发: asmr.one loadWork + DLsite showcase + isPurchased"]
        W2 --> W3["DLsite showcase: product.json + 并发(workHtml + 单条 product/info/ajax[4s超时] + chobitEmbeds) -> 合并网页试听"]
        W3 --> W4["合并元数据: 格式/容量 + 短/长简介 + 已确认多语言 + translators"]
        W4 -->|"点击其他语言或译者子项"| W5["AppNavHost popUpTo(entry.destination.id, inclusive=true) 替换跳转"]
    end
```

---

## 4. 分阶段变更方案

### 阶段一：Play 凭证按 `expires` 短时缓存

#### [MODIFY] [DlsiteClient.kt](../../app/src/main/java/com/nanahoshi/audioplayer/dlsite/DlsiteClient.kt)

1. **注入可测时钟**：在 `DlsiteClient` 主构造（`internal constructor`）末尾增加带默认值的参数：
   ```kotlin
   private val clockMs: () -> Long = System::currentTimeMillis
   ```
2. **解析 `expires` 与安全边界**：在 `companion object` 新增纯函数：
   ```kotlin
   internal fun parseSignExpiresAtMs(element: JsonElement?, nowMs: Long): Long?
   ```
   - 兼容三种常见服务端格式（纯 JVM 实现，禁用 `org.json`）：
     - 整数或纯数字字符串：值 `>= 1_000_000_000_000L` 视为毫秒时间戳，否则乘以 `1000L` 视为秒级时间戳；
     - ISO-8601 字符串：通过 `java.time.Instant.parse` 解析；
     - `yyyy-MM-dd HH:mm:ss` 字符串：按 UTC / JST 显式格式化或保守回退（解析失败返回 `null`）。
   - 统一扣除 **60 秒提前缓冲**（`SIGN_EXPIRY_SAFETY_MARGIN_MS = 60_000L`），并将单次有效缓存时长钳制在 `(0, SIGN_MAX_TTL_MS]`（`SIGN_MAX_TTL_MS = 15 * 60_000L`）；若解析失败、缺失或扣除缓冲后已过期，返回 `null`（退化为不写入缓存，与现有每次请求重签语义一致）。
3. **纯内存缓存与并发去重**：
   - 新增私有条目与身份标识：
     ```kotlin
     private data class CachedPlaySign(
         val generation: Long,
         val signId: Long,
         val worknoKey: String,
         val directory: HttpUrl,
         val jarSnapshot: DlsiteCookieStore,
         val expiresAtMs: Long,
     )
     ```
     - `jarSnapshot` 保存整个临时签发 `signingSession.jar.snapshot()`，完整保留 HTTP 响应头 `Set-Cookie`（如 `Path=/signed/optimized/`）与 JSON `cookies` 及其原始域/路径作用域，避免缓存命中时丢失响应头 Cookie。
     - `SignedPlayFile` 与 `DownloadToken` 增加不可变的 `internal val sessionGeneration: Long = 0L` 与单调递增 `internal val signId: Long = 0L`（默认值为兼容现有单测构造）。
   - 缓存键为 `Pair(sessionGeneration, canonicalWorkno)`，容量上限 `32`（超出时淘汰最早过期或最久未访问项）。
   - **安全红线**：`CachedPlaySign` 仅保留在 `DlsiteClient` 内存 `signCache` 中，绝不回写 `activeJar`、`CredentialStore`、数据库或日志。
   - 新增 `inFlightSigns: MutableMap<Pair<Long, String>, CompletableDeferred<DownloadToken>>` 做同作品并发签名去重：生产协程必须在 `try/catch/finally` 中确保无论成功、失败还是协程取消都完成或取消 `deferred`，并在 `finally` 中**按对象引用相等（`===`）**移除 map 项；等待者若因生产者取消而被唤醒且自身仍 `isActive`，自动重新进入获取循环，不永久挂起。
   - `sign(workno: String, failedSign: SignedPlayFile? = null): DownloadToken`：
     - 先 `requireSession()` 取当前会话与 `key = canonicalWorkno(workno)`；
     - 若 `failedSign != null`：先校验 `failedSign.sessionGeneration == session.generation`，若不一致直接抛出 `loginExpired()`（禁止跨账号切换后沿用新账号重试旧请求）；随后在 `signLock` 内仅当现有缓存条目的 `signId == failedSign.signId` 时移除旧缓存（若其他协程已刷新出更新 `signId` 的未过期缓存，则直接复用该新缓存）；
     - 查 `signCache` 命中未过期（`entry.expiresAtMs > clockMs()`）条目时，以 `DlsiteCookieJar(entry.jarSnapshot)` 构造新的 `DownloadToken` 返回；
     - 未命中则挂起等待现有或新建的 `inFlightSigns` 任务（自然合并并发刷新与首次签名）；`signOnce` 解析 `root["expires"]` 后，若得到有效 `expiresAtMs`，在 `checkGeneration(session.generation)` 通过后写入 `signCache`。
   - 在 `verifyLogin()` 提交新会话以及 `logout()` 递增 `sessionGeneration` 时，同步清空 `signCache` 与清理旧 `inFlightSigns`。
4. **透传 `failedSign` 与 `playTree` 自动强刷**：
   - `signedPlayFile(workno: String, optimizedName: String, failedSign: SignedPlayFile? = null): SignedPlayFile`
   - `signedPlayFileBlocking(workno: String, optimizedName: String, failedSign: SignedPlayFile? = null): SignedPlayFile`
   - `playTree(input: String, artist: String?, coverUrl: String?)`：首次使用 `sign(workno, failedSign = null)`；当请求 `ziptree.json` 返回 `DlsiteException` 且 `statusCode in setOf(403, 404)`（且 `kind != DlsiteFailureKind.AUTH`）时，携带首次签发的临时 `SignedPlayFile(url = ..., sessionGeneration = token.sessionGeneration, signId = token.signId)` 重试 `sign` 并重新拉取 `ziptree.json` 一次。

#### [MODIFY] 媒体与外部预览重签调用点

- [BiliPlaybackDataSource.kt](../../app/src/main/java/com/nanahoshi/audioplayer/playback/BiliPlaybackDataSource.kt)（`openAuthed` 约 L369-L393）：`attempt == 0` 调用 `dlsite.signedPlayFileBlocking(workno, fileKey, failedSign = null)` 并暂存返回对象 `lastSigned`；捕获 `DlsiteMediaStatus` 为 `403` / `404` 进入 `attempt == 1` 时传 `failedSign = lastSigned`。
- [DownloadTransferOps.kt](../../app/src/main/java/com/nanahoshi/audioplayer/data/DownloadTransferOps.kt)（约 L133、L196、L548-L552）：`signedTrack(track: TrackEntity, failedSign: SignedPlayFile? = null)`，首次传 `null`，遇到 HTTP 403/404 重试分支传上次 `signed`。
- [ExternalFileSession.kt](../../app/src/main/java/com/nanahoshi/audioplayer/data/ExternalFileSession.kt)（约 L48、L96-L202）与 [FilePreviewScreen.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/library/FilePreviewScreen.kt)（约 L79）：
  - 将 `ExternalFileDownloader.sign` 签名改为 `suspend (workno: String, fileKey: String, failedSign: SignedPlayFile?) -> SignedPlayFile`，同步更新 `ExternalFileDownloadTest.kt`（从 L47 起）的签名桩函数；
  - `attempt == 0` 传 `null`，并将认证预览的一轮重试状态码（L182）从 `setOf(401, 403)` 扩展为 **`setOf(401, 403, 404)`**，重试时传入上次 `signed`；
  - 重定向请求构造（L172-L174）改为每跳调用 **`signed.cookieAt(url)`**，仅在结果非空时添加 `Cookie` 请求头（与 `dlsiteMediaClient` 保持一致，防止同主机跳转至签发路径之外时泄露 Cookie）。

---

### 阶段二：搜索支持女性向 `girls` 站点与语言 / AI 排除筛选

#### [MODIFY] [DlsiteClient.kt](../../app/src/main/java/com/nanahoshi/audioplayer/dlsite/DlsiteClient.kt)

1. 新增站点枚举：
   ```kotlin
   enum class DlsiteSearchSite(val pathSegment: String, val referer: String) {
       MANIAX("maniax", "https://www.dlsite.com/maniax/"),
       GIRLS("girls", "https://www.dlsite.com/girls/"),
   }
   ```
2. 扩展 `search` 签名（保留默认值以兼容既有测试）：
   ```kotlin
   suspend fun search(
       keyword: String,
       creator: String,
       genreIds: List<String>,
       allAges: Boolean,
       order: String,
       page: Int,
       site: DlsiteSearchSite = DlsiteSearchSite.MANIAX,
       options: List<String> = emptyList(),
       excludeOptions: List<String> = emptyList(),
   ): DlsitePage
   ```
   - 拼装路径片段：`options.forEachIndexed { index, opt -> parts += "options[$index]" to opt }` 与 `excludeOptions.forEachIndexed { index, opt -> parts += "options_not[$index]" to opt }`。
   - 请求目标：`https://www.dlsite.com/${site.pathSegment}/fsr/ajax/=/$path`，`referer = site.referer`。
   - `fillFromProducts(hits, site)` → `resolveCard(workno, site)` → `loadProduct(id, site)`：优先查 `https://www.dlsite.com/${site.pathSegment}/api/=/product.json?workno=...&locale=zh_CN`，若 `site != DlsiteSearchSite.MANIAX` 且返回空数组，回退查询 `maniax`；`pageCard(workno, site)` 优先查 `site.pathSegment`，再顺序回退 `"maniax"`、`"home"`。

#### [MODIFY] [OnlinePaging.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/asmr/OnlinePaging.kt) & [OnlineSearchNavigation.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/asmr/OnlineSearchNavigation.kt)

1. 在 `OnlinePaging.kt` 定义语言筛选项（基于 [dlsite-api.md](../dlsite-api.md) 与 [asmr-one-api.md](../asmr-one-api.md) 已实测/记录的代码）：
   ```kotlin
   enum class OnlineLanguageFilter(
       @param:StringRes val labelRes: Int,
       val dlsiteOption: String,
       val asmrLangToken: String?,
   ) {
       JPN(R.string.online_lang_jpn, "JPN", "JPN"),
       CHI_HANS(R.string.online_lang_chi_hans, "CHI_HANS", "CHI_HANS"),
       CHI_HANT(R.string.online_lang_chi_hant, "CHI_HANT", "CHI_HANT"),
       ENG(R.string.online_lang_eng, "ENG", "ENG"),
       KO_KR(R.string.online_lang_ko, "KO_KR", null),
       NO_LANGUAGE(R.string.online_lang_none, "NM", null),
   }
   ```
2. 在 `OnlineSearchNavigation.kt` 新增纯决策函数：
   ```kotlin
   internal fun shouldSkipAsmrSearch(
       site: DlsiteSearchSite,
       language: OnlineLanguageFilter?,
       excludeAi: Boolean,
   ): Boolean = site == DlsiteSearchSite.GIRLS ||
       excludeAi ||
       (language != null && language.asmrLangToken == null)
   ```
   - 当 `skipAsmr == true` 时，如果用户在无普通关键词的情况下只选了不在 `DlsiteGenres` 中的标签（原本会触发 `shouldSkipDlsiteSearch == true`），不让两路同时跳过：将未映射的标签名降级并入 DLsite `keyword`（或在无有效 DLsite 条件时直接提示空结果），避免页面停在假空白状态。

#### [MODIFY] [OnlineSearchViewModel.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/asmr/OnlineSearchViewModel.kt) & [OnlineSearchScreen.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/asmr/OnlineSearchScreen.kt)

1. `OnlineSearchViewModel` 新增状态与方法：
   - `var dlsiteSite by mutableStateOf(DlsiteSearchSite.MANIAX) private set`
   - `var language by mutableStateOf<OnlineLanguageFilter?>(null) private set`
   - `var excludeAi by mutableStateOf(false) private set`
   - `changeDlsiteSite(value)`、`changeLanguage(value)`、`changeExcludeAi(value)`：更新状态后立即调用 `reload()`（重置 `searchRevision`、`works`、两路分页器并回顶）。
   - 统一热门资格谓词：抽出 `fun canUsePopular(): Boolean = text.isBlank() && pieces.isEmpty() && !allAges && dlsiteSite == DlsiteSearchSite.MANIAX && language == null && !excludeAi`，并使 `fun usePopular(): Boolean = canUsePopular() && sort == null`。
   - `hasMore`：根据 `skipAsmr` 与 `skipDlsite` 分别判断 `asmrPaging.hasMore` / `dlsitePaging.hasMore`。
   - `keyword()`：若 `language?.asmrLangToken != null`，追加 `"\$lang:${language.asmrLangToken}\$"`。
   - 调用 `graph.dlsite.search(...)` 时显式传入：
     - `site = currentDlsiteSite`
     - `options = listOfNotNull(currentLanguage?.dlsiteOption)`
     - `excludeOptions = if (currentExcludeAi) listOf("AIG", "AIP") else emptyList()`（同时排除全 AI `AIG` 与部分 AI `AIP`）。
   - `runSearchPage(...)` 增加 `skipAsmr: Boolean = false` 参数：`skipAsmr == true` 时不启动 `fetchAsmr`，`markNewlyListed` 中传入 `asmrFailed = true`（跳过无效的 `lookupCatalog` 补查，保留纯 DLsite 卡片不额外标「asmr.one 未收录」误导用户）。
2. `WorkSearchScreen` UI 调整（严格遵循 [DESIGN.md](../../../DESIGN.md)）：
   - `SortMenu(showPopular = viewModel.canUsePopular(), ...)`（不再在 UI 层单独拼装布尔条件，保证菜单选项与 ViewModel 完全同源）。
   - 在现有横向可滚动筛选条（位于搜索框下方）保留 `FilterChip`（有字幕、全年龄）与 `SortMenu`，新增：
     - 站点选择 `DropdownFilterButton`（「同人 / 女性向」）；
     - 语言选择 `DropdownFilterButton`（「语言」/ 已选语言名）；
     - 「排除 AI」`FilterChip`。
   - 当 `skipAsmr == true` 时，「有字幕」`FilterChip` 传 `enabled = false`（视觉降对比并禁用点击，但不清掉用户之前的状态，切回 `maniax` 双源时自动恢复生效）。
   - 所有新增文案与无障碍描述统一写入 [strings_online.xml](../../app/src/main/res/values/strings_online.xml)。

---

### 阶段三：已购页过滤、搜索、排序与 `last` 增量同步

#### [NEW] [DlsitePurchaseCache.kt](../../app/src/main/java/com/nanahoshi/audioplayer/dlsite/DlsitePurchaseCache.kt)

- 存放路径：`File(context.applicationContext.noBackupFilesDir, "dlsite-cache/purchases-v1.json")`（放在 `noBackupFilesDir` 内，既不受「清理缓存」只清 `cacheDir` 影响，也不随 Android 自动云备份和设备迁移外泄已购记录）。
- 序列化模型：
  ```kotlin
  @Serializable
  internal data class DlsitePurchaseSnapshot(
      val version: Int = 1,
      val accountHash: String,
      val lastSyncSec: Long,
      val items: List<DlsitePurchase>,
      val ownedWorknos: List<String> = emptyList(),
  )
  ```
  - `ownedWorknos` 保存来自 `/api/v3/content/sales` 的权威规范编号集合（含 `/api/v3/content/works` 可能省略的已下架/特殊条目）。
- **隐私与原子性**：
  - `accountHash` 由 `DlsiteCookieStore.accountFingerprint()`（仅拼接非 Cloudflare cookie 的 `(name, domain, path, value)` 排序后做 SHA-256，复用 [Digests.kt](../../app/src/main/java/com/nanahoshi/audioplayer/data/Digests.kt)）生成，**绝不落盘明文 Cookie**。
  - `write` 使用唯一临时文件 `File.createTempFile("purchases-", ".tmp", dir)` 写入后再 `renameTo` 原子替换目标文件（避免并发共用同一 `.tmp` 路径）；`read(expectedAccountHash)` 在版本不符、`accountHash` 不匹配或 JSON 损坏时返回 `null` 并自动清除损坏文件。

#### [MODIFY] [DlsiteClient.kt](../../app/src/main/java/com/nanahoshi/audioplayer/dlsite/DlsiteClient.kt) & [AppGraph.kt](../../app/src/main/java/com/nanahoshi/audioplayer/AppGraph.kt)

1. 扩展 `DlsitePurchase` 为 `@Serializable` 数据类（全部新增字段带默认空串，保持向后兼容）：
   ```kotlin
   @Serializable
   data class DlsitePurchase(
       val workno: String,
       val title: String,
       val circle: String,
       val vas: List<String>,
       val coverUrl: String?,
       val release: String,
       val workType: String = "",
       val salesDate: String = "",
       val upgradeDate: String = "",
       val ageCategory: String = "",
   )
   ```
   - `parsePurchase(item, fallbackSalesDate)`: 补充读取 `work_type`、`sales_date`（为空则回退 `sales` 接口返回的 `sales_date`）、`upgrade_date`、`age_category`（均统一提取日期部分或保留原规范时间串用于排序）。
2. `DlsiteClient` 构造新增可选参数 `private val purchaseCache: DlsitePurchaseCache? = null`（在 [AppGraph.kt](../../app/src/main/java/com/nanahoshi/audioplayer/AppGraph.kt#L111) 注入），并增加 `private val purchaseSyncMutex = Mutex()` 串行化所有已购同步。
3. 升级 `purchaseCount(session, last: Long = 0L)` 与 `sales(session, last: Long = 0L)`：
   - `purchaseCount` 解析 `user`、`page_limit`、`concurrency`（仅当 `response.code == 200 && user >= 0` 时有效），同时读取 HTTP 响应头 `Date`（`response.headers.getInstant("Date")?.toEpochMilli()`）作为可信服务端基准时间；
   - `sales` 返回 `List<SaleRecord(workno, salesDate)>`。
4. 新增 `internal suspend fun cachedPurchasesSnapshot(): DlsitePurchaseSnapshot?`：
   - 在 `Dispatchers.IO` 读取匹配当前会话 `accountHash` 的快照并**直接返回**（区分未缓存 `null` 与合法空快照 `items = emptyList()`）；
   - **严禁将磁盘缓存提前写入内存 `owned`**，确保在网络校验完成前 `salesIds()` 仍保持「未知」并在详情页按权威状态核对，不因过期缓存误禁用 Play 或漏掉新购译者子项。
5. 升级 `suspend fun purchases(forceFull: Boolean = false): List<DlsitePurchase>`：
   - 整个过程持有 `purchaseSyncMutex` 串行执行，并在**持锁后重读本地快照**，避免后发起的增量同步覆盖更早结束的全量同步；
   - 游标基准时间优先取本次 `purchaseCount` 响应头 `Date` 并减去 **60 秒**重叠缓冲，无 `Date` 头时回退 `(clockMs() / 1000L - 60L).coerceAtLeast(0L)`；**不使用 `maxOf(snapshot.lastSyncSec, nextSyncSec)`**，直接采用本次可信同步基准，防止偶发本机时钟超前把游标永久锁在未来（用户亦可通过「全量重新同步」立即恢复）。
   - 若 `!forceFull` 且本地缓存 `snapshot` 存在且 `snapshot.lastSyncSec > 0L`：
     1. 请求 `purchaseCount(session, snapshot.lastSyncSec)`；
     2. 若 `count.user == 0L`：无新购作品，仅推进 `lastSyncSec = nextSyncSec`、持锁落盘并把权威 `snapshot.ownedWorknos`（非空且覆盖旧集合）发布至内存 `owned`，直接返回 `snapshot.items`；
     3. 若 `count.user > 0L`：请求 `sales(session, snapshot.lastSyncSec)`，若返回为空则视作异常响应直接抛错（**不推进游标**）；否则按每批 `100` 个 RJ 号通过 `Semaphore((count.concurrency ?: 2).coerceIn(1, 4))` 并发请求 `/api/v3/content/works`，任一批次失败直接抛错（**不落盘、不推进游标**）；成功取得全部批次后，将新增 `sales` 编号并入 `ownedWorknos`，并将解析出的 `DlsitePurchase` 与旧列表按 `canonicalWorkno` 合并（尊重 `/works` 合法省略已下架条目，不为此卡死游标），更新 `lastSyncSec = nextSyncSec` 并落盘。
   - 若无本地缓存或 `forceFull == true`：传 `last = 0L` 全量拉取（同样要求 `count.user > 0L` 时 `sales` 非空及全部分批 `/works` 成功才提交，绝不落盘半成品全量替换），整表覆盖本地缓存并发布全部 `/sales` 编号至内存 `owned`。
   - **提交原子性与登出竞态防卫**：在 `sessionLock`（与 `logout()` / `verifyLogin()` 互斥）内执行 `checkGeneration(session.generation)` 后再发布 `owned` 与执行缓存文件 `renameTo`；`logout()` 与换号 `verifyLogin()` 同样在 `sessionLock` 内清理 `purchaseCache`，彻底防止登出瞬间旧写入复活快照。

#### [MODIFY] [PurchasesScreen.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/asmr/PurchasesScreen.kt)

1. 新增排序枚举 `enum class PurchaseSort(@param:StringRes val labelRes: Int)`：
   - `SALES_DATE_DESC`（购买时间，新→旧，默认）
   - `RELEASE_DESC`（发售日，新→旧）
   - `UPGRADE_DESC`（更新时间，新→旧）
   - `TITLE_ASC`（标题 A→Z）
2. `PurchasesViewModel` 改造：
   - 新增状态：`query`（默认 `""`）、`audioOnly`（默认 `true`，选项 A）、`sort`（默认 `PurchaseSort.SALES_DATE_DESC`）、`syncing`（后台增量刷新中，不遮蔽已有缓存列表）。
   - `init` 时若已登录：先在协程的 `Dispatchers.IO` 上异步调用 `cachedPurchasesSnapshot()`（不阻塞主线程），仅当返回非 `null` 快照时立即回填 `allPurchases` 并置 `loading = false`，同时无缝触发后台 `reload(forceFull = false)`；`reload()` 取消前一个在飞 `syncJob` 后再启动新任务。
   - 派生计算 `visiblePurchases`：
     - 若 `audioOnly` 为 `true`：严格仅保留 `workType.equals("SOU", ignoreCase = true)`（不放行空/未知 `workType`，需要时点「全部」查看）；
     - 若 `query.isNotBlank()`：大小写不敏感匹配 `title`、`workno`、`circle`、`vas`；
     - 按 `sort` 排序（空日期排到末尾）。
3. `PurchasesScreen` UI（遵循 [DESIGN.md](../../../DESIGN.md)）：
   - `AppTopBar` 保留「刷新」按钮（增量同步）并增加 `MoreVert` 溢出菜单「全量重新同步」（触发 `reload(forceFull = true)`）。
   - 有缓存且 `syncing == true` 时，在顶栏下方展示 `RoundedProgress(progress = null)`（`6.dp` 高度，`99.dp` 圆角），不阻塞列表滑动与点击。
   - 列表上方固定/紧凑放置胶囊形搜索框（`RoundedCornerShape(28.dp)`，带清除按钮）及横向筛选行（`FilterChip`「仅音声」 + `DropdownFilterButton` 排序）。
   - 区分三种空态：账号本身未购买 / 仅音声过滤后为空（提供一键「显示全部作品」）/ 搜索无结果（提供一键「清空搜索」）。
   - `WorkCard` 的 `extraBadges` 展示购买日期（`salesDate` 前 10 位 `YYYY-MM-DD`），当非 `SOU` 且 `workType` 非空时追加类型代码徽章。

---

### 阶段四：详情页补齐作品简介、文件容量/格式与预告页兜底

#### [MODIFY] [DlsiteClient.kt](../../app/src/main/java/com/nanahoshi/audioplayer/dlsite/DlsiteClient.kt)

1. 扩展 `DlsiteShowcase`（新增字段全部提供默认值）：
   ```kotlin
   data class DlsiteShowcase(
       val workno: String,
       val title: String,
       val circle: String,
       val vas: List<String>,
       val tags: List<String>,
       val release: String,
       val coverUrl: String?,
       val siteId: String,
       val gallery: List<String>,
       val trials: List<RemotePlayable>,
       val fileType: String = "",
       val fileTypeSpecial: String = "",
       val contentsFileSizeBytes: Long = 0L,
       val shortIntro: String = "",
       val fullIntro: String = "",
       val isAnnounce: Boolean = false,
   )
   ```
2. `productFields(item)` 增读：
   - `file_type`、`file_type_special`
   - `contents_file_size`（取 `Long`，`< 0` 钳制为 `0L`）
   - `intro_s`（**仅读 `intro_s`，不回退 `intro`**，确保 `intro_s` 缺失时按选项 A 走清洗后的网页 `<meta name="description">`）；`intro` 仅在网页未能抓到长简介时可作为 `fullIntro` 的末级兜底。
3. `workHtml(site: String, workno: String)` 升级返回 `WorkHtmlPage(val html: String, val siteId: String, val isAnnounce: Boolean, val failure: DlsiteException? = null)`：
   - 候选站点 `val sites = listOf(site, "maniax", "home", "girls").distinct()`；
   - 第一轮按 `sites` 请求 `https://www.dlsite.com/$name/work/=/product_id/$workno.html/?locale=zh_CN`：命中 HTTP 200 立即返回 `isAnnounce = false`；**若遇到 `DlsiteException` 为 Cloudflare 验证页或网络/401/403 拒绝（非 404），立即中止循环并把异常记入 `WorkHtmlPage.failure` 返回（不直接向外抛异常）**，仅 `404` 继续下一个站点；
   - 若所有 `/work/` 均 404，第二轮按 `sites` 请求 `https://www.dlsite.com/$name/announce/=/product_id/$workno.html/?locale=zh_CN`，命中返回 `isAnnounce = true`，非 404 错误同样记录 `failure` 返回；
   - 在 `showcase()` 中：当 `product != null` 时保留仅含商品数据的 `DlsiteShowcase` 正常渲染，不被网页 403/网络错误冲掉；仅当 `product == null && html.isBlank()` 时抛出 `htmlResult.failure`（若无则抛 `dlsite_error_work_missing`）。
4. 新增纯 HTML/Nuxt 解析函数（位于 `companion object`，供 `DlsitePageParseTest` 单测）：
   - `internal fun parseMetaDescription(html: String): String`：提取 `<meta name="description">`，裁掉从 `「DLsite` 开始的商城固定宣传尾注。
   - `internal fun parseFullIntro(html: String): String`：
     - 优先解码 `<script id="__NUXT_DATA__">` 中的 `introductions` 数组（编写带环/深度上限 `maxDepth = 8` 的通用 `NuxtDataDecoder` 工具，同时供阶段五复用）：拼接每段 `title` 与 `body[].intro`，把 `<br>` / `<br />` 转成换行后用 Jsoup 清洗为纯文本；
     - 回退旧版 HTML `.work_parts_container`（提取段落纯文本）。
   - 在 `showcase` 中：`shortIntro = product?.shortIntro?.ifBlank { null } ?: parseMetaDescription(html)`；`fullIntro` 若与 `shortIntro` 完全相同则置空，避免界面重复显示同一段话。
   - 当 `product == null`（例如仅在预告页存在的作品）且 `html` 非空时，同步补充 `<meta property="og:title">` 与 `__NUXT_DATA__` 兜底标题、社团、短简介与 `isAnnounce`。

#### [MODIFY] [WorkHeader.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/components/WorkHeader.kt) & [OnlineWorkViewModel.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/asmr/OnlineWorkViewModel.kt) & [OnlineWorkScreen.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/asmr/OnlineWorkScreen.kt)

1. `OnlineWorkProgressiveState` 新增 `fileType`、`fileTypeSpecial`、`contentsFileSizeBytes`、`shortIntro`、`fullIntro`、`isAnnounce`，并在 **`resetForLoad()` 中全部重置**。
2. `WorkHeader` 增加可选参数：
   - `isAnnounce: Boolean = false`：为 `true` 时在编号/已购/发售日徽章行追加「预告」`LabelBadge`（使用 `MaterialTheme.colorScheme.secondary`）。
   - `fileSummary: String = ""`：在 `OnlineWorkViewModel` 中由 `fileType`（或 `fileTypeSpecial`）与 `ByteSizeFormatter.format(contentsFileSizeBytes)` 拼接（如 `WAV · 2.1 GB`）；**当 `contentsFileSizeBytes <= 0L` 时仅保留 `fileType`（不显示 `0 B`），避免多语言聚合父项误导用户**。在 `WorkHeader` 元数据行用 `IconLabel` 展示。
3. [OnlineWorkScreen.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/asmr/OnlineWorkScreen.kt)：
   - `dlsiteWorkUrl(sourceId, site, isAnnounce)`：根据 `isAnnounce` 拼接 `/announce/=/product_id/` 或 `/work/=/product_id/`。
   - 新增 `WorkIntroBlock(shortIntro: String, fullIntro: String)`（位于 `header` 中语言版本区之后、`GalleryBlock` 之前）：
     - 任一非空时渲染 `SectionHeader`「作品简介」；
     - 展示 `shortIntro`（`MaterialTheme.typography.bodyMedium`，`onSurfaceVariant`）；
     - 若 `fullIntro` 非空，下方提供 `TextButton`（「展开完整简介」 / 「收起简介」，满足 `>= 48.dp` 触控高度），展开内容置于 `Surface(color = MaterialTheme.colorScheme.surfaceContainer, shape = MaterialTheme.shapes.medium)`，使用 `AnimatedVisibility` 并在 `LocalReduceMotion.current` 为真时退化为 `EnterTransition.None` / `ExitTransition.None`。

---

### 阶段五：多语言版本与翻译子项跳转

#### [MODIFY] [DlsiteClient.kt](../../app/src/main/java/com/nanahoshi/audioplayer/dlsite/DlsiteClient.kt)

1. `DlsiteOperation` 新增 `AJAX_INFO`。
2. 新增数据模型：
   ```kotlin
   data class DlsiteLanguageEdition(
       val workno: String,
       val lang: String,
       val label: String,
       val dlCount: Int? = null,
   )

   data class DlsiteTranslatorEdition(
       val workno: String,
       val makerName: String,
       val lang: String,
   )

   data class DlsiteTranslationInfo(
       val isOriginal: Boolean = false,
       val isParent: Boolean = false,
       val isChild: Boolean = false,
       val originalWorkno: String? = null,
       val parentWorkno: String? = null,
       val childWorknos: List<String> = emptyList(),
       val lang: String? = null,
   )
   ```
   `DlsiteShowcase` 新增带默认值字段：`languageEditions: List<DlsiteLanguageEdition> = emptyList()`、`translators: List<DlsiteTranslatorEdition> = emptyList()`、`translationInfo: DlsiteTranslationInfo? = null`。
3. 新增单条 `productInfoAjax(site: String, workno: String)`：
   - 请求 `GET https://www.dlsite.com/$site/product/info/ajax?product_id=${encode(workno)}&locale=zh_CN`（**严格单条请求，不可逗号批量**，因批量查询实测不返回 `dl_count_items`）。
   - 解析 `root[workno]`（大小写兼容匹配）：
     - `dl_count_items`：按 `display_order` 升序排列，提取 `workno`、`lang`、`display_label`（空则取 `label`）、`dl_count`；
     - `translation_info`：映射为 `DlsiteTranslationInfo`；
     - `translators`：仅保留 `on_sale == 1 || is_sale == true` 的在售子项，提取 `product_id`（优先 `workno`）、`maker_name`、`translation_info.lang`。
4. 新增网页兜底解析 `internal fun parseWebLanguageEditions(html: String): List<DlsiteLanguageEdition>`：
   - 优先解析 `.c-workEdition .c-workEdition__list a.c-workEdition__item--language`（从 `href` 正则提取 `product_id/([A-Z]{2}\d+)`，名称取 `.c-workEdition__itemLabel`）；
   - 回退使用共用的 `NuxtDataDecoder` 从 `<script id="__NUXT_DATA__">` 读取已过滤的 `language_editions`（`product_id`、`display_label`、`lang[0]`）。
5. 在 `showcase(input)` 中：
   - 第一步并发执行三路互不依赖的请求：`workHtml(site, workno)`、`withTimeoutOrNull(4_000L) { productInfoAjax(site, lookup) }`（4 秒短超时，防止可选 AJAX 接口慢响应拉长 `showcase()` 从而阻塞后续 Play 文件树加载），以及不依赖 HTML 的 `chobitEmbeds(lookup)` 试听发现；
   - 待 `workHtml` 返回后，再将网页内 `CHOBIT_EMBED` 链接与 `trialsOf(html, ...)` 合并入试听列表（同时保留 `chobit` 接口试听与网页内嵌试听，不丢失网页独有试听）；
   - `languageEditions` 优先采用 `ajax?.languageEditions`，为空时回退 `parseWebLanguageEditions(htmlResult.html)`；**严格禁止读取 `product.json` 的未过滤 `language_editions`**，以免把 404 占位号展示给用户。

#### [MODIFY] [AsmrClient.kt](../../app/src/main/java/com/nanahoshi/audioplayer/asmr/AsmrClient.kt)

1. 新增数据模型：
   ```kotlin
   data class AsmrLanguageEdition(
       val workno: String,
       val lang: String,
       val label: String,
       val inDb: Boolean,
   )
   ```
   `AsmrWork` 新增带默认值字段：`languageEditions: List<AsmrLanguageEdition> = emptyList()`、`originalWorkno: String? = null`、`translationLang: String? = null`。
2. `workInfo(input)` 增读：
   - `other_language_editions_in_db`（每项 `workno`、`lang`、`label`，标 `inDb = true`）；
   - `original_workno` 与 `translation_info.lang`（可按需记录未收录的 `language_editions` 作诊断但不作可跳转选项）。

#### [MODIFY] [OnlineWorkViewModel.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/asmr/OnlineWorkViewModel.kt) & [OnlineWorkScreen.kt](../../app/src/main/java/com/nanahoshi/audioplayer/ui/asmr/OnlineWorkScreen.kt) & [AppNavHost.kt](../../app/src/main/java/com/nanahoshi/audioplayer/AppNavHost.kt)

1. 新增 UI 展示模型：
   ```kotlin
   data class WorkLanguageOption(
       val workno: String,
       val lang: String,
       val label: String,
       val isCurrent: Boolean,
       val inAsmrDb: Boolean,
       val purchased: Boolean,
   )

   data class WorkTranslatorOption(
       val workno: String,
       val makerName: String,
       val isCurrent: Boolean,
       val purchased: Boolean,
   )
   ```
2. 抽出纯合并函数 `mergeWorkLanguageEditions(...)`：
   - **主集合**：以 DLsite 已上架列表（`dlsiteShowcase.languageEditions`）为基准；
   - **双源补充**：仅补充 asmr.one `other_language_editions_in_db`（即 `inDb == true`，站内确有收录且可访问的语言版），按 `DlsiteClient.canonicalWorkno` 去重并补标 `inAsmrDb = true`；**严禁在 DLsite 无返回时把未确认的 `inDb == false` 占位号当作可点击芯片展示**；
   - **当前项高亮**：满足 `canonicalWorkno(option.workno) == canonicalWorkno(currentWorkno)`，或当 `dlsiteTranslationInfo?.isChild == true` 时同时匹配 `canonicalWorkno(dlsiteTranslationInfo.parentWorkno)`；
   - **已购标记**：对每个候选语言号用 `graph.dlsite.cachedPurchased(option.workno)`（以及父项下的已知在售译者子项）标注 `purchased`。
3. **语言聚合父项与译者子项的已购识别闭环**：
   - 当 `dlsiteShowcase.translators` 非空（当前处于如 `RJ01701070` 这样的语言聚合父项）时，在 `dlsiteTask` 内利用已有的 `isPurchased`（一次 `sales` 缓存读取，不新增重复网络请求）顺带核对每个在售译者子项是否已购；
   - 生成 `translatorOptions`：若某个译者子项已购而当前父项本身未购，在芯片上明确标出「已购」，点击该译者芯片直接替换跳转到该子项 RJ 页（如 `RJ01741000`），即可正常读取 Play 文件树、播放在线音频、下载完整原始包及入库（严格保持父项与子项各自的独立 RJ 身份）。
4. **替换式路由（选项 A）**：
   - [AppNavHost.kt](../../app/src/main/java/com/nanahoshi/audioplayer/AppNavHost.kt#L203) 给 `OnlineWorkScreen` 增加 `onSwitchWork: (String) -> Unit` 回调（以 `entry.destination.id` 作为 `popUpTo` 目标以确保替换当前节点而非字符串路由匹配失效）：
     ```kotlin
     onSwitchWork = { targetId ->
         if (navController.currentBackStackEntry?.id == entry.id) {
             navController.navigate(Routes.onlineWork(targetId)) {
                 popUpTo(entry.destination.id) { inclusive = true }
                 launchSingleTop = true
             }
         }
     }
     ```
5. **`LanguageEditionsBlock` UI（遵循 [DESIGN.md](../../../DESIGN.md)）**：
   - 在 `OnlineWorkScreen` 的 `header` 内、`WorkHeader` 之后、`WorkIntroBlock` 之前，仅当 **`languageOptions.any { !it.isCurrent } || translatorOptions.isNotEmpty()`** 时渲染（确保当只有 asmr.one 返回单个备选语言且未重复列出当前作时依然显示切换按钮）：
   - 语言版本行：横向 `LazyRow`（`contentPadding = PaddingValues(horizontal = 16.dp)`，`horizontalArrangement = Arrangement.spacedBy(8.dp)`），使用 `FilterChip` 展示语言名称与状态标记（当前语言 `selected = true`、点击非当前项触发 `onSwitchWork(option.workno)`）；
   - 译者子项行（仅 `translatorOptions.isNotEmpty()` 时显示）：横向 `LazyRow` 芯片展示译者社团名（带「已购」高亮徽章），点击触发 `onSwitchWork(translator.workno)`。

---

## 5. 测试与验证方案

### 5.1 单元测试矩阵（全 JVM 跑通，禁用 Android `org.json`）

| 测试文件 | 覆盖重点 |
| --- | --- |
| [DlsiteClientTest.kt](../../app/src/test/java/com/nanahoshi/audioplayer/dlsite/DlsiteClientTest.kt) | 1. Play 签名缓存命中（含 HTTP `Set-Cookie` 路径作用域完整保留）、提前 60s 过期、上限 15m 钳制、并发 `CompletableDeferred` 去重及生产协程取消后等待者恢复、按 `signId` 条件失效与跨账号 `loginExpired`、`logout` / 换号清缓存、`playTree` 403/404 自动强刷一次；<br>2. `search` 支持 `GIRLS` 站点路径与 `Referer`、`options` / `options_not`（同时验证 `AIG`/`AIP`）编码及 `maniax` 回退；<br>3. `purchases` `last` 增量同步（HTTP `Date` 游标无 `maxOf`、`user == 0` 仅推进时间戳并发布权威 `owned`、`count > 0 && sales.isEmpty()` 不推游标、`user > 0` 合并、全量替换、重叠同步与登出竞态不污染缓存）；<br>4. `productInfoAjax` 单条解析与 4s 超时降级、`translators` 在售过滤、不阻断 `showcase`；<br>5. `workHtml` `/work/` → `/announce/` 兜底，遇到 Cloudflare 403 立即停止且 `product.json` 成功时仍保留商品资料；`chobit` 网页试听与 `chobitEmbeds` 合并。 |
| `ExternalFileDownloadTest.kt` | 1. 适配 3 参数 `sign(workno, fileKey, failedSign)` 签名桩函数；<br>2. 验证 `404`（与 `401`/`403`）触发一次认证预览重签；<br>3. 验证同主机跨路径与跨主机重定向均走 `signed.cookieAt(url)`，且匿名预览不签名。 |
| [DlsitePageParseTest.kt](../../app/src/test/java/com/nanahoshi/audioplayer/dlsite/DlsitePageParseTest.kt) | 1. `parseSignExpiresAtMs` 秒/毫秒/ISO-8601/越界处理；<br>2. `parseMetaDescription` 裁掉商城固定宣传尾注，且 `intro_s` 为空但含 `intro` 时优先取清洗后的 `<meta name="description">`；<br>3. `parseFullIntro` 解码 `__NUXT_DATA__` `introductions`、`<br>` 换行及旧版 `.work_parts_container` 回退；<br>4. `parseWebLanguageEditions` 解析 `.c-workEdition__item--language` 与 `__NUXT_DATA__`；<br>5. `productFields` 提取 `file_type`、`contents_file_size`、`intro_s`。 |
| `DlsitePurchaseCacheTest.kt`（新建） | 1. `noBackupFilesDir` 路径与唯一 `.tmp` 原子读写、`accountHash` 隔离、`null` 与空列表快照区分；<br>2. 损坏 JSON 或版本不匹配容错清理；<br>3. 账号指纹不泄露明文 Cookie。 |
| [OnlineSearchNavigationTest.kt](../../app/src/test/java/com/nanahoshi/audioplayer/ui/asmr/OnlineSearchNavigationTest.kt) & [OnlineSearchMergeTest.kt](../../app/src/test/java/com/nanahoshi/audioplayer/ui/asmr/OnlineSearchMergeTest.kt) | 1. 选项 A 下 `shouldSkipAsmrSearch`（`GIRLS` / `excludeAi` / `KO_KR` / `NM`）；<br>2. `excludeAi` 绑定 `AIG` + `AIP`，且 `canUsePopular()` 统一控制 `SortMenu.showPopular`；<br>3. 跳过 asmr.one 时不触发 `fetchAsmr` 与 `lookupCatalog`；<br>4. 未映射标签与仅 DLsite 条件组合时不产生双源同跳过死区。 |
| [OnlineWorkProgressiveTest.kt](../../app/src/test/java/com/nanahoshi/audioplayer/ui/asmr/OnlineWorkProgressiveTest.kt) & 路由/已购测试 | 1. `resetForLoad()` 清空简介、格式、容量、预告标记及语言/译者状态；<br>2. `mergeWorkLanguageEditions` 双源合并（过滤未确认 `inDb == false`）、单个 `isCurrent == false` 备选语言正常渲染、译者子项反推高亮父语言；<br>3. 聚合父项识别已购译者子项；<br>4. `PurchasesViewModel` `audioOnly = true` 严格仅保留 `SOU`（过滤空/未知 `workType`）且异步读缓存不闪现空态；<br>5. `AppNavHost` `list -> A -> B -> A -> Back` 替换导航栈与新 `NavBackStackEntry` 验证。 |

### 5.2 构建与静态检查命令

```sh
cd Android
export GRADLE_USER_HOME="$HOME/.gradle"
./gradlew :app:compileDebugKotlin --no-configuration-cache
./gradlew :app:lintDebug --no-configuration-cache
./gradlew :app:testDebugUnitTest --no-configuration-cache
```

### 5.3 文档同步清单

全部实现并验证通过后，按 [AGENTS.md](../../../AGENTS.md) 要求同步更新：
- [Android/docs/dlsite-api.md](../dlsite-api.md)「播放器的调用方式」
- [Android/docs/asmr-one-api.md](../asmr-one-api.md)「播放器的调用方式」（补充 `language_editions`、`other_language_editions_in_db`、`$lang:...$` 搜索映射与跳过规则）
- [Android/README.md](../../README.md)（功能概览与变更点同步）

---

## 6. 风险与边界说明

1. **DLsite 前端 Nuxt 结构演进风险**：`__NUXT_DATA__` 索引引用结构与 `.c-workEdition` 类名依赖网站当前模板；所有网页端解析均做深度/空值防卫且失败不影响基础展示与 Play 播放。
2. **`product/info/ajax` 限流与单条限制**：为拿到 `dl_count_items` 只能单条请求，不可合并批量；因此必须与 `workHtml` / `chobitOf` 并发执行并允许其单独降级失败，防止拉慢详情开页速度。
3. **聚合父项与子项边界**：如 `RJ01701070` 类语言聚合父项自身在 `product.json` 中 `contents` 为空且 `on_sale = 0`，真实文件归属于译者子项 `RJ01741000`。本次计划在 UI 中明确引导切换至在售译者子项进行操作，不跨越合并不同 RJ 号的音频库根目录。
4. **真机待验证项**：WebView 实际登录 Cookie 对 `girls` 站点与 `product/info/ajax` 的真机表现、以及已购语言聚合父项与子项在 DLsite Play 签发接口上的实际返回值需在真机联调确认。
