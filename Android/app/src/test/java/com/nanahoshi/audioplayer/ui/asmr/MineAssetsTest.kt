package com.nanahoshi.audioplayer.ui.asmr

import org.junit.Assert.*
import org.junit.Test

class MineAssetsTest {
    @Test fun accountStatusDoesNotAssumeEveryCookieIsUsable() {
        assertEquals(AccountHealth.UNCONFIGURED, accountHealth(false, false))
        assertEquals(AccountHealth.EXPIRED, accountHealth(true, false))
        assertEquals(AccountHealth.EXPIRED, accountHealth(true, true, true))
        assertEquals(AccountHealth.HEALTHY, accountHealth(true, true))
        assertFalse(hasBiliSession(null))
        assertFalse(hasBiliSession("other=value"))
        assertTrue(hasBiliSession("fixture"))
    }

    @Test fun expiredAccountTargetsSettingsWithoutLosingOfflineAssets() {
        val state = MineAssetsState(AccountHealth.HEALTHY, 0, AccountHealth.HEALTHY, false, 1, 2, 3, 4, 5, 6, 7)
        assertFalse(state.needsAccountSettings)
        val expired = state.copy(dlsite = AccountHealth.EXPIRED, purchaseCount = null)
        assertTrue(expired.needsAccountSettings)
        assertEquals(6L, expired.storedBytes)
        assertEquals(7L, expired.cacheBytes)
    }
}
