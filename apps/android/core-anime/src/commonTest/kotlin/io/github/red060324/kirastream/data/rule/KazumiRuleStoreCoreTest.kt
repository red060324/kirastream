package io.github.red060324.kirastream.data.rule

import kotlinx.serialization.json.Json
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private class FakeRuleSnapshotStorage(
    private var snapshot: RuleSnapshot = RuleSnapshot(),
    private val failLoad: Boolean = false,
    private val fallback: RuleSnapshot = RuleSnapshot(),
) : RuleSnapshotStorage {
    var persistCalls: Int = 0
        private set

    override fun load(): RuleSnapshot {
        if (failLoad) error("corrupt db")
        return snapshot
    }

    override fun loadFallbackSnapshot(): RuleSnapshot = fallback

    override fun persist(snapshot: RuleSnapshot) {
        this.snapshot = snapshot
        persistCalls++
    }
}

class KazumiRuleStoreCoreTest {
    private val ruleV1 = KazumiRule(
        name = "DemoRule",
        version = "1.0",
        baseURL = "https://example.org",
        searchURL = "https://example.org/s?q=@keyword",
        searchList = "//li",
        searchResult = "//a",
        chapterResult = "//a",
    )
    private val ruleV2 = ruleV1.copy(version = "1.2")

    @Test
    fun enforcesWriteProtectionOriginConflictAddOnlyAndStaleSerial() {
        val v1514SnapshotJson = """
            {
              "rows": [
                {
                  "rule": {
                    "name": "DemoRule",
                    "version": "1.0",
                    "baseURL": "https://example.org",
                    "searchURL": "https://example.org/s?q=@keyword",
                    "searchList": "//li",
                    "searchResult": "//a",
                    "chapterResult": "//a"
                  },
                  "origin": "origin-a",
                  "revision": 1
                }
              ],
              "serial": 1,
              "legacyHash": "${"".encodeToByteArray().sha256()}",
              "clearedAt": 0,
              "removedAt": {}
            }
        """.trimIndent()
        val initial = Json.decodeFromString<RuleSnapshot>(v1514SnapshotJson)
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", initial.legacyHash)

        val storage = FakeRuleSnapshotStorage(initial)
        val store = KazumiRuleStore(storage)
        assertFalse(store.readOnly)
        assertEquals(listOf("DemoRule"), store.getRules().map { it.name })

        // Origin conflict without confirmation is rejected
        assertFailsWith<IllegalArgumentException> {
            store.saveDownloaded(ruleV2, origin = "origin-b", start = store.snapshots.value, confirmed = false)
        }
        assertEquals("1.0", store.getRules().single().version)

        // addOnly rejects existing rule even from same origin
        assertFailsWith<IllegalArgumentException> {
            store.saveDownloaded(ruleV2, origin = "origin-a", start = store.snapshots.value, confirmed = true, addOnly = true)
        }
        assertEquals("1.0", store.getRules().single().version)

        // Confirmed update succeeds and increments serial
        val staleSnap = store.snapshots.value
        store.saveDownloaded(ruleV2, origin = "origin-b", start = staleSnap, confirmed = true)
        assertEquals("1.2", store.getRules().single().version)
        assertEquals(2L, store.snapshots.value.serial)

        // Stale snapshot serial is rejected for both saveDownloaded and saveManual
        assertFailsWith<IllegalArgumentException> {
            store.saveDownloaded(ruleV2.copy(version = "1.3"), origin = "origin-b", start = staleSnap, confirmed = true)
        }
        assertFailsWith<IllegalArgumentException> {
            store.saveManual(listOf(ruleV2.copy(name = "Other")), expectedSerial = 1L, confirmed = false)
        }
        assertEquals(1, store.getRules().size)
        assertEquals("1.2", store.getRules().single().version)
    }

    @Test
    fun readOnlyModeLoadsFallbackAndBlocksAllWrites() {
        val fallbackSnap = RuleSnapshot(rows = listOf(StoredRule(ruleV1, origin = "legacy", revision = 0)))
        val storage = FakeRuleSnapshotStorage(failLoad = true, fallback = fallbackSnap)
        val store = KazumiRuleStore(storage)

        assertTrue(store.readOnly)
        assertEquals(listOf("DemoRule"), store.getRules().map { it.name })

        assertFailsWith<IllegalStateException> {
            store.saveManual(listOf(ruleV1.copy(name = "New")), expectedSerial = 0L, confirmed = false)
        }
        assertFailsWith<IllegalStateException> {
            store.removeRule("DemoRule")
        }
        assertFailsWith<IllegalStateException> {
            store.clearAll()
        }
        assertEquals(0, storage.persistCalls)
        assertEquals(listOf("DemoRule"), store.getRules().map { it.name })
    }
}
