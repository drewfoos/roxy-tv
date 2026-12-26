package tv.roxy.tv.api

import kotlinx.serialization.Serializable

/*
 * Music Discover (docs/api/music-discover.md): songs, albums and artists the library does
 * not have, suggested by a music source the server's owner set up, and the getting of one
 * song at a time. The calls are MusicApi's (its `discover…` functions); these are the
 * answers.
 *
 * A card is not a row of the library: it has no id of the library's and no heart. A song
 * that arrived carries the library's own song ([DiscoverCard.track], [DiscoverGet.track]),
 * which is a row like any other.
 */

/** An artist as the source names them: the name, and their name at the source ([ref]) where it has a page for them. */
@Serializable
data class DiscoverNamed(val name: String = "", val ref: String? = null)

/** The album a suggested song is on. */
@Serializable
data class DiscoverAlbumOf(val title: String = "", val ref: String? = null)

/** How a get stands (`state`). */
object GetState {
    const val QUEUED = "queued"
    const val FETCHING = "fetching"
    const val LATER = "later"
    const val DONE = "done"
    const val FOUND = "found"
    const val FAILED = "failed"
}

/** A profile's get of one song. */
@Serializable
data class DiscoverGet(
    val id: String = "",
    val ref: String = "",
    /** Which song it is, whoever names it: a card's [DiscoverCard.key]. */
    val key: String = "",
    val title: String = "",
    val artist: String = "",
    val album: String? = null,
    val seconds: Int? = null,
    val art: String? = null,
    val state: String = "",
    /** Fetching: how far, 0 to 1, where the source says. */
    val progress: Double? = null,
    val reason: String? = null,
    /** Why it failed or waits, for a person. */
    val message: String? = null,
    /** Later: when the source tries again (a time as the server writes it). */
    val retryAt: String? = null,
    val trackId: String? = null,
    /** Done or found: the library's song. */
    val track: MusicTrack? = null,
    val createdAt: String = "",
    val updatedAt: String = "",
) {
    /** Still to end: the source has it waiting, is fetching it, or is holding back. */
    val underWay: Boolean get() = state == GetState.QUEUED || state == GetState.FETCHING || state == GetState.LATER

    /** It ended with the song in the library. */
    val arrived: Boolean get() = state == GetState.DONE || state == GetState.FOUND

    val failed: Boolean get() = state == GetState.FAILED
}

/** One thing Discover shows: a song, an album (or a single, or an EP) or an artist. */
@Serializable
data class DiscoverCard(
    /** "song", "album" or "artist". */
    val kind: String = "song",
    /** The source's name for it: what a get or a page is asked by. Opaque; empty when the source has no page for it. */
    val ref: String = "",
    val key: String = "",
    /** An artist's name, on an artist's card. */
    val title: String = "",
    val artists: List<DiscoverNamed> = emptyList(),
    val album: DiscoverAlbumOf? = null,
    val seconds: Int? = null,
    val year: Int? = null,
    /** An album's card: "album", "single" or "ep". */
    val release: String? = null,
    val songs: Int? = null,
    /** The key of its picture, for [MusicApi.discoverArtUrl]. */
    val art: String? = null,
    /** A few words on why it is suggested. */
    val why: String? = null,
    /** On a page: the library has this album or artist. */
    val inLibrary: Boolean = false,
    val get: DiscoverGet? = null,
    /** The library's own song, when the song is in the library. */
    val track: MusicTrack? = null,
) {
    /** Its artists as one line. */
    val credit: String get() = artists.joinToString(", ") { it.name }

    /** What names it among the things of a page: a song and an album can share a key's text. */
    val name: String get() = "$kind:$key"
}

/** How many gets the profile may have under way and ask for within a day, and how many it has. */
@Serializable
data class DiscoverLimits(val atOnce: Int = 0, val perDay: Int = 0, val underWay: Int = 0, val today: Int = 0)

/**
 * The source as the rows' answer speaks of it. [problem]: why it gave nothing when it was
 * last asked ("away", "key", "later"); the rows of before are still answered.
 * [canGet] false: it suggests and does not fetch.
 */
@Serializable
data class DiscoverSource(val name: String? = null, val problem: String? = null, val canGet: Boolean = false, val canSearch: Boolean = false)

@Serializable
data class MusicDiscoverRow(val key: String = "", val title: String = "", val items: List<DiscoverCard> = emptyList())

/** GET /v1/music/discover. [making]: rows are being made now, and the answer is asked for again shortly. */
@Serializable
data class DiscoverPage(
    val source: DiscoverSource = DiscoverSource(),
    val making: Boolean = false,
    val rows: List<MusicDiscoverRow> = emptyList(),
    val gets: List<DiscoverGet> = emptyList(),
    val limits: DiscoverLimits? = null,
)

/** GET /v1/music/discover/search. [canGet], here and on the pages below: the source fetches songs (the answer says so beside its cards; false: show no Get). */
@Serializable
data class DiscoverFound(
    val songs: List<DiscoverCard> = emptyList(), val albums: List<DiscoverCard> = emptyList(), val artists: List<DiscoverCard> = emptyList(), val canGet: Boolean = true,
    /** Songs the library HAS that the source found for the words: it knows a song by more than its name ("the opening of ..."). They belong with the library's. */
    val here: List<MusicTrack> = emptyList(),
) {
    val isEmpty: Boolean get() = songs.isEmpty() && albums.isEmpty() && artists.isEmpty()
    val size: Int get() = songs.size + albums.size + artists.size
}

/** GET /v1/music/discover/artists/{ref}. */
@Serializable
data class DiscoverArtistPage(
    val artist: DiscoverCard = DiscoverCard(kind = "artist"),
    val songs: List<DiscoverCard> = emptyList(), val albums: List<DiscoverCard> = emptyList(),
    val singles: List<DiscoverCard> = emptyList(), val similar: List<DiscoverCard> = emptyList(),
    val canGet: Boolean = true,
)

/** GET /v1/music/discover/albums/{ref}: its songs in the album's order. */
@Serializable
data class DiscoverAlbumPage(val album: DiscoverCard = DiscoverCard(kind = "album"), val songs: List<DiscoverCard> = emptyList(), val canGet: Boolean = true)

/** GET /v1/music/discover/songs/{ref}/similar: "More like this" of a song that was shown. */
@Serializable
data class DiscoverSimilar(val song: DiscoverCard = DiscoverCard(), val items: List<DiscoverCard> = emptyList(), val canGet: Boolean = true)

/** GET /v1/music/discover/gets. */
@Serializable
data class DiscoverGets(val gets: List<DiscoverGet> = emptyList(), val limits: DiscoverLimits? = null)

/** What music Discover asks of the server. [MusicApi] does it; a test stands in for it. */
interface DiscoverCalls {
    /** The profile's rows, its gets and how many more it may ask for. Never waits for the source. */
    suspend fun discover(): DiscoverPage
    suspend fun discoverSearch(words: String): DiscoverFound
    suspend fun discoverArtist(ref: String): DiscoverArtistPage
    suspend fun discoverAlbum(ref: String): DiscoverAlbumPage
    suspend fun discoverSimilar(ref: String): DiscoverSimilar
    suspend fun discoverGets(): DiscoverGets

    /** Asks for a card's song. Refused by name (ApiException.errorCode): `in_library`, `too_many_gets`, `unknown_song`, `source_…`. */
    suspend fun discoverGet(card: DiscoverCard): DiscoverGet

    /** Takes a get off the list (one under way is given up). A song that arrived stays in the library. */
    suspend fun discoverGiveUp(id: String)

    /** "Not interested" in a card ([undo]: it is shown again). */
    suspend fun discoverHide(card: DiscoverCard, undo: Boolean = false)
}

/** A name of the source's (a ref, a picture's key) is a few plain characters, or it is none: anything else would go into an address as it is. */
internal val SOURCE_NAME = Regex("^[0-9A-Za-z_~:=@+,-][0-9A-Za-z_.~:=@+,-]{0,199}$")
