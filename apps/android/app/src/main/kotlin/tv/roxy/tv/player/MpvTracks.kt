package tv.roxy.tv.player

import tv.roxy.tv.data.Languages

/**
 * mpv track helpers with no libmpv in them (MpvPlayer cannot be loaded in a unit test:
 * the libmpv classes it implements need a newer JVM than the tests run on).
 */
internal object MpvTracks {
    // Signs & songs tracks go by many names: "Signs/Songs", "Forced", "[FOR DUB]" (FMA:B),
    // "English [ForcedNarrative]" (Netflix rips), "Dubtitles".
    val signsRegex = Regex("""(?i)\b(signs?|songs?|s&s|signs/songs|forced\w*|for dub|dubtitles?)\b""")
    val fullRegex = Regex("""(?i)\b(full|dialog(ue)?|complete)\b""")

    /** "signs" / "full" / "" from a subtitle track's title (and forced flag): carries a viewer's pick to the next episode. */
    fun subtitleKind(title: String, forced: Boolean): String = when {
        signsRegex.containsMatchIn(title) || forced -> "signs"
        fullRegex.containsMatchIn(title) -> "full"
        else -> ""
    }

    private val hearingRegex = Regex("""(?i)\b(sdh|cc|hi|hearing[ -]?impaired|closed captions?)\b""")

    /**
     * A subtitle track's title with "SDH" in it when the track is for the deaf and hard of
     * hearing ([hearingImpaired]) and its title does not say so already. A file named
     * `Show.en.hi.srt` has no title of its own, so beside `Show.en.srt` the menu listed
     * two tracks that read the same.
     */
    fun hearingTitle(title: String, hearingImpaired: Boolean): String = when {
        !hearingImpaired || hearingRegex.containsMatchIn(title) -> title
        title.isBlank() -> "SDH"
        else -> "$title · SDH"
    }

    private fun sameLang(a: String, b: String): Boolean = a.isNotEmpty() && b.isNotEmpty() && Languages.canonical(a) == Languages.canonical(b)

    /** No language said: no tag, or "und". Such a track may be in the viewer's language. */
    private fun untagged(lang: String): Boolean = lang.isEmpty() || lang == "und"

    /** A track for the deaf and hard of hearing: flagged so, or named so ("SDH", "CC", "HI", "Closed captions"). */
    fun forHearing(t: MpvPlayer.Track): Boolean = t.isHearingImpaired || hearingRegex.containsMatchIn(t.title)

    /**
     * An audio track's language: its tag, or, untagged (common on fansub dual-audio
     * releases), a language named in its title ("English 5.1", "Japanese").
     */
    fun audioLanguage(lang: String, title: String): String {
        if (lang.isNotEmpty() && lang != "und") return lang
        return Languages.all.firstOrNull { l -> Regex("""(?i)\b${Regex.escape(l.name)}\b""").containsMatchIn(title) }?.iso3.orEmpty()
    }

    /**
     * The place (0-based) among a file's own audio tracks of the one mpv opens it on when it
     * is not told which (`aid=auto`), as mpv's own choice goes: the first language of [alang]
     * a track is tagged with, then the default flag, then the file's order. [tracks]: each
     * track's tag and default flag, in the file's order. Null when it has none.
     */
    fun audioMpvOpens(tracks: List<Pair<String, Boolean>>, alang: List<String>): Int? {
        if (tracks.isEmpty()) return null
        fun rank(lang: String) = alang.indexOfFirst { sameLang(it, lang) }.let { if (it < 0) Int.MAX_VALUE else it }
        return tracks.indices.minWith(compareBy({ rank(tracks[it].first) }, { if (tracks[it].second) 0 else 1 }, { it }))
    }

    /**
     * Picks the subtitle track from the language, the title, and (smart mode) what the
     * audio is. Release groups do not flag "full dialogue" vs "signs & songs" in any
     * machine-readable way, so the title is the signal; the file's default flag usually
     * points at the signs track for dub viewers.
     *
     * Smart mode: audio already in your language: anime gets the signs & songs track in
     * that language if there is one, anything else gets a forced track if there is one,
     * else no subtitles. Audio in another language: the dialogue track in your language.
     *
     * Language first, then dialogue before signs, then the format (Kodi's order, and the web's).
     * With nothing in the viewer's language only an untagged track may be turned on, never a
     * track in another language (Kodi falls back to undetermined tracks only: a French track
     * turned on for an English viewer is worse than none, and the file beside the video,
     * added once it is open, may be in the language). A track for the hard of hearing comes
     * after a plain one of the same language; alone, it is still chosen.
     */
    fun chooseSubtitle(all: List<MpvPlayer.Track>, mode: String, langs: List<String>, audioLang: String = "", anime: Boolean = false): MpvPlayer.Track? {
        if (mode == "none") return null
        val subs = all.filter { it.type == "sub" }
        if (subs.isEmpty()) return null
        val subLang = langs.firstOrNull().orEmpty()
        val mine = subs.filter { sameLang(it.lang, subLang) }
        // The tracks that may be turned on at all: the viewer's language, else untagged ones.
        val pool = mine.ifEmpty { subs.filter { untagged(it.lang) } }
        fun signs(t: MpvPlayer.Track) = signsRegex.containsMatchIn(t.title) || t.isForced
        fun full(t: MpvPlayer.Track) = fullRegex.containsMatchIn(t.title)
        fun styled(t: MpvPlayer.Track) = if (t.codec == "ass" || t.codec == "ssa") 5 else 0

        val dubbed = audioLang.isNotEmpty() && sameLang(audioLang, subLang)
        if (dubbed && mode != "full") {
            // Audio already in the viewer's language. "signs" pairs an anime dub with its
            // signs & songs track; both "signs" and "foreign" otherwise show at most a
            // forced track. Only "full" carries on to the dialogue track below.
            if (anime && (mode == "signs" || mode == "smart")) {
                pool.filter { signs(it) }.maxByOrNull { styled(it) + (if (it.isDefault) 1 else 0) }?.let { return it }
            }
            return pool.firstOrNull { it.isForced }
        }
        // Dialogue: plain, then for the hard of hearing, then signs & songs or forced; then
        // styled before plain text, a track named as the full dialogue, the default flag,
        // and the file's order (the first of equals). The web's order (pickSubtitle).
        val order = compareBy<MpvPlayer.Track>(
            { if (signs(it)) 0 else if (forHearing(it)) 1 else 2 },
            { styled(it) },
            { if (full(it)) 1 else 0 },
            { if (it.isDefault) 1 else 0 },
        )
        return pool.maxWithOrNull(order)
    }

    /** An mpv `aid` / `sid` value: null = auto (mpv's alang/slang choice), 0 or less = none. */
    private fun trackOption(id: Int?): String = when {
        id == null -> "auto"
        id <= 0 -> "no"
        else -> id.toString()
    }

    /**
     * The `aid` and `sid` to set before a loadfile, BOTH always. mpv keeps them as options
     * for later files, by number: a track set while one episode played (the saved audio,
     * a viewer's pick) opened the next one on that number, ignoring alang/slang, and a
     * file with another track order played the wrong language.
     */
    fun loadTrackOptions(sid: Int?, aid: Int?): List<Pair<String, String>> =
        listOf("aid" to trackOption(aid), "sid" to trackOption(sid))
}
