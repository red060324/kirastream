package io.github.red060324.kirastream.data.rule

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Persists user-imported Kazumi-compatible rules and auto-loads optional gitignored
 * `assets/rules.local.json` on first launch when built locally by the developer.
 */
class KazumiRuleStore(private val context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val _rulesFlow = MutableStateFlow(loadInitialRules())
    val rulesFlow: StateFlow<List<KazumiRule>> = _rulesFlow.asStateFlow()

    fun getRules(): List<KazumiRule> = _rulesFlow.value

    fun importFromRaw(rawInput: String): Int {
        val incoming = KazumiRuleParser.parseMany(rawInput)
        return importRules(incoming)
    }

    fun importRules(incoming: List<KazumiRule>): Int {
        if (incoming.isEmpty()) return 0

        val merged = LinkedHashMap<String, KazumiRule>()
        _rulesFlow.value.forEach { merged[it.name] = it }
        incoming.forEach { merged[it.name] = it }

        val updated = merged.values.toList()
        saveRules(updated)
        return incoming.size
    }

    fun removeRule(name: String) {
        val updated = _rulesFlow.value.filterNot { it.name == name }
        saveRules(updated)
    }

    fun clearAll() {
        saveRules(emptyList())
    }

    private fun loadInitialRules(): List<KazumiRule> {
        val savedJson = prefs.getString(KEY_RULES_JSON, null)
        if (!savedJson.isNullOrBlank()) {
            return KazumiRuleParser.parseMany(savedJson)
        }
        // Optional developer-local asset excluded from Git via .gitignore
        val localAsset = runCatching {
            context.assets.open(LOCAL_RULES_ASSET).bufferedReader().use { it.readText() }
        }.getOrNull()
        if (!localAsset.isNullOrBlank()) {
            val parsed = KazumiRuleParser.parseMany(localAsset)
            if (parsed.isNotEmpty()) {
                prefs.edit().putString(KEY_RULES_JSON, KazumiRuleParser.encodeMany(parsed)).apply()
                return parsed
            }
        }
        return emptyList()
    }

    private fun saveRules(rules: List<KazumiRule>) {
        prefs.edit().putString(KEY_RULES_JSON, KazumiRuleParser.encodeMany(rules)).apply()
        _rulesFlow.value = rules
    }

    companion object {
        private const val PREFS_NAME = "kirastream_kazumi_rules"
        private const val KEY_RULES_JSON = "rules_json"
        private const val LOCAL_RULES_ASSET = "rules.local.json"
    }
}
