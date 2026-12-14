package com.nanahoshi.audioplayer

import com.nanahoshi.audioplayer.text.resolveUserError
import com.nanahoshi.audioplayer.youtube.WebViewYouTubeSolver
import com.nanahoshi.audioplayer.youtube.YouTubeClient

import android.app.Application
import androidx.annotation.StringRes
import coil.EventListener
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.imageLoader
import coil.request.ImageRequest
import coil.request.SuccessResult
import com.nanahoshi.audioplayer.asmr.AsmrClient
import com.nanahoshi.audioplayer.bilibili.BilibiliClient
import com.nanahoshi.audioplayer.dlsite.DlsiteClient
import com.nanahoshi.audioplayer.dlsite.DlsitePurchaseCache
import com.nanahoshi.audioplayer.dlsite.RemotePreview
import com.nanahoshi.audioplayer.data.AppearancePreferences
import com.nanahoshi.audioplayer.data.CacheStore
import com.nanahoshi.audioplayer.data.CredentialStore
import com.nanahoshi.audioplayer.data.DEFAULT_CACHE_LIMIT_BYTES
import com.nanahoshi.audioplayer.data.DownloadCenter
import com.nanahoshi.audioplayer.data.ListeningProgressRepository
import com.nanahoshi.audioplayer.data.PrivacyPreferences
import com.nanahoshi.audioplayer.data.LibraryPreferences
import com.nanahoshi.audioplayer.data.TranslateCenter
import com.nanahoshi.audioplayer.data.WorkContextResolver
import com.nanahoshi.audioplayer.data.cleanupOrphanGeminiCache
import com.nanahoshi.audioplayer.data.WhisperCenter
import com.nanahoshi.audioplayer.data.LibraryRepository
import com.nanahoshi.audioplayer.data.JaChapterSplitCenter
import com.nanahoshi.audioplayer.data.OfflineWhisperModel
import com.nanahoshi.audioplayer.data.OfflineWhisperModelManager
import com.nanahoshi.audioplayer.data.StoredCatalog
import com.nanahoshi.audioplayer.data.SubtitleBindingStore
import com.nanahoshi.audioplayer.data.SubtitleTaskRequests
import com.nanahoshi.audioplayer.data.SubtitleTaskService
import com.nanahoshi.audioplayer.data.db.AppDatabase
import com.nanahoshi.audioplayer.data.db.DownloadStatus
import com.nanahoshi.audioplayer.playback.CurrentSubtitles
import com.nanahoshi.audioplayer.playback.PlayerClient
import com.nanahoshi.audioplayer.playback.SubtitleDisplayPreferences
import com.nanahoshi.audioplayer.playback.SubtitleSource
import com.nanahoshi.audioplayer.text.TextRef
import com.nanahoshi.audioplayer.text.resolve
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

class AppGraph(app: Application) {
    private val appContext = app.applicationContext
    val libraryOfflineOnly = MutableStateFlow(false)
    val libraryWithSubtitlesOnly = MutableStateFlow(false)
    val messages = MutableStateFlow<String?>(null)

    /** 资源化提示入口；解析后仍走现有的 Snackbar 通道。 */
    fun show(@StringRes id: Int, vararg args: Any) {
        messages.value = appContext.getString(id, *args)
    }

    fun show(text: TextRef) {
        messages.value = appContext.resolve(text)
    }

    internal fun showError(error: Throwable, @StringRes fallback: Int) {
        messages.value = appContext.resolveUserError(error, fallback)
    }

    internal fun launchGuarded(
        scope: CoroutineScope,
        @StringRes fallback: Int,
        onFinally: () -> Unit = {},
        block: suspend () -> Unit,
    ) = scope.launch {
        try {
            block()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            showError(error, fallback)
        } finally {
            onFinally()
        }
    }

    /** 迁移期保留原字符串，不改变现有行为。 */
    fun showRaw(text: String?) {
        messages.value = text
    }
    val remotePreview = MutableStateFlow<RemotePreview?>(null)
    /** 进程级共享 HTTP 根客户端；JA 使用独立连接池，见 [HttpRoots]。 */
    val httpRoot: OkHttpClient = com.nanahoshi.audioplayer.data.HttpRoots.shared
    val db = AppDatabase.create(app)
    val taskProgress = com.nanahoshi.audioplayer.data.TaskProgressCenter(db)
    val credentials = CredentialStore(app)
    val bilibili = BilibiliClient(credentials, httpRoot)
    val youtube = YouTubeClient(
        { credentials.youtubeCookie() }, WebViewYouTubeSolver(app),
        mediaHttp = httpRoot,
        diagnostics = { event ->
            android.util.Log.w("YouTubeTransfer", "stage=${event.stage} error=${event.errorTypes} http=${event.responseCode} bytes=${event.bytesRead}/${event.bytesTotal} elapsedMs=${event.elapsedMs}")
        },
    )
    val asmr = AsmrClient(httpRoot)
    internal val jaRefreshRequests = com.nanahoshi.audioplayer.japaneseasmr.JaRefreshRequests()
    val japaneseAsmr = com.nanahoshi.audioplayer.japaneseasmr.JapaneseAsmrClient()
    val dlsite = DlsiteClient(credentials, httpRoot, purchaseCache = DlsitePurchaseCache(app), diagnostics = { event ->
        android.util.Log.w(
            "DlsiteClient",
            "operation=${event.operation} host=${event.hostBucket} http=${event.statusCode} challenge=${event.challengeKind} error=${event.errorType} elapsedMs=${event.elapsedMs}",
        )
    })
    val contentResolver = com.nanahoshi.audioplayer.data.ContentIdentityResolver(app, db)
    val privacyPreferences = PrivacyPreferences(app)
    val listeningProgress = ListeningProgressRepository(db.history(), privacyPreferences)
    internal val pendingWorkDestination =
        java.util.concurrent.atomic.AtomicReference<com.nanahoshi.audioplayer.ui.library.InlineHitDestination.Work?>()
    val librarySort = LibraryPreferences(app)
    val appearance = AppearancePreferences(app)
    val cache = CacheStore(app) { app.imageLoader }
    val portableBackup = com.nanahoshi.audioplayer.data.PortableBackupRepository(app, db, contentResolver)
    val tempMedia = com.nanahoshi.audioplayer.data.TempMediaStore(app, cache, httpRoot, youtube, bilibili, asmr, dlsite)
    val jaChapterSplits = JaChapterSplitCenter(app, db)
    val library = LibraryRepository(app, db, bilibili, asmr, dlsite, japaneseAsmr, jaChapterSplits)
    init {
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            db.japaneseAsmr().covers().forEach(japaneseAsmr::registerImage)
        }
    }
    val biliCollections = com.nanahoshi.audioplayer.data.BiliCollectionRepository(app, db, bilibili)
    val biliImportRequests = com.nanahoshi.audioplayer.data.BiliImportRequests(
        { library.biliLibrary.mode(it) },
        { show(R.string.bili_import_choice_pending) },
    )
    val dlsiteDownloadRequests = com.nanahoshi.audioplayer.data.DlsiteDownloadRequests()
    internal val subtitleDisplay = SubtitleDisplayPreferences(app)
    val subtitles = SubtitleSource(app, db, bilibili, asmr, dlsite) { subtitleDisplay.crossSourceFallback.value }
    val subtitleBindings = SubtitleBindingStore(app, db, subtitles)
    init {
        library.onBindingsDetached = { detached, invalidate ->
            if (detached.isNotEmpty()) subtitleBindings.cleanupDetached(detached)
            else if (invalidate) subtitles.invalidate()
        }
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                subtitleBindings.cleanupOrphans()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                android.util.Log.w("SubtitleBindings", "Could not clean up unused subtitle copies", error)
            }
        }
    }
    val storedCatalog = StoredCatalog(app, db, subtitles, subtitleBindings)
    val downloads = DownloadCenter(app, db, asmr, dlsite, bilibili, youtube, library, subtitles,
        progress = taskProgress, subtitleBindings = subtitleBindings, http = httpRoot) { messages.value = it }
    internal val subtitleTaskRequests = SubtitleTaskRequests { SubtitleTaskService.start(app, it) }
    private val subtitleRecovery = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
        // 恢复失败不得使启动崩溃或让 recovery.join() 重抛；两段各自捕获，恢复失败不跳过中断登记。
        try {
            subtitles.recoverPublications()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w("SubtitleRecovery", "recover publications failed", error)
        }
        try {
            cleanupOrphanGeminiCache(app.cacheDir)
            com.nanahoshi.audioplayer.data.failInterruptedSubtitleWork(db, taskProgress)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            android.util.Log.w("SubtitleRecovery", "fail interrupted failed", error)
        }
        try {
            tempMedia.syncActiveJobProtections(db.whisper().activeLocalPaths())
            tempMedia.cleanup()
            cache.trimOnStart()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Do not trim if active paths could not be protected.
        }
    }
    private val workContextResolver = WorkContextResolver(db, dlsite, japaneseAsmr, asmr::cachedSourceId)
    val translator = TranslateCenter(
        app, db, credentials, subtitles, subtitleTaskRequests, subtitleRecovery, progress = taskProgress, http = httpRoot,
        workContextResolver = workContextResolver,
    ) { messages.value = it }
    internal val offlineWhisperModels = OfflineWhisperModel.entries.associateWith {
        OfflineWhisperModelManager(app.filesDir, it, httpRoot)
    }
    val whisper = WhisperCenter(
        app, db, credentials, downloads, translator, subtitles, offlineWhisperModels, subtitleTaskRequests, subtitleRecovery,
        subtitleBindings = subtitleBindings, http = httpRoot, workContextResolver = workContextResolver, cache = cache,
        tempMedia = tempMedia, onMessage = { messages.value = it },
    )
    private val subtitleScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private fun activeOffsetKey(): com.nanahoshi.audioplayer.playback.SubtitleOffsetKey? =
        currentSubtitles.state.value.forItem(currentSubtitles.selection.value.queueItemId)?.offsetKey

    internal val subtitleOffsets = com.nanahoshi.audioplayer.ui.components.subtitleOffsetWriter(
        subtitleScope, persist = { key, value -> subtitleBindings.persistOffset(key, value, ::activeOffsetKey) },
        onError = { show(R.string.player_offset_save_failed) },
    )
    internal val currentSubtitles = CurrentSubtitles(
        subtitleScope,
        library.observeQueue(),
        combine(
            whisper.observe().map { jobs ->
                jobs.filter { it.status == DownloadStatus.DONE }.map { it.id to it.translatedAt }
            }.distinctUntilChanged(),
            subtitles.revision,
            translator.updates,
            subtitleDisplay.crossSourceFallback,
            db.invalidationTracker.createFlow(
                // Binding changes signal subtitles.revision; offset writes have their own flow.
                "library_files", "dlsite_original_entries", "japaneseasmr_download_entries",
                "japaneseasmr_chapter_splits",
            ),
        ) { _, _, _, _, _ -> Unit },
        offsets = subtitleOffsets,
        observeOffset = { db.history().observeOffset(it.contentKey, it.subtitleSourceKey) },
        load = subtitles::load,
    )
    val bedtimeAnchorStore = com.nanahoshi.audioplayer.data.BedtimeAnchorStore(app)
    val player = PlayerClient(
        app, library, privacyPreferences, listeningProgress,
        bedtimeAnchorStore = bedtimeAnchorStore, contentResolver = contentResolver,
    ) { messages.value = it }
    val playbackTuning = player.tuningPreferences
    val bookmarks = com.nanahoshi.audioplayer.data.BookmarkRepository(db.history(), contentResolver, player, db)
    val hiddenEntries = player.hiddenEntries
    val subtitleSearch = com.nanahoshi.audioplayer.data.SubtitleSearchRepository(
        db, subtitles, contentResolver, player, hiddenEntries,
    )
    val collectionsRepository = com.nanahoshi.audioplayer.data.SystemCollectionRepository(
        db, privacyPreferences, contentResolver, player, bookmarks, library, hiddenEntries,
    )
    val searchHistory = com.nanahoshi.audioplayer.data.SearchHistoryRepository(db.history(), privacyPreferences)
    val pendingLibraryFolder = MutableStateFlow<PendingLibraryFolder?>(null)
    fun requestLibraryFolder(folderId: Long?) {
        pendingLibraryFolder.value = PendingLibraryFolder(System.nanoTime(), folderId)
    }
}

data class PendingLibraryFolder(val token: Long, val folderId: Long?)

class AudioPlayerApplication : Application(), ImageLoaderFactory {
    lateinit var graph: AppGraph
        private set

    override fun onCreate() {
        super.onCreate()
        graph = AppGraph(this)
    }

    override fun newImageLoader(): ImageLoader {
        val limit = if (::graph.isInitialized) graph.cache.limitBytes.value else DEFAULT_CACHE_LIMIT_BYTES
        val root = if (::graph.isInitialized) graph.httpRoot else com.nanahoshi.audioplayer.data.HttpRoots.shared
        val client = root.newBuilder().addInterceptor { chain ->
            val request = chain.request()
            val host = request.url.host
            val updated = when {
                ::graph.isInitialized && graph.japaneseAsmr.handlesImage(host) -> request.newBuilder()
                    .header("User-Agent", com.nanahoshi.audioplayer.japaneseasmr.JapaneseAsmrClient.USER_AGENT)
                    .header("Referer", com.nanahoshi.audioplayer.japaneseasmr.JapaneseAsmrClient.REFERER).build()
                host == "i.ytimg.com" || host.endsWith(".ytimg.com") -> request.newBuilder()
                    .header("User-Agent", YouTubeClient.WEB_AGENT)
                    .header("Referer", "https://www.youtube.com/").build()
                host.contains("hdslb") || host.contains("bilibili") ->
                    request.newBuilder().header("Referer", "https://www.bilibili.com").build()
                host.contains("dlsite") -> {
                    if (request.header("Referer") != null) {
                        request
                    } else {
                        request.newBuilder()
                            .header("User-Agent", DlsiteClient.USER_AGENT)
                            .header("Referer", DlsiteClient.STORE_REFERER)
                            .build()
                    }
                }
                else -> request.newBuilder()
                    .header("User-Agent", AsmrClient.USER_AGENT)
                    .header("Referer", AsmrClient.REFERER)
                    .build()
            }
            chain.proceed(updated)
        }.build()
        return ImageLoader.Builder(this)
            .okHttpClient(client)
            .diskCache(
                DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache"))
                    .maxSizeBytes(limit.coerceAtLeast(1L))
                    .build(),
            )
            .eventListener(object : EventListener {
                override fun onSuccess(request: ImageRequest, result: SuccessResult) {
                    if (::graph.isInitialized) graph.cache.onImageLoaded()
                }
            })
            .build()
    }
}

fun Application.graph(): AppGraph = (this as AudioPlayerApplication).graph
