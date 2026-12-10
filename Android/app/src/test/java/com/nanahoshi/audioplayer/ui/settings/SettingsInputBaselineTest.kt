package com.nanahoshi.audioplayer.ui.settings

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsInputBaselineTest {
    @Test
    fun detectsOnlyMeaningfulInputChanges() {
        val baseline = SettingsInputBaseline("address", "token")
        assertFalse(baseline.isModified("address", "token"))
        assertTrue(baseline.isModified("address/", "token"))
        assertTrue(baseline.isModified("address", "new-token"))
    }

    @Test
    fun switchingOptionKeyReportsModifiedUntilPersistedOptionOrSaved() {
        val persisted = SettingsInputBaseline("platform-a", "token-a", "model-a")
        // Switching dropdown to another configured option stays unsaved relative to persisted active option.
        assertTrue(persisted.isModified("platform-b", "token-b", "model-b"))
        // Switching back without edits matches the persisted option again.
        assertFalse(persisted.isModified("platform-a", "token-a", "model-a"))
        // Returning with a dirty draft still counts as modified.
        assertTrue(persisted.isModified("platform-a", "draft-token", "model-a"))
    }

    @Test
    fun toStringNeverExposesSavedCredentials() {
        assertFalse(SettingsInputBaseline("secret-token").toString().contains("secret-token"))
    }
}
