package tv.roxy.tv.music

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import timber.log.Timber
import tv.roxy.tv.api.ApiException
import tv.roxy.tv.api.Lyrics
import tv.roxy.tv.api.MusicTrack
import java.io.File

/*
 * What travels with a song kept on the phone beside its sound (offline audit 2026-12-20,
 * OM-4): its cover, its words and its shape. A kept song played on a plane had no cover on
 * the lock screen, in the notification or in a car (the system's controls fetched it from
 * the server, with no copy), no words, and a flat seek bar. Finamp keeps images and lyrics
 * as part of a download; Tempo kept no cover with one, and that is the thing to avoid.
 */

/** The width a kept cover is fetched at: the system's controls' own (SESSION_COVER_PX), which a car's smaller one reads as well. */
const val KEPT_COVER_PX = 640

/**
 * The covers, words and shapes of the kept songs, in a folder beside them. A cover is kept
 * once for every song that shows it (an album's songs share theirs), and goes when no kept
 * song shows it; a song's words and shape go with the song. Fetching any of them is a
 * nicety: one that fails leaves the song kept as it is, and is tried again the next time
 * the songs are looked over ([fill]).
 */
class KeptExtras(
    private val dir: File,
    /** Brings the cover named [art] into [to] (the app's own sign-in goes with it). */
    private val fetchCover: suspend (art: String, to: File) -> Unit,
    /** The song's words (an ApiException with 404 when it has none). */
    private val fetchLyrics: suspend (id: String) -> Lyrics,
    /** The song's shape. */
    private val fetchWave: suspend (id: String) -> List<Int>,
) {
    private val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
    private val covers = File(dir, "covers")
    private val words = File(dir, "words")
    private val shapes = File(dir, "shapes")

    /** A song's id as a file's name: letters and digits only (as the kept copies' own names). */
    private fun name(id: String) = id.toByteArray().joinToString("") { "%02x".format(it) }

    private fun coverFile(art: String) = File(covers, "$art.img")
    private fun wordsFile(id: String) = File(words, name(id) + ".json")
    private fun shapeFile(id: String) = File(shapes, name(id) + ".json")

    /**
     * The names of the covers in the folder, once it was read ([readCovers]). Every cover the
     * music side draws asks whether it is here, with the server there too, and most are not:
     * those are answered without a look at the disk.
     */
    private val here = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    @Volatile private var read = false

    /** Reads which covers are here. Off the main thread, once, at the start; until then each is looked for on the disk. */
    fun readCovers() {
        covers.list()?.forEach { if (it.endsWith(".img")) here += it.removeSuffix(".img") }
        read = true
    }

    /** The kept cover named [art], when it is on the phone. */
    fun cover(art: String?): File? {
        if (art == null || !CoverProvider.artName(art) || read && art !in here) return null
        return coverFile(art).takeIf { it.isFile && it.length() > 0 }
    }

    /** The kept words of the song [id], when they are on the phone. */
    fun lyrics(id: String): Lyrics? = wordsFile(id).takeIf { it.isFile }?.let { f -> runCatching { json.decodeFromString(Lyrics.serializer(), f.readText()) }.getOrNull() }

    /** The kept shape of the song [id], when it is on the phone. */
    fun wave(id: String): List<Int>? = shapeFile(id).takeIf { it.isFile }?.let { f -> runCatching { json.decodeFromString(ListSerializer(Int.serializer()), f.readText()) }.getOrNull() }

    /**
     * Fetches what [track] has and is not on the phone yet: its cover, its words (where the
     * library says it has some) and its shape. False when the server could not be reached
     * (the caller stops looking over the others for now); a refusal or a song with none of
     * one of them is no failure.
     */
    suspend fun keep(track: MusicTrack): Boolean = one.withLock {
        val art = track.art?.takeIf(CoverProvider::artName)
        if (art != null && cover(art) == null && !step("a cover") { into(coverFile(art)) { fetchCover(art, it) }; here += art }) return@withLock false
        if (track.lyrics != null && !wordsFile(track.id).isFile && !step("words") { write(wordsFile(track.id), json.encodeToString(Lyrics.serializer(), fetchLyrics(track.id))) }) return@withLock false
        if (!shapeFile(track.id).isFile && !step("a shape") { write(shapeFile(track.id), json.encodeToString(ListSerializer(Int.serializer()), fetchWave(track.id))) }) return@withLock false
        true
    }

    /** One song's things at a time: the fetching of the songs and a look over them all ([fill]) can come to the same cover at once. */
    private val one = Mutex()

    /** One of a song's things: false only when the server could not be reached (an answer, even a refusal, is not that). */
    private suspend fun step(what: String, fetch: suspend () -> Unit): Boolean = try {
        fetch()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: ApiException) {
        Timber.i("music: %s of a kept song was not sent (%d)", what, e.code)
        true
    } catch (e: Exception) {
        Timber.i("music: %s of a kept song could not be fetched (%s)", what, e.message)
        e !is java.io.IOException
    }

    /** Brings a file into [to] whole or not at all. */
    private suspend fun into(to: File, fetch: suspend (File) -> Unit) {
        to.parentFile?.mkdirs()
        val part = File(to.path + ".part")
        try {
            fetch(part)
            if (part.length() <= 0 || !part.renameTo(to)) throw java.io.IOException("not kept")
        } finally {
            part.delete()
        }
    }

    private fun write(to: File, text: String) {
        if (!writeWhole(to, text, sync = false)) throw IllegalStateException("could not be written")
    }

    /** The song [id] is no longer kept: its words and shape go. (Its cover goes with [sweep], when no kept song shows it.) */
    fun gone(id: String) {
        wordsFile(id).delete()
        shapeFile(id).delete()
    }

    /** The covers no kept song shows ([shown]: the names of those the kept songs show) go. */
    fun sweep(shown: Set<String>) {
        covers.listFiles()?.forEach { f ->
            val art = f.name.removeSuffix(".img")
            if (f.name.endsWith(".img") && art !in shown) { f.delete(); here -= art }
        }
    }

    /**
     * Looks over [kept] (the songs whose copies are on the phone) and fetches what is missing
     * of each, one at a time, until the server cannot be reached. Songs kept before this
     * was done (or whose things failed) get theirs here. False when it stopped before the last.
     */
    suspend fun fill(kept: List<MusicTrack>): Boolean {
        for (t in kept) if (!keep(t)) return false
        return true
    }
}

/**
 * Brings the picture at [url] into [to] with the app's own client (its sign-in), at most
 * [COVER_MOST_BYTES]. A refusal is an answer (ApiException), told apart from no answer.
 */
suspend fun fetchCoverInto(http: okhttp3.OkHttpClient, url: String, to: File) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
    http.newCall(okhttp3.Request.Builder().url(url).build()).execute().use { resp ->
        if (!resp.isSuccessful) throw ApiException(resp.code, "cover: HTTP ${resp.code}")
        to.writeBytes(readAtMost(resp.body.source(), COVER_MOST_BYTES))
    }
}
