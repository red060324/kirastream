package io.github.red060324.kirastream.domain.policy

import io.github.red060324.kirastream.domain.model.EpisodeItem
import io.github.red060324.kirastream.domain.model.EpisodeLabel
import io.github.red060324.kirastream.domain.model.normalizedEpisodeName
import io.github.red060324.kirastream.domain.model.parseEpisodeLabel
import io.github.red060324.kirastream.domain.model.resolveEpisode

sealed interface RoadMatch {
    data object Unavailable : RoadMatch
    data class Same(val index: Int) : RoadMatch
    enum class Choose : RoadMatch { MISSING, DUPLICATE, UNCERTAIN }
}

fun nextPlayableRoad(current: Int, sizes: List<Int>): Int? {
    if (current !in sizes.indices) return null
    for (offset in 1 until sizes.size) {
        val index = (current + offset) % sizes.size
        if (sizes[index] > 0) return index
    }
    return null
}

// All three rule extractors use this exact spelling for missing titles. It is unsafe
// even if filtering or deduplication moved the row after its fallback name was made.
private val generatedTitle = Regex("""第 [1-9][0-9]* 话""")

// The history parser intentionally accepts a single leading number. For switching,
// also count explicit references elsewhere in the label, including a range's end.
// Unmarked digits in the subtitle (e.g. "Story 5" or "1080P") are not references.
private const val ordinal = """(?:第\s*|EP\.?\s*|#\s*)"""
private val episodeMarker = Regex(
    """(?i)(?:(SP|OVA|OAD|特别篇|特別篇|番外)\s*$ordinal?|$ordinal|([/、~～–—-])\s*)""" +
        """(\d+(?:\.\d+)?)(?!\d|\.\d|[pk])""",
)

private fun otherReferences(title: String, first: EpisodeLabel): Sequence<EpisodeLabel> = sequence {
    val text = title.trim()
    for (marker in episodeMarker.findAll(text)) {
        val start = marker.range.first
        if (start == 0 && first.number != null) continue
        if (start > 0 && text[start - 1].lowercaseChar() in 'a'..'z') continue
        val bare = marker.groupValues[2].isNotEmpty()
        val number = marker.groupValues[3].toDoubleOrNull() ?: continue
        if (bare && first.number == null) continue
        val special = if (bare) first.special else marker.groupValues[1].isNotEmpty()
        yield(EpisodeLabel(special, number, ""))
    }
}

/**
 * A key may be synthetic, and two rows with different labels may share a key.
 * Build one transient index for the selected kind. Never collapse playlist rows.
 */
fun matchRoadEpisode(
    subject: Long,
    catalog: List<EpisodeItem>,
    source: List<String>,
    current: Int,
    target: List<String>,
    checkActive: () -> Unit = {},
): RoadMatch {
    if (target.isEmpty()) return RoadMatch.Unavailable
    val uncertain = RoadMatch.Choose.UNCERTAIN
    val original = source.getOrNull(current) ?: return uncertain
    if (subject <= 0 || catalog.isEmpty() || generatedTitle.matches(original.trim())) return uncertain
    val from = resolveEpisode(subject, original, current, catalog)
    val item = from.episode ?: return uncertain
    if (item.bgmEpId <= 0 || from.key <= 0 || from.key >= 8_000_000_000_000_000L) return uncertain

    val special = item.episodeType != 0
    val numbers = mutableMapOf<Double, MutableList<Long>>()
    val names = mutableMapOf<String, MutableList<Long>>()
    var occurrences = 0
    catalog.forEach { ep ->
        checkActive()
        if (ep.bgmEpId == item.bgmEpId) occurrences++
        if ((ep.episodeType != 0) != special) return@forEach
        numbers.getOrPut(ep.epNumber) { mutableListOf() }.add(ep.bgmEpId)
        if (ep.sortNumber > 0 && ep.sortNumber != ep.epNumber) {
            numbers.getOrPut(ep.sortNumber) { mutableListOf() }.add(ep.bgmEpId)
        }
        val title = normalizedEpisodeName(ep.title)
        val translated = normalizedEpisodeName(ep.titleCn)
        if (title.isNotBlank()) names.getOrPut(title) { mutableListOf() }.add(ep.bgmEpId)
        if (translated.isNotBlank() && translated != title) {
            names.getOrPut(translated) { mutableListOf() }.add(ep.bgmEpId)
        }
    }
    if (occurrences != 1 || numbers[item.epNumber]?.size != 1 ||
        (item.sortNumber > 0 && numbers[item.sortNumber]?.size != 1)
    ) return uncertain

    val itemNames = setOf(normalizedEpisodeName(item.title), normalizedEpisodeName(item.titleCn)) - ""
    fun possible(label: EpisodeLabel) = label.special == special &&
        (label.number == item.epNumber ||
            (item.sortNumber > 0 && label.number == item.sortNumber) || label.name in itemNames)

    // Keep at most two rows. The second is proof of ambiguity, even when one title
    // was fabricated. Do not discard that row until after the uniqueness check.
    fun candidates(road: List<String>) = buildList<Int>(2) {
        for ((index, title) in road.withIndex()) {
            checkActive()
            val label = parseEpisodeLabel(title)
            if (!possible(label) && otherReferences(title, label).none(::possible)) continue
            add(index)
            if (size == 2) break
        }
    }

    if (candidates(source).singleOrNull() != current) return RoadMatch.Choose.DUPLICATE
    val matches = candidates(target)
    if (matches.isEmpty()) return RoadMatch.Choose.MISSING
    val index = matches.singleOrNull() ?: return RoadMatch.Choose.DUPLICATE
    val title = target[index]
    if (generatedTitle.matches(title.trim())) return uncertain
    for (value in listOf(original, title)) {
        val label = parseEpisodeLabel(value)
        if (otherReferences(value, label).any()) return uncertain
        if (label.number != null && numbers[label.number]?.singleOrNull() != item.bgmEpId) return uncertain
        val named = names[label.name]
        if (named != null && named.singleOrNull() != item.bgmEpId) return uncertain
    }
    checkActive()
    val to = resolveEpisode(subject, title, index, catalog)
    return if (to.episode == item && to.key == from.key) RoadMatch.Same(index) else uncertain
}
