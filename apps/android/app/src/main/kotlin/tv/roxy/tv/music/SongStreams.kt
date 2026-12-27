package tv.roxy.tv.music

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import tv.roxy.tv.api.MusicTrack
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/*
 * Which bytes a song is fetched as. The player's items name the song's plain stream
 * (MusicPlayer.songItem); each time the player opens one, [SongStreams] says what is read
 * instead: the copy kept on the phone; on mobile data, a conversion at the quality chosen
 * for it; an MP3 with its seek table in front (?seek=frames); or the file as it is. And on
 * any line that turns out too slow for the song (SlowLine.kt), a conversion it does carry.
 */

/** The file as it is. */
const val QUALITY_ORIGINAL = "original"

/**
 * The qualities a song can be streamed at on mobile data, in the list's order: the
 * setting, its name, what it is (the web's, apps/web/src/music/prefs.ts QUALITIES).
 */
val SONG_QUALITIES = listOf(
    Triple(QUALITY_ORIGINAL, "Original", "The file as it is"),
    Triple("320", "High", "About 320 kbit/s"),
    Triple("192", "Normal", "About 192 kbit/s"),
    Triple("128", "Low", "About 128 kbit/s"),
    Triple("96", "Data saver", "About 96 kbit/s"),
)

/**
 * The quality on mobile data until it is changed: High. A 24-bit FLAC of the library is
 * about 2.9 Mbit/s (1.3 GB an hour), and as Opus at 256 kbit/s is no different to hear; an
 * MP3 at 320 kbit/s or less is sent as it is (six-area audit M4).
 */
const val MOBILE_QUALITY_AT_FIRST = "320"

/** A setting as it was kept, made one of [SONG_QUALITIES] (anything else: the first setting). */
fun songQuality(kept: String?): String = SONG_QUALITIES.firstOrNull { it.first == kept }?.first ?: MOBILE_QUALITY_AT_FIRST

/** What a song is converted to: the format and its kbit/s. */
data class Conversion(val format: String, val kbps: Int)

/**
 * The web's rule (chooseStream in apps/web/src/music/stream.ts) for a player that plays
 * every kind of file: at [quality] ([QUALITY_ORIGINAL] or kbit/s), the file as it is (null)
 * when it is lossy and already at or under what is asked (with a little room: a file of
 * 330 kbit/s is "320"); else Opus at that rate (at most 256: past it Opus is as good as it
 * gets).
 */
fun conversionFor(t: MusicTrack, quality: String): Conversion? {
    val kbps = quality.toIntOrNull() ?: return null
    val has = Math.round((t.bitrate ?: 0) / 1000.0).toInt()
    if (!t.lossless && has > 0 && has <= kbps * 1.15) return null
    return Conversion("opus", minOf(kbps, 256))
}

/** A song's stream asked for converted. */
fun convertedStream(plain: Uri, c: Conversion): Uri = plain.buildUpon().appendQueryParameter("format", c.format).appendQueryParameter("bitrate", c.kbps.toString()).build()

/** An MP3's stream with the seek table at every frame in front (the server's music/mp3seek.go; six-area audit M1). */
fun framesStream(plain: Uri): Uri = plain.buildUpon().appendQueryParameter("seek", "frames").build()

/** Whether a song's file is an MP3 (sent with its seek table: [framesStream]). */
fun isMp3(t: MusicTrack): Boolean = t.container == "mp3"

/** How long a song whose conversion failed is fetched as it is (the web's PLAIN_ONLY_MS). */
const val PLAIN_ONLY_MS = 10 * 60 * 1000L

/**
 * Says, at each opening of a song by the player, what is read. Asked on the player's
 * loading threads.
 *
 * The choice is made when the song is opened from its start, and kept for the openings
 * in the middle of that play (a seek, the rest after a dropped connection): those ask for
 * a place in the bytes the song was begun with, and a conversion, a seek table in front
 * and the file as it is are other bytes. (A phone that leaves the Wi-Fi in the middle of
 * a song goes on with that song as it began; the next one is chosen on mobile data.)
 */
@OptIn(UnstableApi::class)
class SongStreams(
    /** The copy of the song kept on the phone, if there is one. */
    private val kept: (id: String) -> File?,
    /** What the library says of the song (the queue's), if it is known. */
    private val trackOf: (id: String) -> MusicTrack?,
    /** The phone is on a network that is paid for by the byte (mobile data). */
    private val metered: () -> Boolean,
    /** The quality chosen for mobile data. */
    private val quality: () -> String,
    private val now: () -> Long = android.os.SystemClock::elapsedRealtime,
    /** The way to the server ("tailscale mobile"): what is found out about one says nothing of another. */
    private val way: () -> String = { "" },
) {
    private val limit = LineLimit(now, way)
    /** What each song was opened as at its last start. */
    private val chosen = ConcurrentHashMap<String, Uri>()
    private val plainSince = ConcurrentHashMap<String, Long>()

    /** What the player reads for [spec]: the same spec for anything that is not a song's plain stream. */
    fun resolve(spec: DataSpec): DataSpec {
        val id = songOfStream(spec.uri.pathSegments, spec.uri.encodedQuery) ?: return spec
        if (spec.position > 0) chosen[id]?.let { return spec.withUri(it) }
        val to = choose(id, spec.uri)
        chosen[id] = to
        return if (to == spec.uri) spec else spec.withUri(to)
    }

    private fun choose(id: String, plain: Uri): Uri {
        kept(id)?.let { return Uri.fromFile(it) }
        val t = trackOf(id) ?: return plain
        val c = if (plainOnly(id)) null else conversionFor(t, lighterOf(if (metered()) quality() else QUALITY_ORIGINAL, limit.kbps))
        return when {
            c != null -> convertedStream(plain, c)
            isMp3(t) -> framesStream(plain)
            else -> plain
        }
    }

    private fun plainOnly(id: String) = plainSince[id]?.let { now() - it < PLAIN_ONLY_MS } == true

    /**
     * The song [id] ran dry and comes at [part] of the speed it plays at: from here on songs
     * are asked for as light as the line carries, for a while ([LineLimit]). True: this one
     * can be had lighter than it was opened, so it is to be opened again.
     */
    fun tooSlow(id: String, part: Double): Boolean {
        val open = chosen[id] ?: return false
        val t = trackOf(id) ?: return false
        if (open.scheme == "file" || plainOnly(id)) return false
        val has = open.getQueryParameter("bitrate")?.toIntOrNull() ?: Math.round((t.bitrate ?: 0) / 1000.0).toInt()
        val to = lighterFor(has, part) ?: return false
        if (conversionFor(t, to.toString()) == null) return false
        limit.set(to)
        chosen.remove(id)
        return true
    }

    /** Whether songs are asked for lighter than the setting says, for the line's sake. */
    val lighter: Boolean get() = limit.kbps != null

    /** Whether the song [id] was last begun as a conversion. */
    fun converted(id: String): Boolean = chosen[id]?.getQueryParameter("format") != null

    /** The song [id]'s conversion failed: it is fetched as it is for a while. */
    fun plainFor(id: String) {
        plainSince[id] = now()
        chosen.remove(id)
    }
}
