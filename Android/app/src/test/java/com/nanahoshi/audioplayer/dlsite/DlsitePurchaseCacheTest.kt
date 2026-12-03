package com.nanahoshi.audioplayer.dlsite

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class DlsitePurchaseCacheTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun usesNoBackupDirectoryAndDistinguishesEmptyFromMissingOrAnotherAccount() {
        val noBackup = temp.newFolder("no_backup")
        val cache = DlsitePurchaseCache(noBackup)
        val path = File(noBackup, "dlsite-cache/purchases-v1.json")
        val snapshot = DlsitePurchaseSnapshot(accountHash = "account-a", lastSyncSec = 101, items = emptyList())
        assertNull(cache.read("account-a"))
        cache.write(snapshot)
        assertTrue(path.isFile)
        assertEquals(snapshot, cache.read("account-a"))
        assertEquals(listOf(path.name), path.parentFile!!.list()!!.toList())
        assertNull(cache.read("account-b"))
        assertFalse(path.exists())
        cache.write(snapshot)
        cache.clear()
        assertNull(cache.read("account-a"))
    }

    @Test fun deletesMalformedAndIncompatibleSnapshots() {
        val noBackup = temp.newFolder()
        val cache = DlsitePurchaseCache(noBackup)
        val path = File(noBackup, "dlsite-cache/purchases-v1.json")
        cache.write(DlsitePurchaseSnapshot(version = 2, accountHash = "test", lastSyncSec = 1, items = emptyList()))
        assertNull(cache.read("test"))
        assertFalse(path.exists())
        path.writeText("{broken")
        assertNull(cache.read("test"))
        assertFalse(path.exists())
    }

    @Test fun concurrentWritersPublishWholeSnapshotsAndCleanTheirTemporaryFiles() {
        val noBackup = temp.newFolder()
        val first = DlsitePurchaseCache(noBackup)
        val second = DlsitePurchaseCache(noBackup)
        val snapshots = (1L..20L).map { id ->
            DlsitePurchaseSnapshot(accountHash = "test", lastSyncSec = id, items = emptyList(), ownedWorknos = listOf("RJ000$id"))
        }
        val pool = Executors.newFixedThreadPool(4)
        try {
            snapshots.mapIndexed { index, snapshot ->
                pool.submit { (if (index % 2 == 0) first else second).write(snapshot) }
            }.forEach { it.get(5, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
        assertTrue(first.read("test") in snapshots)
        assertEquals(listOf("purchases-v1.json"), File(noBackup, "dlsite-cache").list()!!.toList())
    }

    @Test fun fingerprintIgnoresOrderAndCloudflareAndIncludesCookieScopes() {
        val noBackup = temp.newFolder()
        val fingerprint = DlsiteCookieStore.deserialize("second=bravo; first=alpha; cf_clearance=fixture").accountFingerprint()
        val reordered = DlsiteCookieStore.deserialize("first=alpha; cf_clearance=different; second=bravo").accountFingerprint()
        assertEquals(fingerprint, reordered)
        assertTrue(fingerprint.matches(Regex("[a-f0-9]{64}")))
        assertNotEquals(fingerprint, DlsiteCookieStore.deserialize("first=changed; second=bravo").accountFingerprint())
        val root = DlsiteCookieStore.fromWebCookies(mapOf("https://www.dlsite.com/" to "first=alpha"))
        val scoped = DlsiteCookieStore.fromWebCookies(mapOf("https://www.dlsite.com/girls/" to "first=alpha"))
        assertNotEquals(root.accountFingerprint(), scoped.accountFingerprint())
        DlsitePurchaseCache(noBackup).write(DlsitePurchaseSnapshot(accountHash = fingerprint, lastSyncSec = 1, items = emptyList()))
        val raw = File(noBackup, "dlsite-cache/purchases-v1.json").readText()
        assertTrue(fingerprint in raw)
        assertFalse(listOf("alpha", "bravo", "cf_clearance").any { it in raw })
    }
}
