package tv.roxy.tv.music

import tv.roxy.tv.api.MusicAlbum
import tv.roxy.tv.api.MusicArtist
import tv.roxy.tv.api.MusicBrowse
import tv.roxy.tv.api.MusicPlaylist
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.api.AlbumsQuery
import tv.roxy.tv.api.ArtistsQuery
import tv.roxy.tv.api.TracksQuery

/*
 * The library as a tree, for what browses it through the player's session and not through
 * the app's pages: a car's screen (Android Auto), a watch, the system's own media pickers.
 * Such a browser has no sign-in and sees nothing of the app: it asks the session for the
 * children of a node, shows them, and says which one was pressed by its id alone.
 *
 * The tree is the music side's own, as far as a car wants it: what was played last, the
 * playlists (with the liked songs first, as on the phone's Playlists tab), the albums and
 * the artists. A pressed song plays the list it was in from that song, as a row's press
 * does on the phone, and the queue is said to be started from that album, artist or
 * playlist.
 */

/** One thing in the tree. [browsable]: it has children; [playable]: pressing it plays. [kind]: what it is, for the picture a browser gives things without one. */
data class BrowseNode(
    val id: String, val title: String, val subtitle: String? = null, val art: String? = null,
    val playable: Boolean = false, val browsable: Boolean = false, val kind: Kind = Kind.Folder,
) {
    enum class Kind { Folder, Song, Album, Artist, Playlist }
}

/** What a pressed song's id says to play: the songs of the list it was in, where to start, and what that list is. */
class BrowsePlay(val tracks: List<MusicTrack>, val index: Int, val from: PlayedFrom?)

class Browse(private val server: MusicBrowse) {
    /** The songs last listed for each list, so that a press right after does not ask the server again; the newest few. */
    private val seen = LinkedHashMap<String, List<MusicTrack>>()

    /** The children of [parentId], or null for an id that is no node with children. */
    suspend fun children(parentId: String): List<BrowseNode>? = when {
        parentId == ROOT -> listOf(
            BrowseNode(RECENT, "Jump back in", browsable = true),
            BrowseNode(PLAYLISTS, "Playlists", browsable = true),
            BrowseNode(ALBUMS, "Albums", browsable = true),
            BrowseNode(ARTISTS, "Artists", browsable = true),
        )
        parentId == PLAYLISTS ->
            listOf(BrowseNode(LIKED, "Liked songs", browsable = true, kind = BrowseNode.Kind.Playlist)) + server.playlists().map { it.node() }
        parentId == ALBUMS -> server.allAlbums(AlbumsQuery(sort = "artist")).map { it.node() }
        parentId == ARTISTS -> server.allArtists(ArtistsQuery()).map { it.node() }
        else -> songsOf(parentId)?.let { songs -> songs.mapIndexed { i, t -> t.node(parentId, i) } }
    }

    /** What a search finds, as a browser lists it: the songs (each plays the found songs from itself), then the albums and the artists to open. */
    suspend fun search(words: String): List<BrowseNode> {
        val found = server.search(words)
        // (The words are part of the found songs' ids: nothing in them may read as the ids' own separator.)
        val list = SEARCH + words.replace(SEP, " ")
        remember(list, found.tracks)
        return found.tracks.mapIndexed { i, t -> t.node(list, i) } + found.albums.map { it.node() } + found.artists.map { it.node() }
    }

    /**
     * What the song node [id] plays, or null for an id that names no song of a list that is
     * still there. The list is read again if it is not the one just shown; the song is
     * found in it by its own id where the list has changed since (a song added before it).
     */
    suspend fun play(id: String): BrowsePlay? {
        if (!id.startsWith(SONG)) return null
        val parts = id.removePrefix(SONG).split(SEP)
        if (parts.size != 3) return null
        val (list, place, songId) = parts
        val songs = songsOf(list) ?: return null
        val said = place.toIntOrNull() ?: -1
        val at = if (songs.getOrNull(said)?.id == songId) said else songs.indexOfFirst { it.id == songId }
        if (at < 0) return null
        return BrowsePlay(songs, at, fromOf(list))
    }

    /**
     * What a spoken request plays ("play Blue Hour"): the songs found, from the best one;
     * else the first album found, else the first artist's songs. Nothing said (or nothing
     * found) is what was played last.
     */
    suspend fun spoken(words: String): BrowsePlay? {
        val asked = words.trim()
        if (asked.isNotEmpty()) {
            val found = server.search(asked)
            if (found.tracks.isNotEmpty()) return BrowsePlay(found.tracks, 0, null)
            found.albums.firstOrNull()?.let { a -> songsOf(ALBUM + a.id)?.takeIf { it.isNotEmpty() }?.let { return BrowsePlay(it, 0, PlayedFrom.album(a.id)) } }
            found.artists.firstOrNull()?.let { a -> songsOf(ARTIST + a.id)?.takeIf { it.isNotEmpty() }?.let { return BrowsePlay(it, 0, PlayedFrom.artist(a.id)) } }
        }
        return songsOf(RECENT)?.takeIf { it.isNotEmpty() }?.let { BrowsePlay(it, 0, null) }
    }

    /** The songs of the list [list], or null when it is no list of songs. */
    private suspend fun songsOf(list: String): List<MusicTrack>? {
        seen[list]?.let { return it }
        val songs = when {
            // A song played three times in a row is one row.
            list == RECENT -> server.home().recentlyPlayed.distinctBy { it.id }
            list == LIKED -> server.allTracks(TracksQuery(favorite = true, sort = "favorited"))
            list.startsWith(PLAYLIST) -> server.playlist(list.removePrefix(PLAYLIST)).tracks
            list.startsWith(ALBUM) -> server.album(list.removePrefix(ALBUM)).tracks
            list.startsWith(ARTIST) -> server.artist(list.removePrefix(ARTIST)).tracks
            list.startsWith(SEARCH) -> server.search(list.removePrefix(SEARCH)).tracks
            else -> return null
        }
        remember(list, songs)
        return songs
    }

    private fun remember(list: String, songs: List<MusicTrack>) {
        seen.remove(list)
        seen[list] = songs
        while (seen.size > KEPT_LISTS) seen.remove(seen.keys.first())
    }

    /** A list shown a while ago may have changed: what was kept of the lists is let go (the service does so when a browser leaves, and every few minutes). */
    fun forget() = seen.clear()

    private fun fromOf(list: String): PlayedFrom? = when {
        list.startsWith(PLAYLIST) -> PlayedFrom.playlist(list.removePrefix(PLAYLIST))
        list.startsWith(ALBUM) -> PlayedFrom.album(list.removePrefix(ALBUM))
        list.startsWith(ARTIST) -> PlayedFrom.artist(list.removePrefix(ARTIST))
        else -> null
    }

    private fun MusicTrack.node(list: String, place: Int) = BrowseNode(SONG + list + SEP + place + SEP + id, title, artist, art, playable = true, kind = BrowseNode.Kind.Song)
    private fun MusicAlbum.node() = BrowseNode(ALBUM + id, title, artist, art, browsable = true, kind = BrowseNode.Kind.Album)
    private fun MusicArtist.node() = BrowseNode(ARTIST + id, name, null, art, browsable = true, kind = BrowseNode.Kind.Artist)
    private fun MusicPlaylist.node() = BrowseNode(PLAYLIST + id, name, null, art.firstOrNull(), browsable = true, kind = BrowseNode.Kind.Playlist)

    companion object {
        const val ROOT = "root"
        const val RECENT = "recent"
        const val PLAYLISTS = "playlists"
        const val LIKED = "liked"
        const val ALBUMS = "albums"
        const val ARTISTS = "artists"
        private const val PLAYLIST = "playlist:"
        private const val ALBUM = "album:"
        private const val ARTIST = "artist:"
        private const val SEARCH = "search:"
        private const val SONG = "song:"

        /** Between the parts of a song's id (its list, its place, the song). No id of the library's has it (they are letters, digits and dashes). */
        private const val SEP = "|"
        private const val KEPT_LISTS = 8
    }
}
