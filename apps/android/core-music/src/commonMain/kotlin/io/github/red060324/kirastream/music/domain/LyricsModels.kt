package io.github.red060324.kirastream.music.domain

import kotlinx.serialization.Serializable

@Serializable
data class LyricsLine(
    val timeMs: Long,
    val text: String,
    val translation: String? = null,
)

@Serializable
data class LyricsDocument(
    val lines: List<LyricsLine> = emptyList(),
    val plainText: String? = null,
    val isInstrumental: Boolean = false,
    val sourceLabel: String = "",
) {
    val hasSyncedLines: Boolean
        get() = lines.isNotEmpty()

    fun activeLineIndexAt(positionMs: Long): Int {
        if (lines.isEmpty()) return -1
        val pos = positionMs.coerceAtLeast(0L)
        var low = 0
        var high = lines.lastIndex
        var ans = -1
        while (low <= high) {
            val mid = (low + high) ushr 1
            if (lines[mid].timeMs <= pos) {
                ans = mid
                low = mid + 1
            } else {
                high = mid - 1
            }
        }
        return ans
    }
}

object LrcParser {
    private val TIMESTAMP_REGEX = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")
    private val METADATA_TAG_REGEX = Regex("""^\[(?:ti|ar|al|by|offset|re|ve|length|id):.*]$""", RegexOption.IGNORE_CASE)

    fun parse(
        syncedLrc: String?,
        translatedLrc: String? = null,
        plainFallback: String? = null,
        isInstrumental: Boolean = false,
        sourceLabel: String = "",
    ): LyricsDocument {
        if (isInstrumental) {
            return LyricsDocument(
                lines = emptyList(),
                plainText = null,
                isInstrumental = true,
                sourceLabel = sourceLabel,
            )
        }
        val mainLines = parseSingleLrc(syncedLrc.orEmpty())
        val transLines = parseSingleLrc(translatedLrc.orEmpty())

        if (mainLines.isEmpty()) {
            val cleanedPlain = (plainFallback?.takeIf { it.isNotBlank() } ?: syncedLrc)
                ?.lines()
                ?.map { it.trim() }
                ?.filter { it.isNotEmpty() && !METADATA_TAG_REGEX.matches(it) }
                ?.joinToString("\n")
                ?.takeIf { it.isNotBlank() }
            return LyricsDocument(
                lines = emptyList(),
                plainText = cleanedPlain,
                isInstrumental = false,
                sourceLabel = sourceLabel,
            )
        }

        val merged = mergeMainAndTranslation(mainLines, transLines)
        return LyricsDocument(
            lines = merged,
            plainText = plainFallback?.trim()?.takeIf { it.isNotEmpty() },
            isInstrumental = false,
            sourceLabel = sourceLabel,
        )
    }

    private fun parseSingleLrc(raw: String): List<Pair<Long, String>> {
        if (raw.isBlank()) return emptyList()
        val entries = mutableListOf<Pair<Long, String>>()
        for (rawLine in raw.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || METADATA_TAG_REGEX.matches(line)) continue
            val matches = TIMESTAMP_REGEX.findAll(line).toList()
            if (matches.isEmpty()) continue
            val text = TIMESTAMP_REGEX.replace(line, "").trim()
            if (text.isEmpty()) continue
            for (m in matches) {
                val minutes = m.groupValues[1].toLongOrNull() ?: continue
                val seconds = m.groupValues[2].toLongOrNull() ?: continue
                val fracRaw = m.groupValues[3]
                val millis = when (fracRaw.length) {
                    0 -> 0L
                    1 -> (fracRaw.toLongOrNull() ?: 0L) * 100L
                    2 -> (fracRaw.toLongOrNull() ?: 0L) * 10L
                    else -> fracRaw.take(3).toLongOrNull() ?: 0L
                }
                val timeMs = minutes * 60_000L + seconds * 1_000L + millis
                entries += timeMs to text
            }
        }
        return entries.sortedBy { it.first }
    }

    private fun mergeMainAndTranslation(
        main: List<Pair<Long, String>>,
        translation: List<Pair<Long, String>>,
    ): List<LyricsLine> {
        // Group same-timestamp lines in main (many LRC files embed original + translation in one file)
        val groupedMain = linkedMapOf<Long, MutableList<String>>()
        for ((timeMs, text) in main) {
            groupedMain.getOrPut(timeMs) { mutableListOf() }.add(text)
        }

        val transByTime = linkedMapOf<Long, String>()
        for ((timeMs, text) in translation) {
            if (timeMs !in transByTime) {
                transByTime[timeMs] = text
            }
        }

        return groupedMain.entries.map { (timeMs, texts) ->
            val primary = texts.first()
            val inlineTrans = texts.drop(1).firstOrNull { it != primary }
            val externalTrans = transByTime[timeMs]
                ?: findNearestTranslation(timeMs, transByTime)
            val resolvedTrans = (externalTrans ?: inlineTrans)?.takeIf { it != primary }
            LyricsLine(
                timeMs = timeMs,
                text = primary,
                translation = resolvedTrans,
            )
        }.sortedBy { it.timeMs }
    }

    private fun findNearestTranslation(timeMs: Long, transByTime: Map<Long, String>): String? {
        if (transByTime.isEmpty()) return null
        var bestKey: Long? = null
        var bestDiff = Long.MAX_VALUE
        for (candidate in transByTime.keys) {
            val diff = kotlin.math.abs(candidate - timeMs)
            if (diff <= 120L && diff < bestDiff) {
                bestDiff = diff
                bestKey = candidate
            }
        }
        return bestKey?.let { transByTime[it] }
    }
}
