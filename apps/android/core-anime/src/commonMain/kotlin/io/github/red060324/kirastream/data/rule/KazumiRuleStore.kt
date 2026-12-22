package io.github.red060324.kirastream.data.rule

import io.github.red060324.kirastream.core.PlatformLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable

@Serializable
data class StoredRule(val rule: KazumiRule, val origin: String = "unknown", val revision: Long = 0)

@Serializable
data class RuleSnapshot(
    val rows: List<StoredRule> = emptyList(),
    val serial: Long = 0,
    val legacyHash: String = "",
    val clearedAt: Long = 0,
    val removedAt: Map<String, Long> = emptyMap(),
) {
    fun row(name: String): StoredRule? = rows.firstOrNull { it.rule.name == name }

    fun canApply(name: String, start: RuleSnapshot): Boolean =
        start.serial >= clearedAt && start.serial >= (removedAt[name] ?: 0L) && start.row(name) == row(name)

    fun merge(incoming: List<KazumiRule>, origin: String, allowReplace: Boolean): RuleSnapshot {
        require(incoming.isNotEmpty())
        val names = rows.associate { it.rule.name.lowercase() to it.rule.name }
        require(incoming.distinctBy { it.name.lowercase() }.size == incoming.size)
        val next = rows.associateByTo(linkedMapOf()) { it.rule.name }
        for (rule in incoming) {
            val existing = names[rule.name.lowercase()]
            require(existing == null || (allowReplace && existing == rule.name))
            if (existing != null && origin != "manual") {
                require((versionOrder(rule.version, next.getValue(existing).rule.version) ?: 0) > 0)
            }
            next[rule.name] = StoredRule(rule, origin, serial + 1)
        }
        return copy(
            rows = next.values.toList(),
            serial = serial + 1,
            removedAt = removedAt - incoming.map { it.name }.toSet(),
        )
    }
}

interface RuleSnapshotStorage {
    fun load(): RuleSnapshot
    fun loadFallbackSnapshot(): RuleSnapshot = RuleSnapshot()
    fun persist(snapshot: RuleSnapshot)
}

class KazumiRuleStore(private val storage: RuleSnapshotStorage) {
    private val lock = PlatformLock()
    private val initial = runCatching { storage.load() }
    val readOnly: Boolean = initial.isFailure
    private val current = MutableStateFlow(
        initial.getOrElse {
            runCatching { storage.loadFallbackSnapshot() }.getOrDefault(RuleSnapshot())
        },
    )
    val snapshots: StateFlow<RuleSnapshot> = current.asStateFlow()
    private val rules = MutableStateFlow(current.value.rows.map { it.rule })
    val rulesFlow: StateFlow<List<KazumiRule>> = rules.asStateFlow()

    fun getRules(): List<KazumiRule> = rules.value

    private fun writeLocked(next: RuleSnapshot) {
        check(!readOnly)
        storage.persist(next)
        current.value = next
        rules.value = next.rows.map { it.rule }
    }

    fun saveDownloaded(
        rule: KazumiRule,
        origin: String,
        start: RuleSnapshot,
        confirmed: Boolean = false,
        addOnly: Boolean = false,
    ) = lock.withLock {
        val before = current.value
        require(before.canApply(rule.name, start))
        val expected = start.row(rule.name)
        require(!addOnly || expected == null)
        require(expected == null || expected.origin == origin || confirmed)
        writeLocked(before.merge(listOf(rule), origin, expected != null))
    }

    fun saveManual(incoming: List<KazumiRule>, expectedSerial: Long, confirmed: Boolean) = lock.withLock {
        require(current.value.serial == expectedSerial)
        writeLocked(current.value.merge(incoming, "manual", confirmed))
    }

    // Compatibility for local callers. Replacements require an explicit UI decision.
    fun importFromRaw(rawInput: String): Int = importRules(KazumiRuleParser.parseMany(rawInput))

    fun importRules(incoming: List<KazumiRule>): Int = runCatching {
        saveManual(incoming, current.value.serial, false)
        incoming.size
    }.getOrDefault(0)

    fun removeRule(name: String) = lock.withLock {
        val before = current.value
        val revision = before.serial + 1
        writeLocked(
            before.copy(
                rows = before.rows.filterNot { it.rule.name == name },
                serial = revision,
                removedAt = before.removedAt + (name to revision),
            ),
        )
    }

    fun clearAll() = lock.withLock {
        val revision = current.value.serial + 1
        writeLocked(
            current.value.copy(
                rows = emptyList(),
                serial = revision,
                clearedAt = revision,
                removedAt = emptyMap(),
            ),
        )
    }
}
