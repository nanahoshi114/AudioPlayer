package com.nanahoshi.audioplayer.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class BedtimeAnchor(
    val contentKey: String,
    val workKey: String,
    val queueItemId: Long,
    val positionMs: Long,
    val titleSnapshot: String,
    val subtitleSnapshot: String?,
    val recordedAtMs: Long,
    val expiredAtMs: Long? = null,
    val bannerDismissed: Boolean = false,
) {
    val shouldShowBanner: Boolean get() = expiredAtMs != null && !bannerDismissed
}

// LOCAL identities contain the locator itself. Never persist it, even in the work key.
internal fun anchorKey(key: String): String =
    if (key.startsWith("local:") || safeSnapshot(key) != key) "digest:" + sha256Hex(key) else key

class BedtimeAnchorStore internal constructor(
    read: () -> String?,
    private val write: (String?) -> Unit,
) {
    constructor(context: Context) : this(
        { appPreferences(context, "bedtime_anchor_prefs").getString("anchor", null) },
        { appPreferences(context, "bedtime_anchor_prefs").edit().putString("anchor", it).apply() },
    )

    private val current = MutableStateFlow(read()?.let { runCatching { Json.decodeFromString<BedtimeAnchor>(it) }.getOrNull() })
    val anchor: StateFlow<BedtimeAnchor?> = current

    private fun save(value: BedtimeAnchor?) {
        write(value?.let { Json.encodeToString(it) })
        current.value = value
    }

    fun recordStart(
        contentKey: String, workKey: String, queueItemId: Long, positionMs: Long,
        titleSnapshot: String, subtitleSnapshot: String?, recordedAtMs: Long = System.currentTimeMillis(),
    ) = save(BedtimeAnchor(
        anchorKey(contentKey), anchorKey(workKey), queueItemId, positionMs.coerceAtLeast(0),
        safeSnapshot(titleSnapshot).orEmpty(), safeSnapshot(subtitleSnapshot), recordedAtMs,
    ))

    fun markExpired(nowMs: Long = System.currentTimeMillis()) {
        current.value?.let { save(it.copy(expiredAtMs = nowMs)) }
    }

    fun dismissBanner() {
        current.value?.let { save(it.copy(bannerDismissed = true)) }
    }

    fun clear() = save(null)
}
