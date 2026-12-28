package io.github.red060324.kirastream.domain.model

data class ResolvedEpisode(val key: Long, val episode: EpisodeItem?, val index: Int)

private val numbered = Regex("""(?i)^\s*(?:第\s*|EP\.?\s*|#)?(\d+(?:\.\d+)?)(?:[话話集]|[\s:：_-]|$)""")
private val extra = Regex("""(?i)^(SP|OVA|OAD|特别篇|特別篇|番外)""")
internal fun normalizedEpisodeName(value: String) = value.lowercase().filter { it.isLetterOrDigit() }

internal data class EpisodeLabel(val special: Boolean, val number: Double?, val name: String)

internal fun parseEpisodeLabel(title: String): EpisodeLabel {
    val special = extra.containsMatchIn(title.trim())
    val text = title.trim().replaceFirst(extra, "").trim()
    val number = numbered.find(text)?.groupValues?.get(1)?.toDoubleOrNull()
    val name = normalizedEpisodeName(text.replaceFirst(numbered, ""))
    return EpisodeLabel(special, number, name)
}

fun resolveEpisode(subject: Long, title: String, index: Int, episodes: List<EpisodeItem>): ResolvedEpisode {
    val (special, number, name) = parseEpisodeLabel(title)
    val candidates = episodes.filter { (it.episodeType != 0) == special }
    val named = if (name.isBlank()) emptyList() else candidates.filter {
        name == normalizedEpisodeName(it.title) || name == normalizedEpisodeName(it.titleCn)
    }
    val ep = if (number == null) named.singleOrNull() else {
        named.ifEmpty { candidates }.singleOrNull {
            it.epNumber == number || (it.sortNumber > 0 && it.sortNumber == number)
        }
    }
    val regular = ep?.epNumber ?: number
    val key = when {
        !special && regular != null && regular in 1.0..99.0 && regular % 1.0 == 0.0 &&
            (episodes.isEmpty() || (ep != null && candidates.count { it.epNumber == regular } == 1)) && (ep == null || ep.sortNumber == 0.0 || ep.sortNumber == regular) ->
            subject * 100L + regular.toLong()
        ep != null && subject in 1..69_999_999 && ep.bgmEpId in 1..99_999_999 ->
            1_000_000_000_000_000L + subject * 100_000_000L + ep.bgmEpId
        else -> {
            // Uncertain labels cannot safely pick an external pool.
            val token = "$subject|$title|$index".fold(17L) { acc, char -> 31 * acc + char.code }
            8_000_000_000_000_000L + (token.ushr(1) % 1_000_000_000_000_000L)
        }
    }
    return ResolvedEpisode(key, ep, index)
}

/** Only transfer a saved position if the playlist still identifies a single episode. */
fun resumeIndex(saved: String, labels: List<String>, subject: Long, episodes: List<EpisodeItem>): Int? {
    if (saved.isBlank()) return null
    val exact = labels.indices.filter { labels[it].trim() == saved.trim() }
    if (exact.isNotEmpty()) return exact.singleOrNull()
    val id = resolveEpisode(subject, saved, 0, episodes).episode?.bgmEpId ?: return null
    return labels.indices.singleOrNull {
        resolveEpisode(subject, labels[it], it, episodes).episode?.bgmEpId == id
    }
}
