package com.nanahoshi.audioplayer.dlsite

import android.content.Context
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException

@Serializable
internal data class DlsitePurchaseSnapshot(
    val version: Int = 1,
    val accountHash: String,
    val lastSyncSec: Long,
    val items: List<DlsitePurchase>,
    val ownedWorknos: List<String> = emptyList(),
)

internal class DlsitePurchaseCache(noBackupFilesDir: File) {
    constructor(context: Context) : this(context.applicationContext.noBackupFilesDir)

    private val file = File(noBackupFilesDir, "dlsite-cache/purchases-v1.json")
    private val json = Json { encodeDefaults = true }

    @Synchronized
    fun read(expectedAccountHash: String): DlsitePurchaseSnapshot? {
        if (!file.isFile) return null
        val snapshot = try {
            json.decodeFromString<DlsitePurchaseSnapshot>(file.readText())
        } catch (_: IOException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }
        if (snapshot?.version == 1 && snapshot.accountHash == expectedAccountHash) return snapshot
        clear()
        return null
    }

    @Synchronized
    fun write(snapshot: DlsitePurchaseSnapshot) {
        val dir = requireNotNull(file.parentFile)
        if (!dir.isDirectory && !dir.mkdirs() && !dir.isDirectory) {
            throw IOException("Unable to create DLsite purchase cache directory")
        }
        val temp = File.createTempFile("purchases-", ".tmp", dir)
        try {
            temp.writeText(json.encodeToString(snapshot))
            if (!temp.renameTo(file)) throw IOException("Unable to save DLsite purchase cache")
        } finally {
            temp.delete()
        }
    }

    @Synchronized
    fun clear() {
        file.delete()
    }
}
