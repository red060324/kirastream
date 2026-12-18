package io.github.red060324.kirastream.domain.model

data class ResolvedEpisode(val key: Long, val episode: EpisodeItem?, val index: Int)

private val numbered = Regex("""(?i)^\s*(?:第\s*|EP\.?\s*|#)?(\d+(?:\.\d+)?)(?:[话話集]|[\s:：_-]|$)""")
private val extra = Regex("""(?i)^(SP|OVA|OAD|特别篇|特別篇|番外)""")
private fun normalized(value: String) = value.lowercase().filter { it.isLetterOrDigit() }

fun resolveEpisode(subject: Long, title: String, index: Int, episodes: List<EpisodeItem>): ResolvedEpisode {
    val special = extra.containsMatchIn(title.trim())
    val text = title.trim().replaceFirst(extra, "").trim()
    val number = numbered.find(text)?.groupValues?.get(1)?.toDoubleOrNull()
    val name = normalized(text.replaceFirst(numbered, ""))
    val candidates = episodes.filter { (it.episodeType != 0) == special }
    val named = if (name.isBlank()) emptyList() else candidates.filter {
        name == normalized(it.title) || name == normalized(it.titleCn)
    }
    val ep = named.singleOrNull() ?: (named.ifEmpty { candidates }).singleOrNull {
        number != null && (it.epNumber == number || (it.sortNumber > 0 && it.sortNumber == number))
    }
    val regular = ep?.epNumber ?: number
    val key = when {
        !special && regular != null && regular in 1.0..99.0 && regular % 1.0 == 0.0 &&
            (ep != null || episodes.isEmpty()) && (ep == null || ep.sortNumber == 0.0 || ep.sortNumber == regular) ->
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
