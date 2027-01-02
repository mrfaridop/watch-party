package com.watchparty.app.core.dj

import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Lightweight, zero-API, offline YouTube Playlist Auto-DJ & Vibe Matcher.
 *
 * Ranks and chains songs using:
 * - Artist / singer / composer token overlap
 * - Mood & energy keyword clusters (tuned for Bollywood, Punjabi, Haryanvi & English tracks)
 * - Real detected BPM proximity (including half-time / double-time harmonic matches)
 * - Regional/language flavor tokens
 */
object PlaylistAutoDj {

    data class RankedTrack(
        val videoId: String,
        val title: String,
        val scorePct: Int,
        val reason: String,
    )

    private val LIST_PARAM_REGEX = Regex("[?&]list=([A-Za-z0-9_-]{10,})")
    private val RAW_LIST_ID_REGEX = Regex("^(PL|RD|OLAK|UU|FL|LL)[A-Za-z0-9_-]{8,}$")
    private val SPLIT_ARTIST_REGEX = Regex("""\s+(?:—|–|-|\||ft\.?|feat\.?|x|×)\s+|\s*[,&/]\s*""", RegexOption.IGNORE_CASE)
    private val NON_ALNUM_REGEX = Regex("""[^\p{L}\p{N}\s]+""")
    private val WHITESPACE_REGEX = Regex("""\s+""")

    private val MOOD_BUCKETS: List<Pair<String, Set<String>>> = listOf(
        "Party" to setOf(
            "party", "dance", "club", "dj", "remix", "bass", "bhangra", "dhol", "beat",
            "mashup", "banger", "edm", "drop", "groove", "disco", "bounce", "nach", "nachna",
            "nachle", "shaadi", "barat", "baraat", "tadka", "dhamaka", "system", "systumm",
            "thumka", "patiala", "swag", "vibe",
        ),
        "Hip-Hop" to setOf(
            "rap", "hip", "hop", "hiphop", "trap", "drill", "gangster", "ghetto", "mafia",
            "badmash", "badmashi", "asla", "bandook", "gaddi", "jatt", "velly", "boss", "king",
            "freestyle", "cypher", "bars", "roll", "flex", "hustle", "thug", "hood",
        ),
        "Lo-Fi" to setOf(
            "lofi", "lo", "fi", "slow", "slowed", "reverb", "chill", "acoustic", "unplugged",
            "soft", "calm", "rain", "night", "midnight", "sleep", "study", "reprise", "version",
            "cover", "instrumental", "piano", "guitar", "ambient", "flute",
        ),
        "Romantic" to setOf(
            "love", "romantic", "pyaar", "pyar", "ishq", "mohabbat", "dil", "yaar", "yaari",
            "sohniye", "mahiya", "rab", "khuda", "tera", "mera", "sajan", "saajan", "piya",
            "dhadkan", "jaan", "sanam", "humsafar", "mehboob", "chahat", "khwab", "naina",
            "valentine", "couple", "duet",
        ),
        "Sad" to setOf(
            "sad", "heartbreak", "broken", "dard", "bewafa", "judai", "tanhai", "alvida",
            "rona", "alone", "hurt", "hurts", "cry", "tears", "zakhm", "gham", "yaad",
            "yaadein", "dhoka", "dhokha", "toota", "tute", "chhod", "bichhad", "pain", "miss",
        ),
        "Sufi/Devotional" to setOf(
            "sufi", "qawwali", "maula", "allah", "bhajan", "aarti", "chalisa", "mantra",
            "mahadev", "shiv", "shiva", "bhole", "bholenath", "krishna", "radha", "ram",
            "hanuman", "mata", "ganpati", "kirtan", "devotional", "bhakti", "jai",
        ),
        "Retro" to setOf(
            "retro", "90s", "80s", "70s", "old", "classic", "evergreen", "gold", "golden",
            "nostalgic", "vintage", "ghazal", "kishore", "rafi", "lata", "mukesh", "sanu",
            "udit", "alka", "jagjit",
        ),
    )

    private val REGION_TOKENS = setOf(
        "punjabi", "haryanvi", "desi", "bhojpuri", "rajasthani", "bollywood", "hindi",
        "tamil", "telugu", "marathi", "gujarati", "bengali", "folk", "gaana", "geet",
    )

    private val NOISE_WORDS = setOf(
        "official", "video", "audio", "song", "songs", "full", "hd", "4k", "lyric", "lyrics",
        "lyrical", "music", "new", "latest", "best", "hit", "hits", "the", "and", "from",
        "with", "for", "you", "feat", "ft", "by", "in", "on", "of", "to", "a", "an",
    )

    /** Extracts a YouTube playlist ID from a URL or raw playlist ID string. */
    fun extractPlaylistId(rawInput: String): String? {
        val trimmed = rawInput.trim()
        if (trimmed.isBlank()) return null
        LIST_PARAM_REGEX.find(trimmed)?.groupValues?.getOrNull(1)?.let { return it }
        if (RAW_LIST_ID_REGEX.matches(trimmed)) return trimmed
        return null
    }

    private data class VibeProfile(
        val tokens: Set<String>,
        val artistHints: Set<String>,
        val moods: Set<String>,
        val regions: Set<String>,
        val bpm: Int,
    )

    private fun buildProfile(title: String, bpm: Int): VibeProfile {
        val lower = title.lowercase()
        val parts = lower.split(SPLIT_ARTIST_REGEX).map { it.trim() }.filter { it.isNotEmpty() }
        val artistHints = LinkedHashSet<String>()
        if (parts.size >= 2) {
            // In YouTube titles ("Song — Artist" or "Artist - Song"), keep short side phrases as artist hints
            parts.drop(1).forEach { seg ->
                val cleaned = NON_ALNUM_REGEX.replace(seg, " ").trim()
                val words = cleaned.split(WHITESPACE_REGEX)
                    .filter { it.length >= 3 && it !in NOISE_WORDS }
                if (words.size in 1..4) {
                    artistHints.add(words.joinToString(" "))
                }
                words.take(2).forEach { w -> if (w.length >= 4) artistHints.add(w) }
            }
        }
        val cleanedAll = NON_ALNUM_REGEX.replace(lower, " ")
        val tokens = cleanedAll.split(WHITESPACE_REGEX)
            .filter { it.length >= 2 && it !in NOISE_WORDS }
            .toSet()

        val moods = LinkedHashSet<String>()
        for ((mood, keywords) in MOOD_BUCKETS) {
            if (tokens.any { it in keywords }) moods.add(mood)
        }
        val regions = tokens.filter { it in REGION_TOKENS }.toSet()
        val safeBpm = if (bpm in 55..210) bpm else 0
        return VibeProfile(tokens, artistHints, moods, regions, safeBpm)
    }

    private fun scorePair(a: VibeProfile, b: VibeProfile): Pair<Int, String> {
        var score = 26
        var topReason = "Flow"
        var topWeight = 0

        // 1. Artist / singer overlap
        val artistMatches = a.artistHints.intersect(b.artistHints)
        if (artistMatches.isNotEmpty()) {
            val boost = (18 + artistMatches.size * 8).coerceAtMost(34)
            score += boost
            if (boost > topWeight) {
                topWeight = boost
                topReason = "Same Artist"
            }
        }

        // 2. Mood / energy cluster overlap
        val moodMatches = a.moods.intersect(b.moods)
        if (moodMatches.isNotEmpty()) {
            val boost = (16 + moodMatches.size * 7).coerceAtMost(30)
            score += boost
            if (boost > topWeight) {
                topWeight = boost
                topReason = moodMatches.first()
            }
        }

        // 3. Real detected BPM proximity (supports direct, half-time & double-time)
        if (a.bpm > 0 && b.bpm > 0) {
            val diffDirect = abs(a.bpm - b.bpm)
            val diffDouble = abs(a.bpm - b.bpm * 2)
            val diffHalf = abs(a.bpm * 2 - b.bpm)
            val bestDiff = minOf(diffDirect, diffDouble, diffHalf)
            val boost = when {
                bestDiff <= 4 -> 24
                bestDiff <= 10 -> 18
                bestDiff <= 18 -> 11
                bestDiff <= 28 -> 5
                else -> 0
            }
            if (boost > 0) {
                score += boost
                if (boost >= topWeight) {
                    topWeight = boost
                    topReason = "${b.bpm} BPM"
                }
            }
        }

        // 4. Region / language style match (Punjabi, Haryanvi, Desi, Bollywood...)
        val regionMatches = a.regions.intersect(b.regions)
        if (regionMatches.isNotEmpty()) {
            val boost = 12
            score += boost
            if (boost > topWeight) {
                topWeight = boost
                topReason = regionMatches.first().replaceFirstChar { it.uppercase() }
            }
        }

        // 5. Shared title/keyword overlap
        val sharedWords = a.tokens.intersect(b.tokens)
            .filter { it.length >= 4 && it !in REGION_TOKENS }
        if (sharedWords.isNotEmpty()) {
            val boost = (sharedWords.size * 4).coerceAtMost(14)
            score += boost
            if (topWeight == 0 && boost >= 6) {
                topReason = "Vibe Match"
            }
        }

        return score.coerceIn(18, 99) to topReason
    }

    /** Ranks candidates directly against the anchor (currently playing) track. */
    fun rankAgainstTrack(
        anchorVideoId: String,
        anchorTitle: String,
        anchorBpm: Int,
        candidates: List<String>,
        titleMap: Map<String, String>,
        bpmMap: Map<String, Int>,
    ): List<RankedTrack> {
        val unique = candidates.filter { it.isNotBlank() && it != anchorVideoId }.distinct()
        if (unique.isEmpty()) return emptyList()
        val anchorProfile = buildProfile(anchorTitle, anchorBpm)
        return unique.map { vid ->
            val title = titleMap[vid]?.takeIf { it.isNotBlank() } ?: vid
            val bpm = bpmMap[vid] ?: 0
            val prof = buildProfile(title, bpm)
            val (pct, reason) = scorePair(anchorProfile, prof)
            RankedTrack(videoId = vid, title = title, scorePct = pct, reason = reason)
        }.sortedByDescending { it.scorePct }
    }

    /**
     * Chains a playlist/queue into a smooth DJ flow using greedy nearest-neighbor vibe matching:
     * picks the best match for the currently playing track first, then the best match for THAT track, etc.
     */
    fun buildSmartFlowOrder(
        anchorVideoId: String,
        anchorTitle: String,
        anchorBpm: Int,
        candidates: List<String>,
        titleMap: Map<String, String>,
        bpmMap: Map<String, Int>,
    ): List<RankedTrack> {
        val remaining = candidates
            .filter { it.isNotBlank() && it != anchorVideoId }
            .distinct()
            .toMutableList()
        if (remaining.isEmpty()) return emptyList()

        val profiles = HashMap<String, VibeProfile>(remaining.size)
        val titles = HashMap<String, String>(remaining.size)
        for (vid in remaining) {
            val t = titleMap[vid]?.takeIf { it.isNotBlank() } ?: vid
            titles[vid] = t
            profiles[vid] = buildProfile(t, bpmMap[vid] ?: 0)
        }

        val ordered = ArrayList<RankedTrack>(remaining.size)
        var currentProfile = if (anchorTitle.isNotBlank() || anchorBpm > 0) {
            buildProfile(anchorTitle, anchorBpm)
        } else {
            // No anchor yet — keep track #1 first and chain the rest smoothly from it
            val firstId = remaining.removeAt(0)
            val firstProf = profiles[firstId]!!
            val firstBpm = firstProf.bpm
            ordered.add(
                RankedTrack(
                    videoId = firstId,
                    title = titles[firstId]!!,
                    scorePct = 100,
                    reason = if (firstBpm > 0) "Start · $firstBpm BPM" else "Opener",
                ),
            )
            firstProf
        }

        while (remaining.isNotEmpty()) {
            var bestIdx = 0
            var bestScore = -1
            var bestReason = "Flow"
            for (i in remaining.indices) {
                val candProf = profiles[remaining[i]]!!
                val (sc, reason) = scorePair(currentProfile, candProf)
                if (sc > bestScore) {
                    bestScore = sc
                    bestReason = reason
                    bestIdx = i
                }
            }
            val pickedId = remaining.removeAt(bestIdx)
            currentProfile = profiles[pickedId]!!
            ordered.add(
                RankedTrack(
                    videoId = pickedId,
                    title = titles[pickedId]!!,
                    scorePct = bestScore.coerceIn(18, 99),
                    reason = bestReason,
                ),
            )
        }
        return ordered
    }

    /** Formats a concise summary label, e.g. `"Party · 86%"`. */
    fun formatBadge(track: RankedTrack): String = "${track.reason} · ${track.scorePct}%"

    /** Computes rounded average match score across top tracks. */
    fun topAveragePct(tracks: List<RankedTrack>): Int {
        if (tracks.isEmpty()) return 0
        val head = tracks.take(5)
        return (head.sumOf { it.scorePct }.toDouble() / head.size.toDouble()).roundToInt()
    }
}
