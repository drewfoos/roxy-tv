package tv.roxy.tv.ui.nav

import kotlinx.serialization.Serializable

/**
 * Typed destinations for Navigation Compose. The phone's bottom bar and the TV's rail
 * lead to the top-level pages; Series and Movie are detail pages pushed on top.
 */
sealed interface Route {
    @Serializable data object Home : Route
    // Discover: TMDB browsing and requests; a title page per TMDB id.
    @Serializable data object Discover : Route
    @Serializable data class DiscoverDetail(val type: String, val tmdbId: Int) : Route
    @Serializable data class Person(val tmdbId: Int, val name: String) : Route
    // Admin: the Sonarr / Radarr connection Discover requests go to.
    @Serializable data object ArrSettings : Route
    @Serializable data object FanartSettings : Route
    @Serializable data object TranscodingSettings : Route
    // Admin: Library (scan / refresh, unmatched titles), Identify and Edit details for one title.
    @Serializable data object LibrarySettings : Route
    @Serializable data object ChangePassword : Route
    // Phone: approve a TV's sign-in code (scanned, typed, or from an opened link).
    @Serializable data class LinkTv(val code: String = "") : Route
    @Serializable data object Users : Route
    @Serializable data object AdminRequests : Route
    @Serializable data object LibraryRefreshPick : Route
    @Serializable data object AddMediaFolder : Route
    @Serializable data class Identify(val id: String, val title: String, val type: String) : Route
    @Serializable data class EditMetadata(val id: String, val title: String) : Route
    @Serializable data class DiscoverMoreDetails(val type: String, val tmdbId: Int, val title: String) : Route
    @Serializable data object Webhooks : Route
    @Serializable data object ListeningHistory : Route
    // Admin: the server's other addresses (Tailscale, a domain).
    @Serializable data object ServerAddresses : Route
    @Serializable data class Legal(val doc: String) : Route
    @Serializable data object Watchlist : Route
    @Serializable data object Browse : Route
    @Serializable data object Account : Route
    @Serializable data object Search : Route
    // Phone: the music side's tabs (ui/phone/Sides.kt). Account is shared with the video side.
    @Serializable data object MusicHome : Route
    @Serializable data object MusicLibrary : Route
    @Serializable data object MusicPlaylists : Route
    @Serializable data object MusicSearch : Route
    // Phone: the pages behind the music side's tiles. They keep the music side's bar.
    @Serializable data class MusicAlbum(val id: String) : Route
    @Serializable data class MusicArtist(val id: String) : Route
    @Serializable data class MusicGenre(val name: String) : Route
    @Serializable data class MusicPlaylist(val id: String) : Route
    @Serializable data object MusicLiked : Route
    @Serializable data object MusicKept : Route
    @Serializable data object MusicStats : Route
    @Serializable data object MusicWrapped : Route
    @Serializable data object MusicHistory : Route
    /** A list of songs that is always there: [what] is "plays" (the most played) or "added" (the last to come in). */
    @Serializable data class MusicSongs(val what: String) : Route
    // Music Discover (songs the library does not have, from the server's music source): the page behind Home's rows, opened on
    // the row of that key ("" for all of them), and the pages of an artist, an album and "more like this" at the source, each
    // named by the source's own name for it ([ref]). They keep the music side's bar.
    @Serializable data class MusicDiscover(val row: String = "") : Route
    @Serializable data class MusicDiscoverArtist(val ref: String) : Route
    @Serializable data class MusicDiscoverAlbum(val ref: String) : Route
    @Serializable data class MusicDiscoverLike(val ref: String) : Route
    /** What plays, as a page of its own: the TV's (the phone's is a layer over its pages). */
    @Serializable data object MusicPlaying : Route
    // Phone: the manga side (ui/phone/manga): its Home, a series, and the reader of a volume.
    @Serializable data object MangaHome : Route
    @Serializable data class MangaSeries(val id: String, val title: String = "") : Route
    @Serializable data class MangaReader(val volumeId: String) : Route
    // Phone: the side of podcasts and audiobooks (ui/phone/listen): its tabs, a podcast, and an episode or a book.
    @Serializable data object ListenHome : Route
    @Serializable data object ListenNext : Route
    @Serializable data object ListenLibrary : Route
    @Serializable data object ListenFind : Route
    @Serializable data class ListenShow(val id: String) : Route
    @Serializable data class ListenItem(val id: String) : Route
    // Phone: the Downloads page (from Account, and from Home when the server is away) and one downloaded show.
    @Serializable data object Downloads : Route
    @Serializable data class DownloadedTitle(val id: String) : Route
    // TV-only: the D-pad screens keep Settings as a page and have no tabs.
    @Serializable data object Settings : Route
    @Serializable data class Series(val id: String, val title: String) : Route
    @Serializable data class Movie(val id: String, val title: String) : Route
    // Phone: the "More details" page of a series or movie.
    @Serializable data class Details(val id: String, val title: String) : Route
    // Phone: one episode, playing inline at the top of its page. [fromStart] / [startMs]
    // (-1 = none) carry an explicit start, e.g. a "Play on" handover to this phone.
    @Serializable data class Episode(val id: String, val title: String, val fromStart: Boolean = false, val startMs: Long = -1) : Route
}
