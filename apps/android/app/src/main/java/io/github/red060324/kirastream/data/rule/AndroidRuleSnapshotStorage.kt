package io.github.red060324.kirastream.data.rule

import android.content.Context
import android.database.SQLException
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import io.github.red060324.kirastream.core.RuleStorageException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray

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
            val hash = (legacy ?: "").encodeToByteArray().sha256()
            val state = if (previous != null && previous.legacyHash == hash) previous else {
                val asset = if (legacy == null) try {
                    context.assets.open("rules.local.json").bufferedReader().use { it.readText() }
                } catch (_: java.io.FileNotFoundException) {
                    null
                } else {
                    null
                }
                val input = legacy ?: asset ?: "[]"
                val rules = KazumiRuleParser.parseMany(input)
                if (legacy != null) require(Json.parseToJsonElement(legacy).jsonArray.size == rules.size)
                require(rules.distinctBy { it.name.lowercase() }.size == rules.size)
                RuleSnapshot(rules.map { StoredRule(it) }, legacyHash = hash).also(::persist)
            }
            db.setTransactionSuccessful()
            return state
        } finally {
            db.endTransaction()
        }
    }
}

/**
 * Android SQLite + legacy SharedPreferences/asset persistence adapter for [KazumiRuleStore].
 * Preserves the exact `installed-rules.db` schema and read-only fallback behavior for existing users.
 */
class AndroidRuleSnapshotStorage(context: Context) : RuleSnapshotStorage {
    private val appContext = context.applicationContext
    private val db = RuleDatabase(appContext)

    override fun load(): RuleSnapshot = db.load(appContext)

    override fun loadFallbackSnapshot(): RuleSnapshot {
        val old = appContext.getSharedPreferences("kirastream_kazumi_rules", Context.MODE_PRIVATE)
            .getString("rules_json", null).orEmpty()
        return RuleSnapshot(KazumiRuleParser.parseMany(old).map { StoredRule(it) })
    }

    override fun persist(snapshot: RuleSnapshot) {
        try {
            db.persist(snapshot)
        } catch (e: SQLException) {
            throw RuleStorageException("保存规则失败", e)
        }
    }
}
