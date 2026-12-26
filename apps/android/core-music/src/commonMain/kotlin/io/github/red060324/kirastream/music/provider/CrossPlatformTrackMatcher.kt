package io.github.red060324.kirastream.music.provider

import io.github.red060324.kirastream.music.domain.AudioTrack
import kotlin.math.abs

/**
 * Pure KMP functional-core matcher for Option B cross-platform auto-fallback.
 *
 * Strictly zero platform imports (`android.*` / `java.*`), portable across all 5 KMP targets:
 * - Full-width to half-width & ASCII lowercase normalization via pure character arithmetic.
 * - Differential variant filtering: rejects accompaniment/instrumental/cover/DJ/Remix/Live/ringtone
 *   candidates ONLY when the origin track title does not carry that variant tag. ASCII tags use
 *   non-capturing boundary checks (no lookbehind) so words like "Alive", "Olive", "Discovery",
 *   and "Undercover" are never falsely rejected.
 * - Multi-artist tokenization across all 5 platforms' separators (`/` `、` `,` `&` `，` `;` `|`).
 * - Duration tolerance guard (default <= 15s when both durations are positive).
 */
object CrossPlatformTrackMatcher {

    const val MAX_DURATION_DIFF_MS: Long = 15_000L
    const val DEFAULT_MAX_CANDIDATES: Int = 3
    const val UNVERIFIED_DURATION_PENALTY: Int = 16

    private val ASCII_VARIANT_TAGS: Set<String> = setOf(
        "dj",
        "remix",
        "cover",
        "live",
        "instrumental",
        "karaoke",
    )
    private val NON_ASCII_ALNUM_REGEX = Regex("""[^a-z0-9]+""")
    private val CJK_VARIANT_TAGS: List<String> = listOf(
        "伴奏",
        "纯音乐",
        "翻唱",
        "铃声",
        "现场",
    )
    private val PAREN_SEGMENT_REGEX = Regex("""\([^)]*\)|\[[^\]]*]|【[^】]*】""")
    private val ARTIST_SPLIT_REGEX = Regex("""[/、,&，;|]+""")

    fun buildSearchQuery(origin: AudioTrack): String =
        listOf(origin.title.trim(), origin.artist.trim())
            .filter { it.isNotEmpty() }
            .joinToString(" ")

    fun rankCandidates(
        origin: AudioTrack,
        candidates: List<AudioTrack>,
        maxResults: Int = DEFAULT_MAX_CANDIDATES,
    ): List<AudioTrack> {
        if (maxResults <= 0 || candidates.isEmpty()) return emptyList()
        val origFull = compactKey(origin.title)
        val origBase = compactKey(stripParenSegments(origin.title)).ifEmpty { origFull }
        if (origBase.isEmpty()) return emptyList()

        val origVariants = extractVariantTags(origin.title)
        val origArtists = tokenizeArtists(origin.artist)
        val seenKeys = hashSetOf<String>()

        data class Scored(val track: AudioTrack, val score: Int, val durationGap: Long)

        val matched = mutableListOf<Scored>()
        for (cand in candidates) {
            if (cand.key == origin.key) continue
            if (cand.key.sourceCode.equals(origin.key.sourceCode, ignoreCase = true)) continue
            if (!seenKeys.add(cand.key.serialized)) continue

            val candFull = compactKey(cand.title)
            val candBase = compactKey(stripParenSegments(cand.title)).ifEmpty { candFull }
            if (candBase.isEmpty()) continue

            // Differential variant rejection: reject only tags present in candidate but absent in origin
            val candVariants = extractVariantTags(cand.title)
            if ((candVariants - origVariants).isNotEmpty()) continue

            // Duration guard (single-side 0L is allowed, but unverified 0L candidates are explicitly
            // deprioritized behind verified-duration matches when origin.durationMs > 0L)
            val durationGap = when {
                origin.durationMs > 0L && cand.durationMs > 0L -> abs(cand.durationMs - origin.durationMs)
                origin.durationMs > 0L -> Long.MAX_VALUE
                else -> 0L
            }
            if (origin.durationMs > 0L && cand.durationMs > 0L && durationGap > MAX_DURATION_DIFF_MS) {
                continue
            }

            // Title matching score
            val titleScore = when {
                candBase == origBase -> 100
                candFull == origFull -> 95
                origBase.length >= 2 && candBase.length >= 2 &&
                    (candBase.contains(origBase) || origBase.contains(candBase)) -> 60
                else -> 0
            }
            if (titleScore == 0) continue

            // Artist matching score (when origin has artist info, require >= 1 shared artist token)
            val candArtists = tokenizeArtists(cand.artist)
            val artistScore = if (origArtists.isEmpty()) {
                20
            } else {
                val exactOverlap = origArtists.count { it in candArtists }
                val softOverlap = if (exactOverlap > 0) {
                    exactOverlap
                } else {
                    origArtists.count { origA ->
                        origA.length >= 2 && candArtists.any { candA ->
                            candA.length >= 2 && (candA.contains(origA) || origA.contains(candA))
                        }
                    }
                }
                if (softOverlap == 0) continue
                val ratioBonus = (exactOverlap * 40) / origArtists.size.coerceAtLeast(1)
                20 + ratioBonus + if (exactOverlap == origArtists.size && candArtists.size == origArtists.size) 15 else 0
            }

            // Bonus for closer verified duration; bounded penalty for unverified 0L when origin has known duration
            // (strictly smaller than the 40-point exact-vs-substring title gap so wrong songs never outrank exact matches).
            val durationBonus = when {
                origin.durationMs > 0L && cand.durationMs > 0L ->
                    ((MAX_DURATION_DIFF_MS - durationGap) / 1_000L).toInt().coerceIn(0, 15)
                origin.durationMs > 0L -> -UNVERIFIED_DURATION_PENALTY
                else -> 0
            }
            matched += Scored(
                track = cand,
                score = titleScore + artistScore + durationBonus,
                durationGap = durationGap,
            )
        }

        return matched
            .sortedWith(compareByDescending<Scored> { it.score }.thenBy { it.durationGap })
            .take(maxResults)
            .map { it.track }
    }

    internal fun normalizeBasic(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            val mapped = when {
                ch == '\u3000' -> ' '
                ch in '\uFF01'..'\uFF5E' -> (ch.code - 0xFEE0).toChar()
                ch in 'A'..'Z' -> (ch.code + 32).toChar()
                else -> ch
            }
            sb.append(mapped)
        }
        return sb.toString()
    }

    internal fun extractVariantTags(rawTitle: String): Set<String> {
        val normalized = normalizeBasic(rawTitle)
        val tags = linkedSetOf<String>()
        for (token in NON_ASCII_ALNUM_REGEX.split(normalized)) {
            if (token in ASCII_VARIANT_TAGS) {
                tags += token
            }
        }
        for (cjk in CJK_VARIANT_TAGS) {
            if (normalized.contains(cjk)) {
                if (cjk == "现场") tags += "live" else tags += cjk
            }
        }
        return tags
    }

    internal fun stripParenSegments(rawTitle: String): String =
        PAREN_SEGMENT_REGEX.replace(normalizeBasic(rawTitle), " ").trim()

    internal fun compactKey(raw: String): String {
        val normalized = normalizeBasic(raw)
        val sb = StringBuilder(normalized.length)
        for (ch in normalized) {
            if (isWordChar(ch)) sb.append(ch)
        }
        return sb.toString()
    }

    internal fun tokenizeArtists(rawArtist: String): Set<String> {
        if (rawArtist.isBlank()) return emptySet()
        val normalized = normalizeBasic(rawArtist)
        return ARTIST_SPLIT_REGEX.split(normalized)
            .map { compactKey(it) }
            .filterTo(linkedSetOf()) { it.isNotEmpty() }
    }

    private fun isWordChar(ch: Char): Boolean {
        if (ch in 'a'..'z' || ch in '0'..'9') return true
        // CJK Unified Ideographs, Hiragana, Katakana, Hangul, Latin-1 Supplement letters
        val code = ch.code
        return (code in 0x4E00..0x9FFF) ||
            (code in 0x3400..0x4DBF) ||
            (code in 0x3040..0x30FF) ||
            (code in 0xAC00..0xD7AF) ||
            (code in 0x00C0..0x024F)
    }
}
