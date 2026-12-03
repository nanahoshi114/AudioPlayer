package com.nanahoshi.audioplayer.asmr

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkFactsTest {
    @Test
    fun legacyJsonKeepsExistingFieldsAndDefaultsIntros() {
        val legacy = """{"title":"Work","circle":"Circle","vas":["Cast"],"tags":["Tag"],"release":"2026-01-02","sourceId":"RJ01234567"}"""
        val facts = WorkFacts("Work", "Circle", listOf("Cast"), listOf("Tag"), "2026-01-02", "RJ01234567")
        assertEquals(facts, WorkFacts.fromJson(legacy))
        assertEquals(Json.parseToJsonElement(legacy), Json.parseToJsonElement(facts.toJson()))
        assertNull(WorkFacts.fromJson(null))
        assertNull(WorkFacts.fromJson("invalid"))

        val withIntros = facts.copy(asmrAvailable = true, shortIntro = "Short\nintro", fullIntro = "Full intro")
        assertEquals(withIntros, WorkFacts.fromJson(withIntros.toJson()))
        val shortOnly = Json.parseToJsonElement(withIntros.copy(fullIntro = " \n").toJson()).jsonObject
        assertTrue("shortIntro" in shortOnly)
        assertFalse("fullIntro" in shortOnly)
    }

    @Test
    fun fillMissingPreservesExistingValuesAndCombinesAvailability() {
        val full = WorkFacts("Title", "Circle", listOf("Cast"), listOf("Tag"), "Release", "RJ01234567", true, "Short", "Full")
        val blank = WorkFacts(" ", "", emptyList(), emptyList(), " \n", "", false, "", " ")
        assertEquals(full, blank.fillMissingFrom(full))
        assertEquals(full, full.fillMissingFrom(blank))
        assertEquals(blank, blank.fillMissingFrom(null))
        val partial = blank.copy(title = "Local", tags = listOf("Local tag"), fullIntro = "Local intro")
        assertEquals(
            full.copy(title = "Local", tags = listOf("Local tag"), fullIntro = "Local intro"),
            partial.fillMissingFrom(full),
        )
    }
}
