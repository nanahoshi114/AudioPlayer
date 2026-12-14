package com.nanahoshi.audioplayer.data

import org.junit.Assert.*
import org.junit.Test

class BedtimeAnchorStoreTest {
    private var persisted: String? = null
    private fun store() = BedtimeAnchorStore({ persisted }, { persisted = it })

    @Test fun survivesReloadAndDismissalUntilReplaced() {
        val store = store()
        store.markExpired(5)
        assertNull(store.anchor.value)
        store.recordStart("yt:abc", "yt:abc", 7, 99, "Title", null, 10)
        assertFalse(store.anchor.value!!.shouldShowBanner)
        store.markExpired(20)
        val restored = store()
        assertTrue(restored.anchor.value!!.shouldShowBanner)
        assertEquals(20L, restored.anchor.value!!.expiredAtMs)
        restored.dismissBanner()
        assertFalse(store().anchor.value!!.shouldShowBanner)
        restored.recordStart("yt:b", "yt:b", 8, -1, "B", "Artist", 30)
        assertEquals(BedtimeAnchor("yt:b", "yt:b", 8, 0, "B", "Artist", 30), store().anchor.value)
        restored.clear()
        assertNull(store().anchor.value)
    }

    @Test fun noRawLocatorsOrCredentialsEvenInKeys() {
        store().recordStart("local:content://private/item", "local:/sdcard/private", 1, 0,
            "https://example.invalid/private", "Bearer private")
        assertFalse(persisted!!.contains("private"))
        assertEquals(anchorKey("local:content://private/item"), store().anchor.value!!.contentKey)
        persisted = "bad"
        assertNull(store().anchor.value)
    }
}
