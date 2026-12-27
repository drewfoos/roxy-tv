package tv.roxy.tv.player

import tv.roxy.tv.api.SubtitleInfo
import tv.roxy.tv.data.Languages

/**
 * A subtitle file that sits beside the video (the server lists it as an external stream).
 * It is not in the stream mpv opens: the player adds it once the file has loaded.
 * [streamIndex] is the server's number for it (what an item's saved subtitle names),
 * [source] where mpv reads it: the server's URL (never with the media token in it, see
 * [sidecarSource]) or, for a download, the file's path. [copyOf]: it is the server's copy of
 * a track of the file itself, this mpv id of it (see [streamCopies]); null for a file beside it.
 */
internal data class Sidecar(val streamIndex: Int, val source: String, val title: String, val lang: String, val forced: Boolean, val copyOf: Int? = null)

/** mpv names a track it is given no title for after its file ("1000", "eng.1000.srt"). */
private const val SIDECAR_TITLE = "External"

private fun sidecarOf(s: SubtitleInfo, source: String) =
    Sidecar(s.index, source, MpvTracks.hearingTitle(s.title, s.isHearingImpaired).ifBlank { SIDECAR_TITLE }, s.effectiveLanguage.lowercase(), s.isForced)

/**
 * The subtitle files beside a streamed source, from the server's list. Text formats only:
 * the server does not serve an image subtitle (a .sup or .sub file) as a file.
 */
internal fun streamSidecars(baseUrl: String, sourceId: String, subs: List<SubtitleInfo>): List<Sidecar> =
    subs.filter { it.isExternal && it.codec.lowercase() in TEXT_SUBTITLES }
        .map { sidecarOf(it, subtitleAddress(baseUrl, sourceId, it.index)) }

/**
 * A text subtitle on the server, sent packed: mpv unpacks what comes packed but never says
 * that it can, so it is said here. A styled track whose songs are drawn letter by letter is
 * 3 to 11 MB of text, a tenth of that packed, and is waited for before its first line shows.
 * A server from before it sends the file as it is.
 */
private fun subtitleAddress(baseUrl: String, sourceId: String, index: Int) = "$baseUrl/v1/sources/$sourceId/subtitles/$index?packed=1"

/** An MP4 (or MOV, M4V) as the server names its container. */
private fun mp4Family(container: String?): Boolean {
    val c = container.orEmpty().lowercase()
    return "mp4" in c || "mov" in c || c == "m4v"
}

/**
 * An MP4's own text subtitles, read from the server's copy of each (the same address as a
 * file beside it: /v1/sources/{id}/subtitles/{n}, served as SRT) and never from the stream
 * (Kodi #31289). An MP4 may keep its subtitle samples far from the picture they go with
 * (every Avatar episode: 109-253 MB before it); FFmpeg's MP4 reader then goes back through
 * the file for every line and forward again, and over HTTP each of those is a new request
 * of its own: 251 requests and 4.5 times the bytes in two minutes of an episode, against 3
 * with the subtitles off. The file's track stays what the menu, the language policy, a pick
 * and a saved choice see ([SubtitleCopies]); only mpv is given the copy. Matroska keeps its
 * tracks (its styled ASS above all): it is read cluster by cluster, and has no such jumps.
 */
internal fun streamCopies(baseUrl: String, sourceId: String, subs: List<SubtitleInfo>, container: String?): List<Sidecar> =
    if (!mp4Family(container)) emptyList()
    else subs.filter { !it.isExternal && it.codec.lowercase() in TEXT_SUBTITLES }
        .map { sidecarOf(it, subtitleAddress(baseUrl, sourceId, it.index)).copy(copyOf = it.mpvId) }

/**
 * The file's own subtitle tracks that play from the server's copy, for one load: the mpv id
 * of the file's track -> the server's number of it, which its copy is added under (see
 * MpvPlayer.sidecarAdder: added files are mpv id -> server number). What the menu, the
 * policy, a viewer's pick, a saved choice, an offset and a progress report see is the file's
 * track, as before; mpv is only ever given its copy, so the file's track is never selected
 * and so never read from the stream.
 */
internal class SubtitleCopies(private val byTrack: Map<Int, Int>) {
    /** Is [id] a track of the file that plays from its copy. */
    operator fun contains(id: Int?): Boolean = id != null && id in byTrack

    /** The file's tracks that play from their copy. */
    val tracks: Set<Int> get() = byTrack.keys

    /** The server's number of the file's track [id], when it plays from its copy. */
    fun numberOf(id: Int): Int? = byTrack[id]

    /**
     * mpv's `sid` for the track the app chose ([id]; 0 none): a copied track's copy, or none
     * while that is not added ([added]: added files, mpv id -> server number); any other as it is.
     */
    fun sidFor(id: Int, added: Map<Int, Int>): Int {
        val n = byTrack[id] ?: return id
        return added.entries.firstOrNull { it.value == n }?.key ?: 0
    }

    /** The track the app sees for mpv's [sid]: a copy is its file's track. */
    fun shown(sid: Int, added: Map<Int, Int>): Int {
        val n = added[sid] ?: return sid
        return byTrack.entries.firstOrNull { it.value == n }?.key ?: sid
    }

    /** [all] as the menu and the policy see them: the copies left out (their file's tracks stand for them). */
    fun listed(all: List<MpvPlayer.Track>, added: Map<Int, Int>): List<MpvPlayer.Track> {
        if (byTrack.isEmpty()) return all
        val numbers = byTrack.values.toSet()
        return all.filter { it.type != "sub" || added[it.id] !in numbers }
    }

    /**
     * The `sid` a load opens on for the app's choice [sid] (null: mpv's own, then the policy
     * once open). With copies to come it is never a copied track (its copy is not there yet:
     * none until it is) and never mpv's own choice (that would take one).
     */
    fun loadSid(sid: Int?): Int? = if (byTrack.isEmpty() || (sid != null && sid !in byTrack)) sid else 0

    /** Without [ids], whose copy could not be added: read from the file after all. */
    fun without(ids: Collection<Int>): SubtitleCopies = SubtitleCopies(byTrack - ids.toSet())

    companion object {
        val NONE = SubtitleCopies(emptyMap())

        /** The copies [copies] stands for, by the mpv id of each file's track -> its server number. */
        fun of(copies: List<Sidecar>): Map<Int, Int> = copies.mapNotNull { c -> c.copyOf?.let { it to c.streamIndex } }.toMap()

        /**
         * What a load of [url] reads from copies: only the file itself, streamed from the
         * server. A conversion carries its subtitles in order (as SRT), a download reads its
         * own file: both keep their tracks.
         */
        fun forLoad(url: String, transcoded: Boolean, copies: Map<Int, Int>): SubtitleCopies =
            if (transcoded || !url.startsWith("http") || copies.isEmpty()) NONE else SubtitleCopies(copies)
    }
}

/**
 * The server's stream number in the name of a subtitle file saved beside a downloaded
 * video: `video.mkv` has `video.<language>.<number>.<ext>`, a name mpv does not match to
 * the video by itself. Null for any other file (the video, a file still being written).
 */
internal fun localSidecarIndex(videoName: String, fileName: String): Int? {
    val base = videoName.substringBeforeLast('.')
    if (fileName == videoName || !fileName.startsWith("$base.")) return null
    val parts = fileName.removePrefix("$base.").split('.')
    if (parts.size < 2 || parts.last().isEmpty()) return null
    return parts[parts.size - 2].takeIf { it.isNotEmpty() && it.length <= 9 && it.all(Char::isDigit) }?.toInt()
}

/**
 * The subtitle files saved beside a downloaded video ([names]: what its folder holds),
 * described as the download's own list of streams describes them; a file that list does
 * not know keeps the language in its name.
 */
internal fun localSidecars(videoPath: String, names: List<String>, subs: List<SubtitleInfo>): List<Sidecar> {
    val dir = videoPath.substringBeforeLast('/', "")
    val video = videoPath.substringAfterLast('/')
    return names.mapNotNull { name ->
        val index = localSidecarIndex(video, name) ?: return@mapNotNull null
        val path = if (dir.isEmpty()) name else "$dir/$name"
        subs.firstOrNull { it.isExternal && it.index == index }?.let { return@mapNotNull sidecarOf(it, path) }
        val parts = name.removePrefix(video.substringBeforeLast('.') + ".").split('.')
        val lang = parts.getOrNull(parts.size - 3)?.lowercase()?.takeIf { it != "und" }.orEmpty()
        Sidecar(index, path, SIDECAR_TITLE, lang, forced = false)
    }.sortedBy { it.streamIndex }.distinctBy { it.streamIndex }
}

/**
 * Where mpv reads a subtitle file from, for the load that is playing. The media token
 * normally travels as a header, set when the stream was opened, and the URL carries none:
 * the player's native side writes every URL it opens to the device log. Only when the
 * stream itself had to carry its token in the URL (an older server, [tokenInHeader] false)
 * does the subtitle's URL carry the same one. A file on the device needs none.
 */
internal fun sidecarSource(source: String, streamUrl: String?, tokenInHeader: Boolean): String {
    if (tokenInHeader || !source.startsWith("http")) return source
    val token = streamUrl?.substringAfter('?', "")?.split('&')?.firstOrNull { it.startsWith("mt=") && it.length > 3 } ?: return source
    return source + (if ('?' in source) "&" else "?") + token
}

/** mpv's `sub-add` flags: listed, never shown by the add itself (the player chooses, see [sidecarPlan]). */
internal fun sidecarFlags(forced: Boolean): String = if (forced) "auto+forced" else "auto"

/** What happens to the subtitles once a file's subtitle files have been added. */
internal sealed interface SidecarPlan {
    /** This one (the server's stream number) is shown. */
    data class Select(val streamIndex: Int) : SidecarPlan
    /** Nothing was chosen: the language policy looks again, now that they are there. */
    data object Policy : SidecarPlan
    /** A track of the file itself, or none, was chosen: they are only listed. */
    data object Leave : SidecarPlan
}

/**
 * Decides it as the file's own tracks are decided (see [subtitleStart]): the viewer's pick
 * in this session, then the item's saved choice, then the policy. [subs] is the server's
 * list of the item's subtitle streams, [sidecars] those of them that can be added.
 *
 * A pick is carried by language and kind. One made on an added file goes to an added file
 * again (the same number first, then the same title); one made on a track of the file
 * goes to an added file only where the file has no such track. A saved number that names
 * an added file is used on a transcode too: it is the server's number, not the stream's.
 */
internal fun sidecarPlan(subs: List<SubtitleInfo>, sidecars: List<Sidecar>, pick: TrackPick?, savedOff: Boolean, savedIndex: Int?): SidecarPlan {
    if (sidecars.isEmpty()) return SidecarPlan.Leave
    if (pick != null) {
        if (pick.off) return SidecarPlan.Leave
        val same = sidecars.filter { it.lang == pick.lang && MpvTracks.subtitleKind(it.title, it.forced) == pick.kind }
        val t = same.firstOrNull { it.streamIndex == pick.sidecar } ?: same.firstOrNull { it.title == pick.title } ?: same.firstOrNull()
            ?: return SidecarPlan.Leave
        val inFile = subs.any { !it.isExternal && it.effectiveLanguage == pick.lang && MpvTracks.subtitleKind(it.title, it.isForced) == pick.kind }
        return if (pick.sidecar != null || !inFile) SidecarPlan.Select(t.streamIndex) else SidecarPlan.Leave
    }
    if (savedOff) return SidecarPlan.Leave
    if (savedIndex != null && savedIndex > 0) {
        if (sidecars.any { it.streamIndex == savedIndex }) return SidecarPlan.Select(savedIndex)
        if (subs.any { !it.isExternal && it.index == savedIndex }) return SidecarPlan.Leave
    }
    return SidecarPlan.Policy
}

/**
 * The subtitle id a file is opened on when its subtitles will come from an added file:
 * none (0), so that no other track shows until the file is there. Else [preload] (see [preloadSid]).
 */
internal fun sidForLoad(plan: SidecarPlan, preload: Int?): Int? = if (plan is SidecarPlan.Select) 0 else preload

/**
 * May the language policy show an added subtitle file instead of its choice among the
 * file's own tracks ([ownLang]: that track's language, "" untagged, null when it chose
 * none)? Only when the file has nothing for the viewer: no track, one tagged with another
 * language than [viewerLang], or signs and songs alone ([ownSigns]) where the added file is
 * the dialogue ([besideSigns] false): the policy only comes to a signs track after the
 * dialogue, so it wanted the dialogue and the release has none (a dub with a signs track
 * and the full subtitles beside it opened on the signs, while the website showed the
 * dialogue). A track of dialogue in the viewer's language, or an untagged one, stays: the
 * styled subtitles inside a release are not replaced by a plain file beside it (the viewer
 * can still pick that file).
 */
internal fun policyTakesSidecar(ownLang: String?, viewerLang: String, ownSigns: Boolean = false, besideSigns: Boolean = false): Boolean {
    if (ownLang == null) return true
    if (ownSigns && !besideSigns) return true
    if (ownLang.isEmpty() || ownLang == "und" || viewerLang.isEmpty()) return false
    return Languages.canonical(ownLang) != Languages.canonical(viewerLang)
}

/**
 * What mpv's native-HDR output says when it gives the subtitle surface up (Roxy's patch to
 * mpv, tools/libmpv-patches/mpv: a surface that is not one it can draw on).
 */
internal val SUBTITLE_SURFACE_REFUSALS = listOf("The subtitle surface has the wrong format", "The subtitle surface cannot be used")

/**
 * mpv gave the subtitle surface up ([prefix], [line]: one of its log lines). On the way it
 * may have had to show a buffer it could not write: Android gives a locked buffer back only
 * by showing it. mpv cannot take that back, so the page takes the surface away.
 */
internal fun subtitleSurfaceRefused(prefix: String, line: String): Boolean =
    prefix.startsWith("vo/mediacodec_embed") && SUBTITLE_SURFACE_REFUSALS.any { it in line }

/**
 * [f] with its text in a file of [dir] (one at a time: the last one's goes), read from the
 * server by [http], which signs in by itself; null when it could not be had. Never on the main
 * thread.
 */
internal fun keepSubtitles(f: Sidecar, dir: java.io.File, http: okhttp3.OkHttpClient): Sidecar? = try {
    // (Its own client unpacks what comes packed, asked for as it asks: see subtitleAddress.)
    http.newCall(okhttp3.Request.Builder().url(f.source.substringBefore('?')).build()).execute().use { r ->
        if (!r.isSuccessful) null else {
            dir.deleteRecursively()
            dir.mkdirs()
            val to = java.io.File(dir, "${System.nanoTime()}-${f.streamIndex}")
            val n = r.body.byteStream().use { tv.roxy.tv.data.downloads.copyAtMost(it, to, tv.roxy.tv.data.downloads.maxSidecarBytes) }
            if (n in 1..tv.roxy.tv.data.downloads.maxSidecarBytes) f.copy(source = to.path) else { to.delete(); null }
        }
    }
} catch (e: java.io.IOException) {
    timber.log.Timber.i("subtitle file %d is not kept: %s", f.streamIndex, e.message)
    null
}
