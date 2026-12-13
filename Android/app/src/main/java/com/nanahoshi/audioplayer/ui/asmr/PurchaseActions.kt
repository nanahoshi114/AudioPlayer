package com.nanahoshi.audioplayer.ui.asmr

import androidx.compose.runtime.snapshotFlow
import com.nanahoshi.audioplayer.AppGraph
import com.nanahoshi.audioplayer.R
import com.nanahoshi.audioplayer.asmr.WorkFacts
import com.nanahoshi.audioplayer.data.*
import com.nanahoshi.audioplayer.data.db.DownloadStatus
import com.nanahoshi.audioplayer.dlsite.DlsitePurchase
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

enum class PurchaseFilter { ALL, NOT_IN_LIBRARY, NOT_DOWNLOADED }
enum class PurchaseAction { ADD, CACHE }

data class PurchaseStatus(val purchase: DlsitePurchase, val inLibrary: Boolean, val offlineReady: Boolean) {
    fun matches(filter: PurchaseFilter) = when (filter) {
        PurchaseFilter.ALL -> true
        PurchaseFilter.NOT_IN_LIBRARY -> !inLibrary
        PurchaseFilter.NOT_DOWNLOADED -> !offlineReady
    }
}

internal data class PurchaseIndex(val library: Set<String>, val offline: Set<String>) {
    fun status(item: DlsitePurchase): PurchaseStatus {
        val keys = WorkIds.candidates(item.workno)
        return PurchaseStatus(item, keys.any(library::contains), keys.any(offline::contains))
    }
}

internal fun purchasePlan(rows: List<PurchaseStatus>, selected: Set<String>, action: PurchaseAction) =
    rows.filter { row ->
        val item = row.purchase
        item.workno in selected && WorkIds.matches(item.workno) && item.workType.equals("SOU", true) &&
            if (action == PurchaseAction.ADD) !row.inLibrary else !row.offlineReady
    }.distinctBy { it.purchase.workno }

data class PurchaseBatchProgress(
    val running: Boolean = false,
    val total: Int = 0,
    val completed: Int = 0,
    val failed: Int = 0,
    val skipped: Int = 0,
)

class PurchaseActions internal constructor(
    private val graph: AppGraph, private val scope: CoroutineScope,
    visible: () -> List<DlsitePurchase>, private val all: () -> List<DlsitePurchase>,
) {
    val filter = MutableStateFlow(PurchaseFilter.ALL)
    val selected = MutableStateFlow<Set<String>>(emptySet())
    fun toggle(workno: String) = selected.update { if (workno in it) it - workno else it + workno }
    fun clear() { selected.value = emptySet() }
    private val index = combine(
        graph.library.observeAllFolders(), graph.db.dlsiteOriginals().observeEntries(),
        graph.downloads.observe().map { jobs ->
            jobs.filter { it.status == DownloadStatus.DONE && it.source == TrackSource.DLSITE.name }
        }.distinctUntilChanged(),
    ) { folders, entries, jobs ->
        val offline = entries.groupBy { it.workno }.filterValues { files ->
            files.any { it.kind == "AUDIO" } && isOriginalWorkIntact(files)
        }.keys.toMutableSet()
        jobs.forEach { job ->
            if (job.kind != "DLSITE_ARCHIVE" && LocalAudio.hasStoredCopy(graph.library.context, job.localPath)) {
                job.workKey?.let(offline::add)
            }
        }
        PurchaseIndex(folders.mapNotNull { it.asmrSourceId }.toSet(), offline)
    }.flowOn(Dispatchers.IO)
    val rows = combine(snapshotFlow(visible), index, filter) { items, local, mode ->
        items.map(local::status).filter { it.matches(mode) }
    }
    private var batch: Job? = null
    private val progress = MutableStateFlow(PurchaseBatchProgress())
    val batchProgress = progress.asStateFlow()
    val batchRunning = batchProgress.map { it.running }.distinctUntilChanged()

    fun execute(action: PurchaseAction) {
        if (batch?.isActive == true) return
        val ids = selected.value
        val items = all()
        val generation = graph.dlsite.committedSessionGeneration
        fun active() = graph.dlsite.committedSessionGeneration == generation && graph.dlsite.hasSession()
        progress.value = PurchaseBatchProgress(true, ids.size)
        batch = scope.launch {
            val local = index.first()
            val plan = purchasePlan(items.map(local::status), ids, action)
            var completed = 0
            var failed = 0
            var skipped = ids.size - plan.size
            for ((purchase, inLibrary) in plan) {
                if (!active()) break
                try {
                    val code = purchase.workno
                    if (!inLibrary) {
                        val tree = graph.dlsite.playTree(code, purchase.circle, purchase.coverUrl)
                        if (!active()) break
                        check(tree.isNotEmpty())
                        graph.library.saveOnlineWork(
                            WorkFacts(purchase.title, purchase.circle, purchase.vas, emptyList(), purchase.release, code),
                            purchase.coverUrl, null, tree, emptyList(), TrackSource.DLSITE,
                        )
                    }
                    if (!active()) break
                    if (action == PurchaseAction.CACHE && !graph.downloads.enqueueDlsiteArchive(code, purchase.title).added) {
                        skipped++
                        continue
                    }
                    if (!active()) break
                    completed++
                    selected.update { it - code }
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failed++
                } finally {
                    progress.value = PurchaseBatchProgress(true, ids.size, completed, failed, skipped)
                }
            }
            graph.show(R.string.purchase_batch_summary, completed, ids.size - completed - failed, failed)
        }.also { job ->
            job.invokeOnCompletion {
                progress.update { it.copy(running = false, skipped = it.total - it.completed - it.failed) }
            }
        }
    }
}
