package io.github.red060324.kirastream.data.rule

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RuleUpdatesTest {
    private val url = RecommendedKazumiRules.DEFAULT_REPO_URL
    private val custom = "https://example.org/index.json"
    private val text = """{"name":"A","version":"1.10","baseURL":"https://example.org","searchURL":"s","searchList":"li","searchResult":"a","chapterResult":"a"}"""
    private val row = """{"name":"A","version":"1.10"}"""
    private val signed = row.dropLast(1) + ""","sha256":"${text.encodeToByteArray().sha256()}"}"""
    private val item = directory("[$signed]", url, false).items.single()
    private val rule = verifiedRule(text, item)

    @Test
    fun oldMirrorsCannotBypassDefaultPolicy() {
        for (source in listOf(url, RecommendedKazumiRules.DEFAULT_MIRROR_PREFIX + url)) {
            assertTrue(runCatching { directory("[$row]", source, true) }.isFailure)
            assertTrue(runCatching { directory("[$signed,${row.replace("A", "B")}]", source, true) }.isFailure)
        }
        assertNull(directory("[$row]", custom, true).items.single().sha256)
        assertNotEquals(item.sha256, (text + "\r\n").encodeToByteArray().sha256())
        assertEquals(sourceId(custom), sourceId("https://example.org"))
    }

    @Test
    fun malformedOrAmbiguousCatalogIsNotEmpty() {
        assertTrue(directory("[]", url, false).items.isEmpty())
        for (raw in listOf("oops", "{}", "[null]", "[$row,$row]", "[$row,${row.replace("A", "a")}]", """[{"name":"Test"}]""")) {
            assertTrue(runCatching { directory(raw, custom, true) }.isFailure, raw)
        }
    }

    @Test
    fun downloadCannotInstallUnselectedRules() {
        listOf(
            "[$text]",
            text.replace("1.10", "1.9"),
            text.replace("A", "B"),
            text.replace("chapterResult", "invalid"),
            text.dropLast(1) + ""","searchMode":"unsupported"}""",
        ).forEach {
            assertTrue(runCatching { verifiedRule(it, item) }.isFailure)
        }
    }

    @Test
    fun compareSegmentsWithoutOverflow() {
        assertEquals(0, versionOrder("1.10.0", "1.010"))
        assertTrue(versionOrder("1.10", "1.9")!! > 0)
        assertTrue(versionOrder("1.99999999999999999", "1.1")!! > 0)
        assertNull(versionOrder("1.beta", "1.0"))
    }

    @Test
    fun replacementPreservesOrderAndRejectsStaleOrConflictingNames() {
        val old = rule.copy(version = "1.9")
        val s = RuleSnapshot().merge(listOf(old, rule.copy(name = "B")), "other", false)
        assertTrue(runCatching { s.merge(listOf(rule), "new", false) }.isFailure)
        assertTrue(runCatching { s.merge(listOf(rule.copy(name = "a")), "new", true) }.isFailure)
        val next = s.merge(listOf(rule), "new", true)
        assertEquals(listOf("A", "B"), next.rows.map { it.rule.name })
        assertEquals(s.row("B"), next.row("B"))
        assertTrue(runCatching { next.merge(listOf(old), "new", true) }.isFailure)
        val manual = next.merge(listOf(rule.copy(searchURL = "different")), "manual", true)
        assertEquals("manual", manual.row("A")?.origin)
        assertNotEquals(next.row("A"), manual.row("A"))
    }

    @Test
    fun lateDownloadCannotUndoDeletionOrClear() {
        val initial = RuleSnapshot()
        val changed = initial.merge(listOf(rule), "manual", false)
        assertFalse(changed.canApply("A", initial))
        assertTrue(changed.canApply("B", initial))
        val removed = RuleSnapshot(serial = 2, removedAt = mapOf("A" to 2L))
        assertFalse(removed.canApply("A", initial))
        assertFalse(removed.canApply("A", changed))
        assertTrue(removed.canApply("A", removed))
        assertFalse(RuleSnapshot(serial = 3, clearedAt = 3).canApply("B", removed))
    }

    @Test
    fun optionalChallengeMetadataSurvivesInstallationWithoutAffectingValidation() {
        for (enabled in listOf(true, false)) {
            val config = buildJsonObject {
                put("enabled", enabled)
                put("captchaType", 2)
                put("captchaScript", "opaque fixture")
                put("future", buildJsonObject { put("key", 17) })
            }
            val raw = text.dropLast(1) + ""","antiCrawlerConfig":$config}"""
            val fresh = verifiedRule(raw, item)
            val installed = RuleSnapshot().merge(listOf(fresh), "fixture", false)
            val reloaded = Json.decodeFromString<RuleSnapshot>(Json.encodeToString(installed))
            val saved = KazumiRuleParser.encodeMany(reloaded.rows.map { it.rule })
            assertEquals(config, Json.parseToJsonElement(saved).jsonArray.single().jsonObject["antiCrawlerConfig"])
            assertTrue(runCatching { verifiedRule(raw, item.copy(name = "B")) }.isFailure)
            assertTrue(runCatching { verifiedRule(raw.replace("chapterResult", "invalid"), item) }.isFailure)
        }
    }
}
