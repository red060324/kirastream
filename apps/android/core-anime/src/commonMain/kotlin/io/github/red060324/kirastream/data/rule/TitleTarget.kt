package io.github.red060324.kirastream.data.rule

import io.github.red060324.kirastream.core.normalizeNfkc

class TitleTarget(primary: String, original: String, aliases: List<String>) {
    private enum class Kind { TV, OVA, MOVIE, RECAP, SPECIAL }
    private data class Meta(val raw: String, val norm: String, val base: String, val season: Int?, val part: Int?, val year: Int?, val kind: Kind)
    private val primaryMeta = parse(primary)
    private val origMeta = parse(original)
    private val targetSeason = primaryMeta.season ?: origMeta.season
    private val targetPart = primaryMeta.part ?: origMeta.part
    private val targetYear = primaryMeta.year ?: origMeta.year
    private val targetKind = if (primaryMeta.kind != Kind.TV) primaryMeta.kind else origMeta.kind
    private val bareBases = setOf(primaryMeta.base, origMeta.base).filter { it.isNotEmpty() }.toSet()
    private val preciseMetas: List<Meta>
    private val preciseNorms: Set<String>
    val words: List<String>

    init {
        val needsQualifier = targetSeason != null || targetPart != null || targetKind != Kind.TV
        preciseMetas = (listOf(origMeta) + aliases.map(::parse)).filter { m ->
            m.norm.isNotEmpty() && m.norm != primaryMeta.norm && !hasConflict(m) &&
                !(needsQualifier && m.norm in bareBases && m.season == null && m.part == null && m.year == null && m.kind == Kind.TV)
        }
        preciseNorms = preciseMetas.mapTo(HashSet()) { it.norm }
        val seen = HashSet<String>()
        val out = ArrayList<String>(3)
        fun addWord(s: String) {
            val clean = stripTrailingPunctuation(collapseWs(s))
            if (clean.isEmpty() || out.size >= 3) return
            val key = keepCoreChars(normalizeNfkc(clean).lowercase()).ifEmpty { clean }
            if (seen.add(key)) out.add(clean)
        }
        val (chineseMetas, otherMetas) = preciseMetas.partition {
            RecommendedKazumiRules.isChineseCandidate(it.raw)
        }
        addWord(primary)
        chineseMetas.forEach { addWord(it.raw) }
        addWord(stripBroad(primary))
        otherMetas.forEach { addWord(it.raw) }
        words = out
    }

    fun rank(title: String): Int {
        val c = parse(title)
        if (c.norm.isEmpty() || hasConflict(c)) return 3
        if (sameQualifiers(c) && (c.norm == primaryMeta.norm || (c.base.isNotEmpty() && c.base == primaryMeta.base))) return 0
        if ((c.norm in preciseNorms && c.kind == targetKind) || (c.base.isNotEmpty() && sameQualifiers(c) && preciseMetas.any { it.base == c.base })) return 1
        if ((targetSeason != null && c.season == null) || (targetPart != null && c.part == null)) return 3
        if (targetKind != Kind.TV && c.kind != targetKind) return 3
        val refs = listOf(primaryMeta) + preciseMetas
        return if (refs.any { related(c, it) }) 2 else 3
    }

    private fun sameQualifiers(c: Meta) = c.season == targetSeason && c.part == targetPart && c.kind == targetKind

    private fun hasConflict(c: Meta): Boolean =
        (targetSeason != null && c.season != null && c.season != targetSeason) ||
            (targetSeason == null && c.season != null && c.season > 1) ||
            (targetPart != null && c.part != null && c.part != targetPart) ||
            (targetPart == null && c.part != null && c.part > 1) ||
            (targetYear != null && c.year != null && c.year != targetYear) ||
            (c.kind != Kind.TV && c.kind != targetKind)

    private fun related(c: Meta, r: Meta): Boolean =
        (c.base.isNotEmpty() && r.base.isNotEmpty() && (c.base == r.base || subMatch(c.base, r.base) || subMatch(r.base, c.base))) ||
            subMatch(c.norm, r.norm) || subMatch(r.norm, c.norm)

    private fun subMatch(a: String, b: String): Boolean =
        b.length >= 2 && (b.length >= 3 || b.any { it.code >= 128 }) && a.contains(b)

    private companion object {
        val SEASON_ZH = Regex("""第\s*([0-9]{1,2}|[一二三四五六七八九十两兩]{1,3})\s*[季期部](?!分)""")
        val SEASON_EN = Regex("""(?<![a-z0-9])(?:season\s*([0-9]{1,2}|i{1,3}|iv|vi{0,3}|ix|x)|s0?([1-9][0-9]?)|([1-9][0-9]?)(?:st|nd|rd|th)\s*season)(?![a-z0-9])""", RegexOption.IGNORE_CASE)
        val PART_NUM = Regex("""(?<![a-z0-9])(?:(?:part|pt\.?|cour)\s*([0-9]{1,2}|i{1,3}|iv|v)|([1-9])(?:st|nd|rd|th)\s*cour)(?![a-z0-9])|第\s*([0-9]{1,2}|[一二三四五六七八九十两兩]{1,3})\s*部分""", RegexOption.IGNORE_CASE)
        val PART_WORD = Regex("""(上半季|上半|上篇|前篇)|(下半季|下半|下篇|后篇|後篇)|(中篇)""")
        val YEAR = Regex("""(?:[【(\[]\s*|(?<=\s))((?:19|20)\d{2})(?=\s*[\]】)]|$)""")
        val MOVIE = Regex("""剧场版|劇場版|电影版|電影版|(?<![a-z0-9])(?:the\s+movie|movie|film)(?![a-z0-9])""", RegexOption.IGNORE_CASE)
        val RECAP = Regex("""总集篇|總集篇|総集編""")
        val SPECIAL = Regex("""特别篇|特別篇|番外篇|番外|(?<![a-z0-9])(?:sp|special)(?![a-z0-9])""")
        val OVA = Regex("""(?<![a-z0-9])(?:ova|oad)(?![a-z0-9])""", RegexOption.IGNORE_CASE)
        val TV_TAG = Regex("""(?<![a-z0-9])tv(?![a-z0-9])""", RegexOption.IGNORE_CASE)
        val NOISE = Regex("""(?<![a-z0-9])(?:1080p|720p|480p|2160p|4k|bdrip|webrip|web-dl|bd|hd|uhd|hevc|x264|x265|aac|flac|raw|sub|dub|chs|cht)(?![a-z0-9])|更新至(?:第?\d{1,4}[集话話]|最新)?|全\d{1,4}[集话話]|完结|完結|无修|無修|中字|简中|繁中|双语|雙語|国语|國語|日语|日語|粤语|粵語|字幕组|字幕組""", RegexOption.IGNORE_CASE)
        val EMPTY_BRACKET = Regex("""[\[\(【（]\s*[\]\)】）]""")
        val STRIP_ALL = listOf(SEASON_ZH, SEASON_EN, PART_NUM, PART_WORD, YEAR, MOVIE, OVA, RECAP, SPECIAL, TV_TAG)
        val ROMAN = mapOf("i" to 1, "ii" to 2, "iii" to 3, "iv" to 4, "v" to 5, "vi" to 6, "vii" to 7, "viii" to 8, "ix" to 9, "x" to 10)
        val ZH = mapOf('一' to 1, '二' to 2, '两' to 2, '兩' to 2, '三' to 3, '四' to 4, '五' to 5, '六' to 6, '七' to 7, '八' to 8, '九' to 9)

        fun keepCoreChars(s: String): String = buildString(s.length) {
            for (ch in s) {
                if (ch.isLetterOrDigit() || ch == '+') append(ch)
            }
        }

        fun parse(raw: String): Meta {
            val nfkc = normalizeNfkc(raw).lowercase()
            val season = SEASON_ZH.find(nfkc)?.groupValues?.get(1)?.let(::parseNum) ?: SEASON_EN.find(nfkc)?.let { m -> (1..3).firstNotNullOfOrNull { m.groupValues[it].ifEmpty { null } }?.let(::parseNum) }
            val part = PART_NUM.find(nfkc)?.let { m -> (1..3).firstNotNullOfOrNull { m.groupValues[it].ifEmpty { null } }?.let(::parseNum) } ?: PART_WORD.find(nfkc)?.let { m -> if (m.groupValues[1].isNotEmpty()) 1 else if (m.groupValues[2].isNotEmpty()) 2 else 0 }
            val year = YEAR.find(nfkc)?.groupValues?.get(1)?.toIntOrNull()
            val kind = when {
                RECAP.containsMatchIn(nfkc) -> Kind.RECAP
                SPECIAL.containsMatchIn(nfkc) -> Kind.SPECIAL
                MOVIE.containsMatchIn(nfkc) -> Kind.MOVIE
                OVA.containsMatchIn(nfkc) -> Kind.OVA
                else -> Kind.TV
            }
            val cleaned = NOISE.replace(nfkc, " ")
            val stripped = STRIP_ALL.fold(cleaned) { acc, re -> re.replace(acc, " ") }
            return Meta(raw, keepCoreChars(cleaned), keepCoreChars(stripped), season, part, year, kind)
        }

        fun parseNum(s: String): Int? = s.toIntOrNull() ?: ROMAN[s] ?: when {
            s == "十" -> 10
            '十' in s -> s.indexOf('十').let { i ->
                val l = if (i == 0) 1 else s.substring(0, i).singleOrNull()?.let(ZH::get) ?: return null
                val r = if (i == s.lastIndex) 0 else s.substring(i + 1).singleOrNull()?.let(ZH::get) ?: return null
                l * 10 + r
            }
            else -> s.singleOrNull()?.let(ZH::get)
        }

        fun collapseWs(s: String): String = buildString {
            var sp = true
            for (ch in s) if (ch.isWhitespace()) { if (!sp) { append(' '); sp = true } } else { append(ch); sp = false }
        }.trimEnd()

        fun stripTrailingPunctuation(s: String): String =
            s.trimEnd('!', '！', '?', '？', '.', '。', '♪', '☆', '★', '~', '～').trim()

        fun stripBroad(s: String): String = stripTrailingPunctuation(
            collapseWs(EMPTY_BRACKET.replace((STRIP_ALL + NOISE).fold(collapseWs(s)) { acc, re -> re.replace(acc, " ") }, " "))
                .trim { it.isWhitespace() || it in ":-_/|·・~～()（）[]【】" },
        )
    }
}
