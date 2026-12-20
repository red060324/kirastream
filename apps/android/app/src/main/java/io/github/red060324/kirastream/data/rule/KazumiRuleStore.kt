package io.github.red060324.kirastream.data.rule

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray

@Serializable
internal data class StoredRule(val rule: KazumiRule, val origin: String = "unknown", val revision: Long = 0)

@Serializable
internal data class RuleSnapshot(
    val rows: List<StoredRule> = emptyList(),
    val serial: Long = 0,
    val legacyHash: String = "",
    val clearedAt: Long = 0,
    val removedAt: Map<String, Long> = emptyMap(),
) {
    fun row(name: String) = rows.firstOrNull { it.rule.name == name }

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
        return copy(rows = next.values.toList(), serial = serial + 1, removedAt = removedAt - incoming.map { it.name }.toSet())
    }
}

private class RuleDatabase(context: Context) : SQLiteOpenHelper(context, "installed-rules.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE snapshot (id INTEGER PRIMARY KEY, payload TEXT NOT NULL)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = error("未知存储版本")

    fun persist(snapshot: RuleSnapshot) {
        val bytes = Json.encodeToString(snapshot)
        // A single SQLite statement atomically publishes rules and provenance.
        writableDatabase.execSQL("INSERT OR REPLACE INTO snapshot VALUES (1, ?)", arrayOf(bytes))
    }

    fun load(context: Context): RuleSnapshot {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val previous = db.rawQuery("SELECT payload FROM snapshot WHERE id=1", null).use {
                if (it.moveToFirst()) Json.decodeFromString<RuleSnapshot>(it.getString(0)) else null
            }
            val legacy = context.getSharedPreferences("kirastream_kazumi_rules", Context.MODE_PRIVATE)
                .getString("rules_json", null)
            val hash = (legacy ?: "").toByteArray().sha256()
            val state = if (previous != null && previous.legacyHash == hash) previous else {
                val asset = if (legacy == null) try {
                    context.assets.open("rules.local.json").bufferedReader().use { it.readText() }
                } catch (_: java.io.FileNotFoundException) { null } else null
                val input = legacy ?: asset ?: "[]"
                val rules = KazumiRuleParser.parseMany(input)
                if (legacy != null) require(Json.parseToJsonElement(legacy).jsonArray.size == rules.size)
                require(rules.distinctBy { it.name.lowercase() }.size == rules.size)
                RuleSnapshot(rules.map { StoredRule(it) }, legacyHash = hash).also(::persist)
            }
            db.setTransactionSuccessful()
            return state
        } finally { db.endTransaction() }
    }
}

class KazumiRuleStore(context: Context) {
    private val db = RuleDatabase(context.applicationContext)
    private val initial = runCatching { db.load(context) }
    val readOnly = initial.isFailure
    private val current = MutableStateFlow(initial.getOrElse {
        runCatching {
            val old = context.getSharedPreferences("kirastream_kazumi_rules", Context.MODE_PRIVATE)
                .getString("rules_json", null).orEmpty()
            RuleSnapshot(KazumiRuleParser.parseMany(old).map { StoredRule(it) })
        }.getOrDefault(RuleSnapshot())
    })
    internal val snapshots = current.asStateFlow()
    private val rules = MutableStateFlow(current.value.rows.map { it.rule })
    val rulesFlow = rules.asStateFlow()
    fun getRules() = rules.value

    @Synchronized
    private fun write(next: RuleSnapshot) {
        check(!readOnly)
        db.persist(next)
        current.value = next
        rules.value = next.rows.map { it.rule }
    }

    @Synchronized
    internal fun saveDownloaded(rule: KazumiRule, origin: String, start: RuleSnapshot, confirmed: Boolean = false, addOnly: Boolean = false) {
        val before = current.value
        require(before.canApply(rule.name, start))
        val expected = start.row(rule.name)
        require(!addOnly || expected == null)
        require(expected == null || expected.origin == origin || confirmed)
        write(before.merge(listOf(rule), origin, expected != null))
    }

    @Synchronized
    internal fun saveManual(incoming: List<KazumiRule>, expectedSerial: Long, confirmed: Boolean) {
        require(current.value.serial == expectedSerial)
        write(current.value.merge(incoming, "manual", confirmed))
    }

    // Compatibility for local callers. Replacements require an explicit UI decision.
    fun importFromRaw(rawInput: String) = importRules(KazumiRuleParser.parseMany(rawInput))
    fun importRules(incoming: List<KazumiRule>): Int = runCatching {
        saveManual(incoming, current.value.serial, false)
        incoming.size
    }.getOrDefault(0)

    @Synchronized
    fun removeRule(name: String) {
        val before = current.value
        val revision = before.serial + 1
        write(before.copy(rows = before.rows.filterNot { it.rule.name == name }, serial = revision,
            removedAt = before.removedAt + (name to revision)))
    }

    @Synchronized
    fun clearAll() {
        val revision = current.value.serial + 1
        write(current.value.copy(rows = emptyList(), serial = revision, clearedAt = revision, removedAt = emptyMap()))
    }
}
