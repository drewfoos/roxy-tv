package tv.roxy.tv.player

import tv.roxy.tv.api.SubtitleInfo

// The server's two lists (transcode.matroskaSubtitles, model.IsTextSubtitleCodec): keep in step.
private val MATROSKA_SUBTITLES = setOf("subrip", "srt", "ass", "ssa", "webvtt", "vtt", "hdmv_pgs_subtitle", "dvd_subtitle", "dvb_subtitle", "hdmv_text_subtitle")
internal val TEXT_SUBTITLES = setOf("ass", "ssa", "subrip", "srt", "webvtt", "vtt", "mov_text", "text", "microdvd", "sami")

/**
 * Does the server's transcode of a file in [container] carry this subtitle track? It copies
 * whatever Matroska can hold (everything, from a Matroska source), turns other text formats
 * into SRT, and leaves out a track it can do neither with (teletext in a TS file): the
 * tracks after that one then sit one place earlier than in the file.
 */
internal fun transcodeKeepsSubtitle(codec: String, container: String?): Boolean {
    val c = container.orEmpty().lowercase()
    val k = codec.lowercase()
    return "mkv" in c || "matroska" in c || "webm" in c || k in MATROSKA_SUBTITLES || k in TEXT_SUBTITLES
}

/**
 * mpv's subtitle track id → the language the server sniffed from the track's text, for the
 * tracks whose container tag is wrong or missing. mpv numbers the tracks of what it opened
 * 1..N: the file's own subtitle tracks in order, or, of a transcode, only those the
 * transcode kept ([transcoding], [container]). One map for both used to put a language on
 * the wrong track of a transcode that had dropped one. Subtitle files beside the video
 * (external) are not in the stream: they get their language when they are added.
 */
internal fun languageOverrides(subs: List<SubtitleInfo>, transcoding: Boolean, container: String?): Map<Int, String> {
    return subtitlesInStream(subs, transcoding, container).withIndex().filter { it.value.detectedLanguage != null }.associate { (i, s) -> i + 1 to s.effectiveLanguage }
}

private fun subtitlesInStream(subs: List<SubtitleInfo>, transcoding: Boolean, container: String?): List<SubtitleInfo> {
    val own = subs.filter { !it.isExternal }
    return if (transcoding) own.filter { transcodeKeepsSubtitle(it.codec, container) } else own
}

/**
 * The file's tracks as a transcode of it carries them, by mpv's numbers (1..N of each type):
 * the server's numbers of the sound tracks ([audio]) and of the subtitle tracks ([subtitles]).
 * The transcode maps the video, then every sound track, then the subtitles it can keep, so its
 * own stream numbers are others than the file's; which track is which is known all the same.
 */
internal data class ConversionTracks(val audio: List<Int>, val subtitles: List<Int>) {
    private fun of(type: String) = if (type == "audio") audio else subtitles
    /** The server's number of mpv's track [id]; null for none, and for one that is not the file's. */
    fun numberOf(type: String, id: Int): Int? = of(type).getOrNull(id - 1)
    /** mpv's id of the track the server calls [index]; null when the transcode has it not. */
    fun idOf(type: String, index: Int): Int? = (of(type).indexOf(index) + 1).takeIf { it > 0 }

    companion object {
        fun of(streams: List<tv.roxy.tv.api.MediaStream>, subs: List<SubtitleInfo>, container: String?) = ConversionTracks(
            audio = streams.filter { it.type == "audio" && !it.isExternal }.map { it.index },
            subtitles = subtitlesInStream(subs, transcoding = true, container).map { it.index },
        )
    }
}
