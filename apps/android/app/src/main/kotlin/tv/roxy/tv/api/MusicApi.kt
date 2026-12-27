package tv.roxy.tv.api

import kotlinx.serialization.Serializable

/**
 * The music half of Roxy Server's API (docs/api/music.md): what the library holds, as the
 * caller's profile sees it (its favourites, its listens, its playlists). Reached as
 * [RoxyApi.music]; every call goes through that client, so it carries the same sign-in and
 * profile and fails with the same errors.
 *
 * Fields the server leaves out are null or empty here: a song with no album has no
 * `albumId`, one not measured yet has no `loudness`.
 */
class MusicApi(private val api: RoxyApi) : MusicActions, MusicBrowse, DiscoverCalls {

    /**
     * Told of the songs, albums and artists in every answer read from the server (each as
     * its id and whether it is a favourite), and of when the answer was asked for ([tick]).
     * For what holds a word of its own about some of them (a heart just pressed:
     * music/Hearts.kt) and must know when the server's word is the later one. **A new read
     * that returns songs, albums or artists goes through [told], or hearts drawn from it
     * never give way to the server's.**
     */
    var rowsSeen: ((asked: Long, kind: String, rows: List<Pair<String, Boolean>>) -> Unit)? = null

    /** The count that puts a question and a saving in order (Hearts.tick). */
    var tick: () -> Long = { 0 }

    /**
     * A kept song's words and shape as they were kept with it (music/KeptExtras.kt), for when
     * the server cannot be reached (offline audit OM-4: away, the words and the shape of a kept
     * song were the server's alone). Null: none.
     */
    var keptLyrics: ((String) -> Lyrics?)? = null
    var keptWave: ((String) -> List<Int>?)? = null

    private suspend fun <T> told(
        read: suspend () -> T,
        tracks: (T) -> List<MusicTrack> = { emptyList() }, albums: (T) -> List<MusicAlbum> = { emptyList() }, artists: (T) -> List<MusicArtist> = { emptyList() },
    ): T {
        val seen = rowsSeen ?: return read()
        val asked = tick()
        val answer = read()
        tracks(answer).takeIf { it.isNotEmpty() }?.let { rows -> seen(asked, "track", rows.map { it.id to it.favorite }) }
        albums(answer).takeIf { it.isNotEmpty() }?.let { rows -> seen(asked, "album", rows.map { it.id to it.favorite }) }
        artists(answer).takeIf { it.isNotEmpty() }?.let { rows -> seen(asked, "artist", rows.map { it.id to it.favorite }) }
        return answer
    }

    /** Gives a song, an album or an artist ([kind]: track, album, artist) the profile's heart, or takes it back. */
    suspend fun favorite(kind: String, id: String, on: Boolean) {
        api.send<Unit>(if (on) "POST" else "DELETE", "/v1/music/favorites/" + kind.inPath() + "/" + id.inPath(), null, null)
    }

    /** What the music Home shows, and the library's counts: `counts.tracks` is 0 on a server with no music. */
    override suspend fun home(): MusicHome = told(
        { api.read("/v1/music", MusicHome.serializer()) },
        tracks = { it.recentlyPlayed + it.mostPlayed + it.recentlyAdded.mapNotNull { e -> e.track } }, albums = { it.recentlyAdded.mapNotNull { e -> e.album } },
    )

    /** The library's counters: compared for equality, they say whether what a page holds is still right. */
    suspend fun version(): MusicVersion = api.read("/v1/music/version", MusicVersion.serializer())

    /** The profile's listening log, the latest listen first: every listen that was counted, a song heard twice being there twice. */
    suspend fun plays(limit: Int): List<MusicPlay> =
        told({ api.read("/v1/music/plays" + query("limit" to limit), PlayLog.serializer()) }, tracks = { log -> log.plays.map { it.track } }).plays

    suspend fun tracks(q: TracksQuery = TracksQuery()): TrackPage = told({ api.read("/v1/music/tracks" + q.asQuery(), TrackPage.serializer()) }, tracks = { it.tracks })

    /** Every song [q] finds, read in pages (see [wholeList]). */
    override suspend fun allTracks(q: TracksQuery): List<MusicTrack> =
        wholeList({ it.id }) { offset, seed -> tracks(q.copy(seed = seed ?: q.seed, limit = PAGE, offset = offset)).let { ListPage(it.tracks, it.total, it.shape ?: it.version, it.seed) } }

    /**
     * The songs of these ids that are there, in no order of its own: one that does not come
     * back is gone from the library (docs/api/music.md, "Songs that are gone"). Asked for
     * [IDS_AT_ONCE] at a time, as the web does: an id is 35 characters of an address, and
     * five hundred of them are more address than a proxy in front of the server may take.
     */
    override suspend fun tracksByIds(ids: List<String>): List<MusicTrack> =
        ids.distinct().chunked(IDS_AT_ONCE).flatMap { part -> tracks(TracksQuery(ids = part.joinToString(","), limit = IDS_AT_ONCE)).tracks }

    suspend fun albums(q: AlbumsQuery = AlbumsQuery()): AlbumPage = told({ api.read("/v1/music/albums" + q.asQuery(), AlbumPage.serializer()) }, albums = { it.albums })

    override suspend fun allAlbums(q: AlbumsQuery): List<MusicAlbum> =
        wholeList({ it.id }) { offset, seed -> albums(q.copy(seed = seed ?: q.seed, limit = PAGE, offset = offset)).let { ListPage(it.albums, it.total, it.shape ?: it.version, it.seed) } }

    suspend fun artists(q: ArtistsQuery = ArtistsQuery()): ArtistPage = told({ api.read("/v1/music/artists" + q.asQuery(), ArtistPage.serializer()) }, artists = { it.artists })

    override suspend fun allArtists(q: ArtistsQuery): List<MusicArtist> =
        wholeList({ it.id }) { offset, seed -> artists(q.copy(seed = seed ?: q.seed, limit = PAGE, offset = offset)).let { ListPage(it.artists, it.total, it.shape ?: it.version, it.seed) } }

    /** Every genre the songs name, by name. */
    suspend fun genres(): List<MusicGenre> = api.read("/v1/music/genres", GenreList.serializer()).genres

    /** An album's page. It comes with a page of songs at most: one that came full is read on. */
    override suspend fun album(id: String): AlbumDetail {
        val r = told({ api.read("/v1/music/albums/" + id.inPath(), AlbumDetail.serializer()) }, tracks = { it.tracks }, albums = { listOf(it.album) })
        return if (r.tracks.size < PAGE) r else r.copy(tracks = allTracks(TracksQuery(album = id, sort = "album")))
    }

    /** An artist's page: the songs they are credited on, the most played first, and their albums. */
    override suspend fun artist(id: String): ArtistDetail {
        val r = told({ api.read("/v1/music/artists/" + id.inPath(), ArtistDetail.serializer()) }, tracks = { it.tracks }, albums = { it.albums }, artists = { listOf(it.artist) })
        return if (r.tracks.size < PAGE) r else r.copy(tracks = allTracks(TracksQuery(artist = id, sort = "plays")))
    }

    /** The profile's own playlists, the one changed last first. */
    override suspend fun playlists(): List<MusicPlaylist> = api.read("/v1/music/playlists", PlaylistList.serializer()).playlists

    /**
     * Makes a playlist named [name] that starts with the songs [trackIds], in that order.
     * Refused by name (ApiException.serverCode): `too_many_playlists`, `too_many_songs`,
     * `playlists_full`.
     */
    override suspend fun createPlaylist(name: String, trackIds: List<String>): MusicPlaylist =
        api.send("POST", "/v1/music/playlists", kotlinx.serialization.json.buildJsonObject { put("name", kotlinx.serialization.json.JsonPrimitive(name)); put("trackIds", ids(trackIds)) }.toString(), MusicPlaylist.serializer())!!

    /** Adds songs at the end of a playlist, in that order. One that is in it already is added again; one that is not in the library is left out. */
    override suspend fun addToPlaylist(id: String, trackIds: List<String>): MusicPlaylist =
        api.send("POST", "/v1/music/playlists/" + id.inPath() + "/tracks", kotlinx.serialization.json.buildJsonObject { put("trackIds", ids(trackIds)) }.toString(), MusicPlaylist.serializer())!!

    private fun ids(list: List<String>) = kotlinx.serialization.json.JsonArray(list.map { kotlinx.serialization.json.JsonPrimitive(it) })

    override suspend fun renamePlaylist(id: String, name: String): MusicPlaylist =
        api.send("PATCH", "/v1/music/playlists/" + id.inPath(), kotlinx.serialization.json.buildJsonObject { put("name", kotlinx.serialization.json.JsonPrimitive(name)) }.toString(), MusicPlaylist.serializer())!!

    /** Deletes a playlist. Its songs stay in the library. */
    override suspend fun deletePlaylist(id: String) {
        api.send<Unit>("DELETE", "/v1/music/playlists/" + id.inPath(), null, null)
    }

    /** Takes entries out of a playlist, each by its own id ([MusicTrack.entryId]): a song that is in it twice has two. */
    override suspend fun removeFromPlaylist(id: String, entryIds: List<Long>): MusicPlaylist =
        api.send(
            "POST", "/v1/music/playlists/" + id.inPath() + "/remove",
            kotlinx.serialization.json.buildJsonObject { put("entryIds", kotlinx.serialization.json.JsonArray(entryIds.map { kotlinx.serialization.json.JsonPrimitive(it) })) }.toString(), MusicPlaylist.serializer(),
        )!!

    /**
     * A song's words: `lines`, each with when it starts when they are `synced`. 404 (an
     * ApiException) when the song has none. No longer than a page can draw ([boundedLyrics]).
     */
    suspend fun lyrics(id: String): Lyrics = keptIfAway({ keptLyrics?.invoke(id) }) { boundedLyrics(api.read("/v1/music/tracks/" + id.inPath() + "/lyrics", Lyrics.serializer())) }

    /**
     * The song's shape: levels from 0 to 255 from its start to its end (docs/api/music.md), for a seek bar drawn as the song.
     * A kept song's is the one on the phone: it is of the copy that plays, and does not change.
     */
    suspend fun waveform(id: String): List<Int> = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { keptWave?.invoke(id) } ?: api.read("/v1/music/tracks/" + id.inPath() + "/waveform", WaveLevels.serializer()).levels

    /** [read] from the server; when it cannot be reached (no answer: not a refusal), what was kept on the phone ([kept]) if there is any. */
    private suspend fun <T> keptIfAway(kept: () -> T?, read: suspend () -> T): T = try {
        read()
    } catch (e: java.io.IOException) {
        if (e is ApiException) throw e
        kept() ?: throw e
    }

    /** A radio: songs that go with one song, album or artist, picked by the server (docs/api/music.md, "Radio"). Not the same list every time. */
    override suspend fun radio(of: RadioOf, limit: Int): List<MusicTrack> =
        told({ api.read("/v1/music/radio" + query(of.kind to of.id, "limit" to limit, "seed" to of.seed), RadioAnswer.serializer()) }, tracks = { it.tracks }).tracks

    /** A playlist and its songs in its order; each carries its place ([MusicTrack.entryId]). */
    override suspend fun playlist(id: String): PlaylistDetail = told({ api.read("/v1/music/playlists/" + id.inPath(), PlaylistDetail.serializer()) }, tracks = { it.tracks })

    /** A few artists, albums and songs for [words]: every word must be found. */
    override suspend fun search(words: String): MusicSearch =
        told({ api.read("/v1/music/search" + query("q" to words), MusicSearch.serializer()) }, tracks = { it.tracks }, albums = { it.albums }, artists = { it.artists })

    /**
     * Counts one listen of a song, counted by the player at [at] (Unix ms). Sent again after
     * a lost answer it is the same listen: the time names it, and the answer then says
     * `counted: false`. [profileId]: the profile that listened, when the report is sent
     * later than it was made.
     */
    suspend fun played(id: String, at: Long, profileId: String? = null): Played =
        api.send("POST", "/v1/music/tracks/" + id.inPath() + "/played", """{"at":$at}""", Played.serializer(), profileId)!!

    // ---- a listening history brought in from a Google Takeout (music/Takeout.kt) ----

    /** What the profile's imported history came to. */
    suspend fun importState(): ImportSummary = api.read("/v1/music/import", ImportSummary.serializer())

    /** Entries of a Takeout's history file, each as the file has it (JSON text), at most [tv.roxy.tv.music.TAKEOUT_PIECE]. */
    suspend fun importTakeout(entries: List<String>): ImportSent =
        api.send("POST", "/v1/music/import/takeout", entries.joinToString(",", prefix = "{\"entries\":[", postfix = "]}"), ImportSent.serializer())!!

    /** Matches what was sent to the library and counts its listens; [video] (when given) is kept as the profile's choice. */
    suspend fun importMatch(video: Boolean? = null): ImportSummary =
        api.send("POST", "/v1/music/import/match", if (video == null) "{}" else """{"video":$video}""", ImportSummary.serializer())!!

    /** The names the profile said its history gives artists of the library ("Lilas" for 幾田りら). */
    suspend fun importAliases(): List<ImportAlias> = api.read("/v1/music/import/aliases", ImportAliases.serializer()).aliases

    /** Says the history's [name] is the artist [artistId] ("" takes it back) and matches again: the listens it brought go or move with it. */
    suspend fun setImportAlias(name: String, artistId: String): ImportSummary =
        api.send(
            "PUT", "/v1/music/import/aliases",
            kotlinx.serialization.json.buildJsonObject { put("name", kotlinx.serialization.json.JsonPrimitive(name)); put("artistId", kotlinx.serialization.json.JsonPrimitive(artistId)) }.toString(),
            ImportSummary.serializer(),
        )!!

    /** What was taken for a song under another title or artist's name, played most first. */
    suspend fun importMatches(): List<ImportMatch> = api.read("/v1/music/import/matches", ImportMatches.serializer()).matches

    /** The profile's year in music ([year] null: the current one), counted in the time zone [tz] ("America/Chicago"). */
    suspend fun wrapped(year: Int?, tz: String): Wrapped =
        api.read("/v1/music/wrapped" + query("year" to year, "tz" to tz), Wrapped.serializer())

    /** Takes the import back: its listens go, the players' own stay. */
    suspend fun importForget(): ImportForgot = api.send("DELETE", "/v1/music/import", null, ImportForgot.serializer())!!

    /**
     * What this player is doing, for the owner's "Now playing" page and nothing else (it
     * counts no listen and keeps no place). [state]: playing, paused or stopped; [player] is
     * this player's own name and [seq] a number that grows with each of its reports, so the
     * server takes them in the order they were made.
     */
    suspend fun playing(trackId: String?, state: String, positionMs: Long, player: String, seq: Long) {
        val body = kotlinx.serialization.json.buildJsonObject {
            if (trackId != null) { put("trackId", kotlinx.serialization.json.JsonPrimitive(trackId)); put("positionMs", kotlinx.serialization.json.JsonPrimitive(positionMs)) }
            put("state", kotlinx.serialization.json.JsonPrimitive(state))
            put("player", kotlinx.serialization.json.JsonPrimitive(player))
            put("seq", kotlinx.serialization.json.JsonPrimitive(seq))
        }
        api.send<Unit>("POST", "/v1/music/playing", body.toString(), null)
    }

    /**
     * A cover's address, or null when there is no picture. Its content never changes (the
     * name is the picture's own hash). [widthPx] is taken to the next of the server's few
     * fixed widths.
     */
    fun artUrl(hash: String?, widthPx: Int? = null): String? {
        // A picture's name is letters and digits. Anything else is no picture: it would
        // otherwise go into an address as it is.
        if (hash == null || !ART_NAME.matches(hash)) return null
        return api.baseUrl + "/v1/music/art/" + hash + (if (widthPx != null && widthPx > 0) "?w=${serverWidth(widthPx)}" else "")
    }

    // ---- music Discover (docs/api/music-discover.md; the answers are in MusicDiscover.kt) ----
    //
    // A suggestion is no row of the library, but a song that arrived, or that the library has
    // after all, comes as the library's own song inside its card or its get: every read here
    // goes through [told] with those songs, as every read that returns songs must.

    private fun songsOf(cards: List<DiscoverCard>): List<MusicTrack> = cards.mapNotNull { it.track } + cards.mapNotNull { it.get?.track }
    private fun arrived(gets: List<DiscoverGet>): List<MusicTrack> = gets.mapNotNull { it.track }

    override suspend fun discover(): DiscoverPage =
        told({ api.read("/v1/music/discover", DiscoverPage.serializer()) }, tracks = { p -> songsOf(p.rows.flatMap { it.items }) + arrived(p.gets) })

    override suspend fun discoverSearch(words: String): DiscoverFound =
        told({ api.read("/v1/music/discover/search" + query("q" to words), DiscoverFound.serializer()) }, tracks = { songsOf(it.songs) + it.here })

    override suspend fun discoverArtist(ref: String): DiscoverArtistPage =
        told({ api.read("/v1/music/discover/artists/" + ref.inPath(), DiscoverArtistPage.serializer()) }, tracks = { songsOf(it.songs) })

    override suspend fun discoverAlbum(ref: String): DiscoverAlbumPage =
        told({ api.read("/v1/music/discover/albums/" + ref.inPath(), DiscoverAlbumPage.serializer()) }, tracks = { songsOf(it.songs) })

    override suspend fun discoverSimilar(ref: String): DiscoverSimilar =
        told({ api.read("/v1/music/discover/songs/" + ref.inPath() + "/similar", DiscoverSimilar.serializer()) }, tracks = { songsOf(it.items + it.song) })

    override suspend fun discoverGets(): DiscoverGets =
        told({ api.read("/v1/music/discover/gets", DiscoverGets.serializer()) }, tracks = { arrived(it.gets) })

    /**
     * Asks for a card's song. What the card shows goes with its ref: the server uses it only
     * when it no longer remembers the card (it was started since the card was read).
     */
    override suspend fun discoverGet(card: DiscoverCard): DiscoverGet {
        val body = kotlinx.serialization.json.buildJsonObject {
            put("ref", kotlinx.serialization.json.JsonPrimitive(card.ref))
            put("title", kotlinx.serialization.json.JsonPrimitive(card.title))
            put("artists", kotlinx.serialization.json.JsonArray(card.artists.map { kotlinx.serialization.json.JsonPrimitive(it.name) }))
            card.album?.title?.takeIf { it.isNotEmpty() }?.let { put("album", kotlinx.serialization.json.JsonPrimitive(it)) }
            card.seconds?.let { put("seconds", kotlinx.serialization.json.JsonPrimitive(it)) }
            card.art?.let { put("art", kotlinx.serialization.json.JsonPrimitive(it)) }
        }
        return told({ api.send("POST", "/v1/music/discover/gets", body.toString(), DiscoverGet.serializer())!! }, tracks = { listOfNotNull(it.track) })
    }

    override suspend fun discoverGiveUp(id: String) {
        api.send<Unit>("DELETE", "/v1/music/discover/gets/" + id.inPath(), null, null)
    }

    override suspend fun discoverHide(card: DiscoverCard, undo: Boolean) {
        val body = kotlinx.serialization.json.buildJsonObject {
            put("kind", kotlinx.serialization.json.JsonPrimitive(card.kind))
            put("title", kotlinx.serialization.json.JsonPrimitive(card.title))
            put("artists", kotlinx.serialization.json.JsonArray(card.artists.map { kotlinx.serialization.json.JsonPrimitive(it.name) }))
            if (undo) put("undo", kotlinx.serialization.json.JsonPrimitive(true))
        }
        api.send<Unit>("POST", "/v1/music/discover/hide", body.toString(), null)
    }

    /**
     * The address of a suggestion's picture: the server's own copy of what the source named,
     * never the source's address. Null when there is no picture, or its key is not a key.
     * [widthPx] is taken to the next of the server's few fixed widths, as every picture's is.
     */
    fun discoverArtUrl(key: String?, widthPx: Int? = null): String? {
        if (key == null || !SOURCE_NAME.matches(key)) return null
        return api.baseUrl + "/v1/music/discover/art/" + key.inPath() + (if (widthPx != null && widthPx > 0) "?w=${serverWidth(widthPx)}" else "")
    }

    companion object {
        /** The most rows a list answers with at once (docs/api/music.md "Pages"). */
        const val PAGE = 1000
        private val ART_NAME = Regex("^[0-9A-Za-z_-]{1,128}$")
    }
}

/** One page of a list as [wholeList] reads it: its rows, how many the whole list has, the state it was read from, and a random order's seed. */
class ListPage<T>(val rows: List<T>, val total: Int, val state: Long?, val seed: Long?)

/** How often a list read in pages is started over because the library changed under it. */
private const val RESTARTS = 2

/**
 * A whole list, read in pages. Each page says which state of the library it was read from
 * (the server's `shape`: what can change which rows a list has or their order). When that
 * moves between two pages a row may have been skipped or have come twice, so the read
 * starts over: twice at most, since a library being read from disk keeps moving and then
 * the list as it came is better than none. A row comes once ([key]): on that last try one
 * that slid from a page onto the next would otherwise be there twice.
 *
 * A random order is named by its first page's seed: asked for again without it, every page
 * would be a page of another order.
 */
suspend fun <T> wholeList(key: (T) -> String, page: suspend (offset: Int, seed: Long?) -> ListPage<T>): List<T> {
    var attempt = 0
    while (true) {
        val out = ArrayList<T>()
        val seen = HashSet<String>()
        var asked = 0
        var state: Long? = null
        var seed: Long? = null
        var moved = false
        while (true) {
            val r = page(asked, seed)
            if (asked > 0 && attempt < RESTARTS && r.state != state) { moved = true; break }
            state = r.state
            if (seed == null) seed = r.seed
            asked += r.rows.size
            for (row in r.rows) if (seen.add(key(row))) out += row
            if (r.rows.isEmpty() || asked >= r.total) return out
        }
        if (!moved) return out
        attempt++
    }
}

/** `?a=b&c=d` of the pairs that say something: a null, a false and an empty text are left out, a true is `1`. */
internal fun query(vararg pairs: Pair<String, Any?>): String {
    val parts = pairs.mapNotNull { (k, v) ->
        val text = when (v) {
            null, false -> return@mapNotNull null
            true -> "1"
            else -> v.toString()
        }
        if (text.isEmpty()) null else k + "=" + java.net.URLEncoder.encode(text, "UTF-8")
    }
    return if (parts.isEmpty()) "" else parts.joinToString("&", prefix = "?")
}

/** An id as a part of an address. */
private fun String.inPath(): String = java.net.URLEncoder.encode(this, "UTF-8").replace("+", "%20")

/**
 * What a list of songs is asked for. Left out, the server's own: by title, every song.
 * `sort`: title, artist, album, added, plays, recent, favorited, duration, year, random;
 * `dir`: asc or desc, to turn a sort's own way round.
 */
data class TracksQuery(
    val sort: String? = null, val dir: String? = null, val seed: Long? = null, val q: String? = null,
    val artist: String? = null, val album: String? = null, val genre: String? = null,
    val favorite: Boolean = false, val played: Boolean = false,
    /** Only the songs of these ids, joined with commas (see MusicApi.tracksByIds). */
    val ids: String? = null,
    val limit: Int? = null, val offset: Int? = null,
) {
    fun asQuery(): String = query("sort" to sort, "dir" to dir, "seed" to seed, "q" to q, "artist" to artist, "album" to album, "genre" to genre, "favorite" to favorite, "played" to played, "ids" to ids, "limit" to limit, "offset" to offset)
}

/** A listen of the log: when ([at], a time as the server writes it), and what. */
@Serializable
data class MusicPlay(val at: String = "", val track: MusicTrack)

/** GET /v1/music/plays. */
@Serializable
data class PlayLog(val plays: List<MusicPlay> = emptyList())

/** A line of a song's words; [ms]: when it starts, for words that are timed (0 for those that are not). */
@Serializable
data class LyricLine(val ms: Long = 0, val text: String = "")

/**
 * A song's words. [synced]: each line says when it starts. [source]: `lrc`, `txt`,
 * `embedded`, or `online` (found online: not the song's own). [cut]: something was left
 * out here ([boundedLyrics]).
 */
@Serializable
data class Lyrics(val source: String = "", val synced: Boolean = false, val lines: List<LyricLine> = emptyList(), @kotlinx.serialization.Transient val cut: Boolean = false)

/** The most lines of a song's words that are drawn, and the most text (the server's own limits). */
const val MAX_LYRIC_LINES = 5000
const val MAX_LYRIC_CHARS = 256 * 1024

/**
 * Words no longer than a page can draw: every line is drawn, and redrawn as the song plays.
 * The server bounds what it sends; this holds whatever answers (an older server did not).
 */
fun boundedLyrics(l: Lyrics): Lyrics {
    val lines = ArrayList<LyricLine>()
    var chars = 0
    for (line in l.lines) {
        if (lines.size >= MAX_LYRIC_LINES || chars + line.text.length > MAX_LYRIC_CHARS) break
        chars += line.text.length
        lines += line
    }
    return if (lines.size == l.lines.size) l else l.copy(lines = lines, cut = true)
}

/** What a radio is made of: a song, an album or an artist ([kind]: track, album, artist). */
class RadioOf(val kind: String, val id: String, /** The same seed is the same radio (a mix stays the same mix through its actions); null: a new one each time. */ val seed: Long? = null)

/** How long a radio is when nothing else is asked for, as on the web. */
const val RADIO_LENGTH = 50

@Serializable
private data class RadioAnswer(val tracks: List<MusicTrack> = emptyList(), val seed: Long? = null)

/** What the library's tree for a car's screen reads from the server (music/Browse.kt). [MusicApi] does it; a test stands in for it. */
interface MusicBrowse {
    suspend fun home(): MusicHome
    suspend fun playlists(): List<MusicPlaylist>
    suspend fun playlist(id: String): PlaylistDetail
    suspend fun allAlbums(q: AlbumsQuery = AlbumsQuery()): List<MusicAlbum>
    suspend fun album(id: String): AlbumDetail
    suspend fun allArtists(q: ArtistsQuery = ArtistsQuery()): List<MusicArtist>
    suspend fun artist(id: String): ArtistDetail
    suspend fun allTracks(q: TracksQuery = TracksQuery()): List<MusicTrack>
    suspend fun search(words: String): MusicSearch
}

/** What the music's menus ask of the server. [MusicApi] does it; a test stands in for it. */
interface MusicActions {
    suspend fun playlists(): List<MusicPlaylist>
    suspend fun createPlaylist(name: String, trackIds: List<String> = emptyList()): MusicPlaylist
    suspend fun addToPlaylist(id: String, trackIds: List<String>): MusicPlaylist
    suspend fun renamePlaylist(id: String, name: String): MusicPlaylist
    suspend fun deletePlaylist(id: String)
    suspend fun removeFromPlaylist(id: String, entryIds: List<Long>): MusicPlaylist
    suspend fun radio(of: RadioOf, limit: Int = RADIO_LENGTH): List<MusicTrack>

    /** The songs of these ids as the server has them now (those it does not answer with are gone). */
    suspend fun tracksByIds(ids: List<String>): List<MusicTrack> = throw UnsupportedOperationException("tracksByIds")
}

/** How many ids one request names (see MusicApi.tracksByIds). */
const val IDS_AT_ONCE = 150

/** `sort`: title, added, year, artist, plays, recent, duration, tracks, favorited, random. [singles]: also albums only one song of which is there. */
data class AlbumsQuery(
    val sort: String? = null, val dir: String? = null, val seed: Long? = null, val q: String? = null,
    val artist: String? = null, val genre: String? = null, val favorite: Boolean = false, val singles: Boolean = false,
    val limit: Int? = null, val offset: Int? = null,
) {
    fun asQuery(): String = query("sort" to sort, "dir" to dir, "seed" to seed, "q" to q, "artist" to artist, "genre" to genre, "favorite" to favorite, "singles" to singles, "limit" to limit, "offset" to offset)
}

/** `sort`: name, plays, recent, tracks, albums, favorited, random. [guests]: also those who only appear on others' songs. */
data class ArtistsQuery(
    val sort: String? = null, val dir: String? = null, val seed: Long? = null, val q: String? = null,
    val genre: String? = null, val favorite: Boolean = false, val guests: Boolean = false,
    val limit: Int? = null, val offset: Int? = null,
) {
    fun asQuery(): String = query("sort" to sort, "dir" to dir, "seed" to seed, "q" to q, "genre" to genre, "favorite" to favorite, "guests" to guests, "limit" to limit, "offset" to offset)
}

@Serializable
data class ArtistRef(val id: String = "", val name: String = "")

/** A song. Its id stays the same when its file is moved or replaced. */
@Serializable
data class MusicTrack(
    val id: String,
    val title: String = "",
    /** The artist as the file is tagged ("A, B"); [artists] has everyone credited, the main one first. */
    val artist: String = "",
    val artistId: String = "",
    val artists: List<ArtistRef> = emptyList(),
    val albumId: String? = null,
    val album: String? = null,
    val albumArtist: String? = null,
    val disc: Int? = null,
    val track: Int? = null,
    val year: Int? = null,
    val genres: List<String> = emptyList(),
    /** What the file states of itself; [measuredMs] is how long the sound really is, once measured. */
    val durationMs: Long = 0,
    val size: Long = 0,
    /** Which file the song is, in the library's own word: it changes when the file behind the song does. Null from a server that does not say it. */
    val rev: String? = null,
    val container: String = "",
    val codec: String = "",
    /** Bits per second. */
    val bitrate: Int? = null,
    val sampleRate: Int? = null,
    val bitDepth: Int? = null,
    val channels: Int? = null,
    val lossless: Boolean = false,
    /** The picture to show (the file's own, else its album's): a name for [MusicApi.artUrl]. */
    val art: String? = null,
    /** Where its lyrics come from ("lrc", "txt", "embedded", "online"); null when it has none. */
    val lyrics: String? = null,
    val gainTrack: Double? = null,
    val gainAlbum: Double? = null,
    /** The peak (dBFS) the file is tagged with beside each gain; null when it tags none. */
    val gainTrackPeak: Double? = null,
    val gainAlbumPeak: Double? = null,
    /** Measured by the server: loudness in LUFS and true peak in dBTP, of the song and of its album measured as one. */
    val loudness: Double? = null,
    val peak: Double? = null,
    val albumLoudness: Double? = null,
    val albumPeak: Double? = null,
    val measuredMs: Long? = null,
    val favorite: Boolean = false,
    val playCount: Int = 0,
    val lastPlayedAt: String? = null,
    val addedAt: String = "",
    /** Its place in a playlist (a song can be in one twice): only on a playlist's songs. */
    val entryId: Long? = null,
)

@Serializable
data class MusicAlbum(
    val id: String,
    val title: String = "",
    val artistId: String = "",
    val artist: String = "",
    val year: Int? = null,
    val art: String? = null,
    val trackCount: Int = 0,
    val durationMs: Long = 0,
    val addedAt: String = "",
    val favorite: Boolean = false,
    /** Its songs' genres, the one most of them have first. */
    val genres: List<String> = emptyList(),
    val playCount: Int = 0,
    val lastPlayedAt: String? = null,
)

@Serializable
data class MusicArtist(
    val id: String,
    val name: String = "",
    val art: String? = null,
    /** Songs they are credited on. */
    val trackCount: Int = 0,
    val albumCount: Int = 0,
    val favorite: Boolean = false,
    val playCount: Int = 0,
    val lastPlayedAt: String? = null,
)

/** A genre the library's songs name ("Hip-Hop" and "hip hop" are one). */
@Serializable
data class MusicGenre(val name: String, val trackCount: Int = 0, val albumCount: Int = 0)

@Serializable
data class MusicPlaylist(
    val id: String,
    val name: String = "",
    val trackCount: Int = 0,
    val durationMs: Long = 0,
    /** The pictures of its first songs, up to four different ones, for a cover. */
    val art: List<String> = emptyList(),
    val createdAt: String = "",
    val updatedAt: String = "",
)

@Serializable
data class WaveLevels(val levels: List<Int> = emptyList())

@Serializable
data class MusicCounts(val tracks: Int = 0, val albums: Int = 0, val artists: Int = 0)

/** One tile of "recently added": an album that came in, or a song that stands alone. */
@Serializable
data class MusicEntry(val album: MusicAlbum? = null, val track: MusicTrack? = null)

/** GET /v1/music. [version], [shape] and [marks] are the counters of docs/api/music.md, "Keeping what was read". */
@Serializable
data class MusicHome(
    val counts: MusicCounts = MusicCounts(),
    val scanning: Boolean = false,
    val version: Long? = null,
    val shape: Long? = null,
    val marks: Long? = null,
    val recentlyAdded: List<MusicEntry> = emptyList(),
    val recentlyPlayed: List<MusicTrack> = emptyList(),
    val mostPlayed: List<MusicTrack> = emptyList(),
)

/**
 * GET /v1/music/version (docs/api/music.md, "Keeping what was read"). [version] counts every
 * change to the songs, [shape] those that can change which rows a list has or their order,
 * [marks] what the caller's profile noted (a favourite, a listen, a playlist).
 */
@Serializable
data class MusicVersion(val version: Long? = null, val shape: Long? = null, val marks: Long? = null, val scanning: Boolean = false)

/** The answer to a listen: the song's count for the profile, and whether this report added to it. */
@Serializable
data class Played(val playCount: Int = 0, val counted: Boolean = false)

@Serializable
data class TrackPage(val total: Int = 0, val tracks: List<MusicTrack> = emptyList(), val version: Long? = null, val shape: Long? = null, val seed: Long? = null)

@Serializable
data class AlbumPage(val total: Int = 0, val albums: List<MusicAlbum> = emptyList(), val version: Long? = null, val shape: Long? = null, val seed: Long? = null)

@Serializable
data class ArtistPage(val total: Int = 0, val artists: List<MusicArtist> = emptyList(), val version: Long? = null, val shape: Long? = null, val seed: Long? = null)

@Serializable
data class GenreList(val genres: List<MusicGenre> = emptyList())

@Serializable
data class AlbumDetail(val album: MusicAlbum, val tracks: List<MusicTrack> = emptyList())

@Serializable
data class ArtistDetail(val artist: MusicArtist, val tracks: List<MusicTrack> = emptyList(), val albums: List<MusicAlbum> = emptyList())

@Serializable
data class PlaylistList(val playlists: List<MusicPlaylist> = emptyList())

@Serializable
data class PlaylistDetail(val playlist: MusicPlaylist, val tracks: List<MusicTrack> = emptyList())

@Serializable
data class MusicSearch(
    val artists: List<MusicArtist> = emptyList(), val albums: List<MusicAlbum> = emptyList(), val tracks: List<MusicTrack> = emptyList(),
    /** The words as the server read them, when one of them was spelled wrong; "" when they were taken as typed. */
    val corrected: String = "",
)

/** What a profile's imported history came to (GET /v1/music/import, and the match's answer with [added]). */
@Serializable
data class ImportSummary(
    val entries: Int = 0,
    val listens: Int = 0,
    /** Songs of the library played too briefly to be listens. */
    val short: Int = 0,
    /** Songs of the library played on the main site, not counted ([video] off). */
    val other: Int = 0,
    /** Entries of the music service that are no song of the library. */
    val missing: Int = 0,
    val misses: List<ImportMiss> = emptyList(),
    val video: Boolean = false,
    /** Entries came in after the last matching (an import stopped before it was counted). */
    val pending: Boolean = false,
    /** Listens the match counted that were not counted before (only in a match's answer). */
    val added: Int = 0,
)

@Serializable
data class ImportMiss(val title: String = "", val artist: String = "", val plays: Int = 0)

@Serializable
data class ImportSent(val read: Int = 0, val added: Int = 0, val skipped: Int = 0)

@Serializable
data class ImportForgot(val listens: Int = 0)

@Serializable
data class ImportAlias(val name: String = "", val artist: String = "", val gone: Boolean = false)

@Serializable
private data class ImportAliases(val aliases: List<ImportAlias> = emptyList())

@Serializable
data class ImportMatchedTrack(val id: String = "", val title: String = "", val artist: String = "")

@Serializable
data class ImportMatch(val title: String = "", val artist: String = "", val plays: Int = 0, val track: ImportMatchedTrack = ImportMatchedTrack())

@Serializable
private data class ImportMatches(val matches: List<ImportMatch> = emptyList())

/** A profile's year in music (GET /v1/music/wrapped): see the server's music.Wrapped. */
@Serializable
data class Wrapped(
    val year: Int = 0,
    val years: List<Int> = emptyList(),
    val listens: Int = 0,
    val minutes: Int = 0,
    val days: Int = 0,
    val songs: Int = 0,
    val artists: Int = 0,
    val notInLibrary: Int = 0,
    val topArtists: List<WrappedArtist> = emptyList(),
    val topSongs: List<WrappedSong> = emptyList(),
    val topAlbums: List<WrappedAlbum> = emptyList(),
    val topGenres: List<WrappedCount> = emptyList(),
    val missing: List<WrappedSong> = emptyList(),
    val months: List<Int> = emptyList(),
    val weekdays: List<Int> = emptyList(),
    val hours: List<Int> = emptyList(),
    val newArtists: Int = 0,
    val newArtistsTop: List<WrappedArtist> = emptyList(),
    val biggestDay: WrappedDay? = null,
    val streak: WrappedStreak? = null,
    val first: WrappedFirst? = null,
)

@Serializable
data class WrappedArtist(val name: String = "", val id: String? = null, val art: String? = null, val plays: Int = 0, val minutes: Int = 0, /** Their song of the library played most that year. */ val song: String? = null)

@Serializable
data class WrappedSong(val title: String = "", val artist: String = "", val id: String? = null, val art: String? = null, val plays: Int = 0, val minutes: Int = 0)

@Serializable
data class WrappedAlbum(val title: String = "", val artist: String = "", val id: String = "", val art: String? = null, val plays: Int = 0)

@Serializable
data class WrappedCount(val name: String = "", val plays: Int = 0)

@Serializable
data class WrappedDay(val date: String = "", val listens: Int = 0)

@Serializable
data class WrappedStreak(val days: Int = 0, val from: String = "", val to: String = "")

@Serializable
data class WrappedFirst(val title: String = "", val artist: String = "", val at: String = "")
