package tv.roxy.tv.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext

/** What stands beside the TV's player until something is chosen there: the song's words, or the queue where a song has none. */
const val TV_BESIDE_AT_FIRST = "lyrics"

/** Where the app is logged in. Persisted; `token == null` means the login screen. */
data class Session(
    val serverUrl: String = "",
    val token: String? = null,
    val userName: String = "",
    /** Server admin (from login / auth/me): unlocks the Server section under Account. */
    val isAdmin: Boolean = false,
    /** The server shows episode comments (auth/me): an episode's page has the section only then. */
    val comments: Boolean = false,
    /** The server has a music source that answers (auth/me): the music's pages show Discover only then. */
    val musicDiscover: Boolean = false,
    /** The chosen profile (null = show the picker). Sent as X-Roxy-Profile on every request. */
    val profileId: String? = null,
    val profileName: String = "",
    val profileHasAvatar: Boolean = false,
    /** Bumped when the avatar changes so cached images are refetched. */
    val profileAvatarVersion: Int = 0,
    /** The server's avatarKey for the active profile (changes with the picture). */
    val profileAvatarKey: String = "",
    /** Terms version this login accepted, as last confirmed with the server ("" = unknown / not yet). */
    val acceptedTerms: String = "",
    /** The profile used last, kept across Switch profile so the picker can mark it and offer a way back. */
    val lastProfileId: String? = null,
    /** Signed in by the first-time setup, which isn't finished yet: the wizard stays on screen. */
    val setupInProgress: Boolean = false,
    /**
     * Every address the server says it answers at (auth/me), e.g. its home address and its
     * Tailscale one. [serverUrl] is the one in use; see [knownAddresses].
     */
    val addresses: List<String> = emptyList(),
    /** The server's id (auth/me): another address is only used if the server there has it. */
    val serverId: String = "",
    /**
     * Addresses this app was itself signed in at and then moved away from (see
     * Prefs.useAddress). The server need not list them: a name someone typed, or an
     * address taken off the server's list since. They stay known, or the app could never
     * go back to the one it signed in at.
     */
    val ownAddresses: List<String> = emptyList(),
) {
    val isLoggedIn: Boolean get() = token != null && serverUrl.isNotEmpty()

    /**
     * The addresses this server may be reached at, best first: home network before
     * Tailscale before anything else, and within a kind in the server's order. An address
     * that is neither https nor on a private network or tailnet is left out (the login
     * would cross the internet in the clear); the one signed in to is always kept.
     */
    val knownAddresses: List<String>
        get() {
            val cur = serverUrl.trim().trimEnd('/')
            val others = (addresses + ownAddresses).map { it.trim().trimEnd('/') }.filter { it == cur || ServerAddress.usableAlternate(it) }
            return (others + cur).filter { it.isNotEmpty() }.distinct().sortedBy { ServerAddress.rank(it) }
        }
    val hasProfile: Boolean get() = profileId != null
}

/**
 * A server this app has signed in to: its id (from /v1/system/info) for the address and
 * name it had then. A later answer with the same address or name but another id is not
 * the same server, and the login screen says so.
 */
data class ServerPin(val id: String, val name: String, val url: String)

/** Player preferences (Settings screen). Persisted. */
data class PlayerSettings(
    /** "auto" (zero-copy MediaCodec, copy mode as fallback) | "mediacodec" | "mediacodec-copy" | "no" */
    val hwdec: String = "auto",
    /**
     * Always "gpu" now: gpu-next with the bundled libplacebo 7.360.1 leaks GL sync objects
     * (purple or frozen picture after 15-20 min) and flips AV1 film grain on GLES. Kept as a
     * field for the adb bench extra; a stored "gpu-next" reads back as "gpu".
     */
    val vo: String = "gpu",
    /** Frame interpolation: smooth 24 fps on a 60 Hz screen (judder-free pans) at some GPU cost. */
    val smoothMotion: Boolean = false,
    /**
     * HDR files go to the screen as HDR, shown by the device's own video hardware with the
     * subtitles on a layer over it, instead of tone-mapped to SDR by the graphics chip.
     * Unset, it is on for a TV and off for a phone: see [hdrNativeFor].
     */
    val hdrNative: Boolean = false,
    /** Preferred audio languages in order, ISO 639-2 codes; the file's default track when none match. */
    val audioLangs: List<String> = listOf("eng"),
    /** Preferred subtitle language, ISO 639-2. */
    val subLang: String = "eng",
    /**
     * "signs" = dialogue subs on foreign audio, signs & songs over an anime dub;
     * "foreign" = dialogue subs on foreign audio only; "full" = the dialogue track
     * always; "none" = off. "smart" is an older stored spelling of "signs".
     */
    val subMode: String = "full",
    val showStats: Boolean = false,
    /** Play the next episode when one ends. Off = the next-episode card waits for a press. */
    val autoplay: Boolean = true,
    /** Jump over intro/outro segments automatically instead of showing a Skip button. */
    val autoSkip: Boolean = false,
    /** How long the Skip intro/outro button stays up once a segment starts, in seconds. 0 = the whole segment. */
    val skipWindowSec: Int = 20,
    /**
     * Netflix's next-episode countdown card over the last seconds. Off by default: anime
     * often puts a scene or the preview there, and Next sits in the player's top bar.
     */
    val nextCard: Boolean = false,
    /**
     * Soundbar / receiver passthrough: "auto" sends Dolby Digital, DTS and the like
     * untouched to an HDMI audio output that takes them (see AudioPassthrough); "off"
     * always decodes on the device.
     */
    val passthrough: String = "auto",
    /**
     * Quality a playback starts at, by network: "auto" (what the line has room for, see
     * AutoQuality), "original" (the file itself) or a transcode preset key ("1080", "720",
     * "480"). A preset is skipped for a file that is already smaller. The player's Quality
     * menu changes it for one playback.
     */
    val qualityWifi: String = "auto",
    val qualityMobile: String = "auto",
) {
    /** mpv `alang` list: every spelling of each preferred language, since tags vary. */
    val mpvAudioLangs: List<String>
        get() = audioLangs.flatMap { Languages.mpvCodes(it) }.distinct()

    /** mpv `slang` list for the subtitle language. */
    val mpvSubLangs: List<String>
        get() = Languages.mpvCodes(subLang)

    companion object {
        val hwdecChoices = listOf("auto", "mediacodec", "mediacodec-copy", "no")
        fun hwdecLabel(v: String): String = when (v) {
            "auto" -> "Auto (recommended)"
            "mediacodec" -> "Hardware, zero-copy"
            "mediacodec-copy" -> "Hardware, copy"
            "no" -> "Software only"
            else -> v
        }
        /** One explicit behaviour per choice; "smart" is an older stored name for "signs". */
        val subModeChoices = listOf("signs", "foreign", "full", "none")
        /** Seconds the Skip button stays; 0 = for the whole intro/outro. */
        val skipWindowChoices = listOf(5, 10, 15, 20, 30, 0)
        fun skipWindowLabel(sec: Int) = if (sec == 0) "Whole intro/outro" else "$sec seconds"

        fun subModeLabel(mode: String): String = when (mode) {
            "signs", "smart" -> "Signs & songs with a dub"
            "foreign" -> "Foreign audio only"
            "full" -> "Always full dialogue"
            "none" -> "Off"
            else -> mode
        }

        fun subModeHint(mode: String): String = when (mode) {
            "signs", "smart" -> "Dialogue subs on foreign audio; an anime dub shows just signs & songs"
            "foreign" -> "Dialogue subs only when the audio isn't in your language"
            "full" -> "The dialogue track whatever the audio, even over a dub"
            "none" -> "No subtitles unless you turn them on"
            else -> ""
        }
    }
}

private val Context.roxyDataStore: DataStore<Preferences> by preferencesDataStore("roxy")

/**
 * The app's persisted state: session (server, token, user) and player settings.
 * What the app goes by is in memory (StateFlows, so RoxyApi and the player read it at once);
 * the file is read at the start and written after every change.
 */
class Prefs(context: Context, private val scope: CoroutineScope) {

    private val ds = context.applicationContext.roxyDataStore
    private val television = tv.roxy.tv.diagnostics.DeviceReport.isTelevision(context)

    private val _session: MutableStateFlow<Session>
    private val _settings: MutableStateFlow<PlayerSettings>
    private val _downloadsWifiOnly: MutableStateFlow<Boolean>
    private val _cachedProfiles: MutableStateFlow<String?>

    val session: StateFlow<Session> get() = _session
    val settings: StateFlow<PlayerSettings> get() = _settings

    /** Downloads only run on unmetered networks (default on, like Netflix). */
    val downloadsWifiOnly: StateFlow<Boolean> get() = _downloadsWifiOnly

    /** The last profiles list from the server as JSON, so "Who's watching?" works offline. */
    val cachedProfiles: StateFlow<String?> get() = _cachedProfiles

    /** versionCode of an app update the user dismissed (the bar stays hidden for that build). */
    val dismissedUpdate: StateFlow<Int> get() = _dismissedUpdate
    private val _dismissedUpdate: MutableStateFlow<Int>

    /** versionCode of the app update the phone last said was there in passing (its toast is said once a build). */
    val toldUpdate: StateFlow<Int> get() = _toldUpdate
    private val _toldUpdate: MutableStateFlow<Int>

    /**
     * The side of the app last used (ui/phone/Sides.kt: "video", "music"): the app opens on
     * it. The device's, not a profile's.
     */
    val side: StateFlow<String> get() = _side
    private val _side: MutableStateFlow<String>

    /**
     * Whether the server signed in to has any music, as it last said. Kept so that the
     * hat offers the music side from the first frame of the next start, not a moment
     * later when the server has answered.
     */
    val hasMusic: StateFlow<Boolean> get() = _hasMusic
    private val _hasMusic: MutableStateFlow<Boolean>

    /** The same of manga. */
    val hasManga: StateFlow<Boolean> get() = _hasManga
    private val _hasManga: MutableStateFlow<Boolean>

    /** The same for podcasts and audiobooks: whether the server knows of them at all. */
    val hasListen: StateFlow<Boolean> get() = _hasListen
    private val _hasListen: MutableStateFlow<Boolean>

    /** How fast a podcast or a book without a speed of its own is heard on this phone. */
    val listenSpeed: StateFlow<Float> get() = _listenSpeed
    private val _listenSpeed: MutableStateFlow<Float>

    /** Whether the silences between words are passed over, in podcasts and audiobooks. */
    val listenSkipSilence: StateFlow<Boolean> get() = _listenSkipSilence
    private val _listenSkipSilence: MutableStateFlow<Boolean>

    /** Which of the two players sounded last ("music", "listen"): its bar is the one that stands, and a headset's Play is its. */
    val lastSound: StateFlow<String> get() = _lastSound
    private val _lastSound: MutableStateFlow<String>

    /** How manga is shown on this phone (manga/Look.kt). */
    val mangaLook: StateFlow<tv.roxy.tv.manga.MangaLook> get() = _mangaLook
    private val _mangaLook: MutableStateFlow<tv.roxy.tv.manga.MangaLook>

    suspend fun setSide(key: String) {
        if (_side.value == key) return
        _side.value = key
        write { it[KEY_SIDE] = key }
    }

    /**
     * How songs are brought to one loudness (music/Levelling.kt): [tv.roxy.tv.music.LEVEL_OFF],
     * [tv.roxy.tv.music.LEVEL_QUIET] or [tv.roxy.tv.music.LEVEL_NORMAL] (until changed). The
     * device's own setting, as on the web, and not a sign-in's. It was On/Off, then for a day
     * Off/Normal/Loud: Off stays off, anything else is Normal (tv.roxy.tv.music.levellingMode).
     */
    val musicLevelling: StateFlow<String> get() = _musicLevelling
    private val _musicLevelling: MutableStateFlow<String>

    /** Songs like the last one go on playing when the queue runs out (YouTube Music's autoplay): on unless turned off. */
    val musicAutoplay: StateFlow<Boolean> get() = _musicAutoplay
    private val _musicAutoplay: MutableStateFlow<Boolean>

    /** The quality songs are streamed at on mobile data (music/SongStreams.kt: one of SONG_QUALITIES; on Wi-Fi the file as it is). */
    val musicMobileQuality: StateFlow<String> get() = _musicMobileQuality
    private val _musicMobileQuality: MutableStateFlow<String>

    /** The open player's background (ui/phone/music/Backdrop.kt, BACKDROPS), [BACKDROP_AT_FIRST] until one is chosen. */
    val musicBackdrop: StateFlow<String> get() = _musicBackdrop
    private val _musicBackdrop: MutableStateFlow<String>

    /** What stands beside the TV's player (ui/tv/TvMusicPlaying.kt, PlayerSide), [TV_BESIDE_AT_FIRST] until it is chosen. */
    val musicTvBeside: StateFlow<String> get() = _musicTvBeside
    private val _musicTvBeside: MutableStateFlow<String>

    suspend fun setMusicTvBeside(what: String) {
        if (_musicTvBeside.value == what) return
        _musicTvBeside.value = what
        write { it[KEY_MUSIC_TV_BESIDE] = what }
    }

    /** Whether that background moves with the music: it does until it is told not to. */
    val musicBackdropMoves: StateFlow<Boolean> get() = _musicBackdropMoves
    private val _musicBackdropMoves: MutableStateFlow<Boolean>

    suspend fun setMusicBackdrop(kind: String) {
        if (_musicBackdrop.value == kind) return
        _musicBackdrop.value = kind
        write { it[KEY_MUSIC_BACKDROP] = kind }
    }

    suspend fun setMusicBackdropMoves(on: Boolean) {
        if (_musicBackdropMoves.value == on) return
        _musicBackdropMoves.value = on
        write { it[KEY_MUSIC_BACKDROP_MOVES] = on }
    }

    /**
     * The player's visualisers, by name (ui/phone/music/Visualisers.kt): at most one main
     * style (bars, mirrored, waves, outline) and any of the extras (edges, glow, rings, burst,
     * particles), and "cover-colours" to colour them with the cover's own. As the reference
     * starts: beat rings, reactive particles and particles.
     */
    val musicVisualisers: StateFlow<Set<String>> get() = _musicVisualisers
    private val _musicVisualisers: MutableStateFlow<Set<String>>

    suspend fun setMusicVisualisers(on: Set<String>) {
        if (_musicVisualisers.value == on) return
        _musicVisualisers.value = on
        write { it[KEY_MUSIC_VISUALISERS] = on }
    }

    /** The theme behind the music's pages (music/Themes.kt): "auto" (by the calendar, as the reference starts), "none", or one of Themes.ALL. */
    val musicThemeBehind: StateFlow<String> get() = _musicThemeBehind
    private val _musicThemeBehind: MutableStateFlow<String>

    /** The theme over the whole app: "none" at first. */
    val musicThemeOver: StateFlow<String> get() = _musicThemeOver
    private val _musicThemeOver: MutableStateFlow<String>

    /** The seasons already announced (Themes.occasion): each is said once. */
    val musicThemesAnnounced: StateFlow<Set<String>> get() = _musicThemesAnnounced
    private val _musicThemesAnnounced: MutableStateFlow<Set<String>>

    suspend fun setMusicThemeBehind(theme: String) {
        if (_musicThemeBehind.value == theme) return
        _musicThemeBehind.value = theme
        write { it[KEY_MUSIC_THEME_BEHIND] = theme }
    }

    suspend fun setMusicThemeOver(theme: String) {
        if (_musicThemeOver.value == theme) return
        _musicThemeOver.value = theme
        write { it[KEY_MUSIC_THEME_OVER] = theme }
    }

    suspend fun setMusicThemesAnnounced(said: Set<String>) {
        if (_musicThemesAnnounced.value == said) return
        _musicThemesAnnounced.value = said
        write { it[KEY_MUSIC_THEMES_ANNOUNCED] = said }
    }

    /** The sections the music's Home leaves out (the keys of HOME_SECTIONS): the device's own choice, as the levelling is. */
    val musicHomeHidden: StateFlow<Set<String>> get() = _musicHomeHidden
    private val _musicHomeHidden: MutableStateFlow<Set<String>>

    suspend fun setMusicHomeHidden(hidden: Set<String>) {
        if (_musicHomeHidden.value == hidden) return
        _musicHomeHidden.value = hidden
        write { it[KEY_MUSIC_HOME_HIDDEN] = hidden }
    }

    suspend fun setMusicMobileQuality(quality: String) {
        val q = tv.roxy.tv.music.songQuality(quality)
        if (_musicMobileQuality.value == q) return
        _musicMobileQuality.value = q
        write { it[KEY_MUSIC_MOBILE_QUALITY] = q }
    }

    suspend fun setMusicAutoplay(on: Boolean) {
        if (_musicAutoplay.value == on) return
        _musicAutoplay.value = on
        write { it[KEY_MUSIC_AUTOPLAY] = on }
    }

    suspend fun setMusicLevelling(mode: String) {
        val m = tv.roxy.tv.music.levellingMode(mode, null)
        if (_musicLevelling.value == m) return
        _musicLevelling.value = m
        write { it[KEY_MUSIC_LEVELLING_MODE] = m }
    }

    suspend fun setHasMusic(on: Boolean) {
        if (_hasMusic.value == on) return
        _hasMusic.value = on
        write { it[KEY_HAS_MUSIC] = on }
    }

    suspend fun setHasManga(on: Boolean) {
        if (_hasManga.value == on) return
        _hasManga.value = on
        write { it[KEY_HAS_MANGA] = on }
    }

    suspend fun setHasListen(on: Boolean) {
        if (_hasListen.value == on) return
        _hasListen.value = on
        write { it[KEY_HAS_LISTEN] = on }
    }

    suspend fun setListenSpeed(speed: Float) {
        if (_listenSpeed.value == speed) return
        _listenSpeed.value = speed
        write { it[KEY_LISTEN_SPEED] = speed }
    }

    suspend fun setListenSkipSilence(on: Boolean) {
        if (_listenSkipSilence.value == on) return
        _listenSkipSilence.value = on
        write { it[KEY_LISTEN_SKIP_SILENCE] = on }
    }

    suspend fun setLastSound(which: String) {
        if (_lastSound.value == which) return
        _lastSound.value = which
        write { it[KEY_LAST_SOUND] = which }
    }

    suspend fun setMangaLook(look: tv.roxy.tv.manga.MangaLook) {
        if (_mangaLook.value == look) return
        _mangaLook.value = look
        write { it[KEY_MANGA_LOOK] = look.kept() }
    }

    private val _serverPins: MutableStateFlow<List<ServerPin>>

    /** Remember [id] as the server at [url] called [name]; replaces an older pin for that address or id. */
    suspend fun pinServer(url: String, id: String, name: String) {
        if (id.isBlank()) return
        val u = url.trim().trimEnd('/').lowercase()
        val next = (_serverPins.value.filterNot { it.url == u || it.id == id } + ServerPin(id.replace(PIN_SEP, ""), name.trim().replace(PIN_SEP, " "), u.replace(PIN_SEP, ""))).takeLast(MAX_PINS)
        _serverPins.value = next
        write { it[KEY_SERVER_PINS] = next.map { p -> listOf(p.id, p.name, p.url).joinToString(PIN_SEP) }.toSet() }
    }

    /**
     * True when a server answering at [url] as [name] with [id] is not the one signed in to
     * before under that address or that name. An id seen before (any address) is fine, as is
     * an answer with no id (an older server) or nothing pinned yet.
     */
    fun pinConflict(url: String, id: String, name: String): Boolean {
        if (id.isBlank()) return false
        val pins = _serverPins.value
        if (pins.any { it.id == id }) return false
        val u = url.trim().trimEnd('/').lowercase()
        val n = name.trim()
        return pins.any { it.url == u || (n.isNotEmpty() && it.name.equals(n, ignoreCase = true)) }
    }

    suspend fun setDismissedUpdate(code: Int) {
        _dismissedUpdate.value = code
        write { it[KEY_DISMISSED_UPDATE] = code }
    }

    suspend fun setToldUpdate(code: Int) {
        _toldUpdate.value = code
        write { it[KEY_TOLD_UPDATE] = code }
    }

    private val _signedOut = MutableStateFlow<String?>(null)

    init {
        // The preferences file is tiny; reading it once at startup keeps every later read synchronous.
        val seed = runBlocking { ds.data.first() }
        _session = MutableStateFlow(seed.toSession())
        _settings = MutableStateFlow(seed.toSettings())
        _downloadsWifiOnly = MutableStateFlow(seed[KEY_DL_WIFI] ?: true)
        _cachedProfiles = MutableStateFlow(seed[KEY_PROFILES_CACHE])
        _dismissedUpdate = MutableStateFlow(seed[KEY_DISMISSED_UPDATE] ?: 0)
        _toldUpdate = MutableStateFlow(seed[KEY_TOLD_UPDATE] ?: 0)
        _side = MutableStateFlow(seed[KEY_SIDE] ?: "video")
        _hasMusic = MutableStateFlow(seed[KEY_HAS_MUSIC] ?: false)
        _hasManga = MutableStateFlow(seed[KEY_HAS_MANGA] ?: false)
        _hasListen = MutableStateFlow(seed[KEY_HAS_LISTEN] ?: false)
        _listenSpeed = MutableStateFlow((seed[KEY_LISTEN_SPEED] ?: 1f).coerceIn(0.5f, 3.5f))
        _listenSkipSilence = MutableStateFlow(seed[KEY_LISTEN_SKIP_SILENCE] ?: false)
        _lastSound = MutableStateFlow(seed[KEY_LAST_SOUND] ?: "music")
        _mangaLook = MutableStateFlow(tv.roxy.tv.manga.MangaLook.of(seed[KEY_MANGA_LOOK]))
        _musicLevelling = MutableStateFlow(tv.roxy.tv.music.levellingMode(seed[KEY_MUSIC_LEVELLING_MODE], seed[KEY_MUSIC_LEVELLING]))
        _musicAutoplay = MutableStateFlow(seed[KEY_MUSIC_AUTOPLAY] ?: true)
        _musicMobileQuality = MutableStateFlow(tv.roxy.tv.music.songQuality(seed[KEY_MUSIC_MOBILE_QUALITY]))
        _musicBackdrop = MutableStateFlow(seed[KEY_MUSIC_BACKDROP] ?: BACKDROP_AT_FIRST)
        _musicTvBeside = MutableStateFlow(seed[KEY_MUSIC_TV_BESIDE] ?: TV_BESIDE_AT_FIRST)
        _musicBackdropMoves = MutableStateFlow(seed[KEY_MUSIC_BACKDROP_MOVES] ?: true)
        _musicHomeHidden = MutableStateFlow(seed[KEY_MUSIC_HOME_HIDDEN] ?: emptySet())
        _musicVisualisers = MutableStateFlow(seed[KEY_MUSIC_VISUALISERS] ?: VISUALISERS_AT_FIRST)
        _musicThemeBehind = MutableStateFlow(seed[KEY_MUSIC_THEME_BEHIND] ?: "auto")
        _musicThemeOver = MutableStateFlow(seed[KEY_MUSIC_THEME_OVER] ?: "none")
        _musicThemesAnnounced = MutableStateFlow(seed[KEY_MUSIC_THEMES_ANNOUNCED] ?: emptySet())
        _serverPins = MutableStateFlow(seed.toPins())
        // And read once only: every change is made in memory and then written. The file's word
        // used to be put back into memory after each write, and one that came between a change
        // and its own write took the change back: the app was on the address, or in the
        // sign-in, it had just left, until the write was done.
    }

    /**
     * Writes to the preferences file, and is not given up when the caller is cancelled. The
     * writers change what is in memory first, and many callers are screens that the change
     * itself takes away (choosing a profile, switching, signing out), which cancels them in
     * the middle of the write. A write dropped that way left the file with the old state:
     * the next start came back signed in (or on the old profile).
     */
    private suspend fun write(change: (MutablePreferences) -> Unit) {
        withContext(NonCancellable) { ds.edit { change(it) } }
    }

    suspend fun setSetupInProgress(on: Boolean) {
        val cur = _session.value
        if (cur.setupInProgress != on) saveSession(cur.copy(setupInProgress = on))
    }

    suspend fun setAcceptedTerms(version: String) {
        val cur = _session.value
        if (cur.acceptedTerms != version) saveSession(cur.copy(acceptedTerms = version))
    }

    /** Keep the admin flag in step with what the server says at start-up. */
    /**
     * What auth/me said about where the server answers. True when that changed what is
     * known (the caller then looks for the best address).
     */
    suspend fun setAddresses(addresses: List<String>, serverId: String): Boolean {
        val cur = _session.value
        val list = addresses.map { it.trim().trimEnd('/') }.filter { it.isNotEmpty() && ADDR_SEP !in it }.distinct().take(MAX_ADDRESSES)
        // An older server (or one with nothing set) says nothing: keep the address the app
        // moved away from, or it could never go back to it.
        if (list.isEmpty() && serverId.isEmpty()) return false
        if (cur.addresses == list && cur.serverId == serverId) return false
        saveSession(cur.copy(addresses = list, serverId = serverId))
        return cur.knownAddresses != _session.value.knownAddresses
    }

    /**
     * Talk to the server at [url] from now on (one of [Session.knownAddresses]); the address
     * left stays known. Memory first, so the very next request goes there. Any thread.
     */
    fun useAddress(url: String) {
        val u = url.trim().trimEnd('/')
        var moved: Session? = null
        _session.update { cur ->
            moved = null
            if (!cur.isLoggedIn || cur.serverUrl.trimEnd('/') == u || u !in cur.knownAddresses) return@update cur
            val left = cur.serverUrl.trimEnd('/')
            cur.copy(serverUrl = u, addresses = (cur.addresses + left).distinct(), ownAddresses = (cur.ownAddresses - u + left).distinct().takeLast(MAX_OWN_ADDRESSES)).also { moved = it }
        }
        val next = moved ?: return
        scope.launch {
            write {
                // Only if the file still holds this login: a sign-out since then wins.
                if (it[KEY_TOKEN] == next.token) { it[KEY_SERVER] = next.serverUrl; it[KEY_ADDRESSES] = next.addresses.joinToString(ADDR_SEP); it[KEY_OWN_ADDRESSES] = next.ownAddresses.joinToString(ADDR_SEP) }
            }
        }
    }

    suspend fun setAdmin(admin: Boolean) {
        val cur = _session.value
        if (cur.isAdmin != admin) saveSession(cur.copy(isAdmin = admin))
    }

    /** Whether the server shows episode comments, as it last said (auth/me). */
    suspend fun setComments(on: Boolean) {
        val cur = _session.value
        if (cur.comments != on) saveSession(cur.copy(comments = on))
    }

    /** Whether the server has music Discover, as it last said (auth/me). */
    suspend fun setMusicDiscover(on: Boolean) {
        val cur = _session.value
        if (cur.musicDiscover != on) saveSession(cur.copy(musicDiscover = on))
    }

    suspend fun setDownloadsWifiOnly(on: Boolean) {
        _downloadsWifiOnly.value = on
        write { it[KEY_DL_WIFI] = on }
    }

    suspend fun cacheProfiles(json: String) {
        _cachedProfiles.value = json
        write { it[KEY_PROFILES_CACHE] = json }
    }

    suspend fun saveSession(s: Session) {
        if (s.token != null) _signedOut.value = null
        _session.value = s
        write {
            it[KEY_SERVER] = s.serverUrl
            if (s.token == null) it.remove(KEY_TOKEN) else it[KEY_TOKEN] = s.token
            it[KEY_USER] = s.userName
            it[KEY_ADMIN] = s.isAdmin
            it[KEY_COMMENTS] = s.comments
            it[KEY_MUSIC_DISCOVER] = s.musicDiscover
            if (s.profileId == null) it.remove(KEY_PROFILE_ID) else it[KEY_PROFILE_ID] = s.profileId
            it[KEY_PROFILE_NAME] = s.profileName
            it[KEY_PROFILE_AVATAR] = s.profileHasAvatar
            it[KEY_PROFILE_AVATAR_V] = s.profileAvatarVersion
            it[KEY_PROFILE_AVATAR_KEY] = s.profileAvatarKey
            it[KEY_TERMS] = s.acceptedTerms
            it[KEY_SETUP] = s.setupInProgress
            if (s.lastProfileId == null) it.remove(KEY_LAST_PROFILE) else it[KEY_LAST_PROFILE] = s.lastProfileId
            if (s.addresses.isEmpty()) it.remove(KEY_ADDRESSES) else it[KEY_ADDRESSES] = s.addresses.joinToString(ADDR_SEP)
            if (s.serverId.isEmpty()) it.remove(KEY_SERVER_ID) else it[KEY_SERVER_ID] = s.serverId
            if (s.ownAddresses.isEmpty()) it.remove(KEY_OWN_ADDRESSES) else it[KEY_OWN_ADDRESSES] = s.ownAddresses.joinToString(ADDR_SEP)
        }
    }

    /** Choose (or update) the active profile; a new avatar bumps the version so Coil refetches it. */
    suspend fun selectProfile(id: String, name: String, hasAvatar: Boolean, avatarKey: String = "") {
        val cur = _session.value
        val bump = if (cur.profileId == id) cur.profileAvatarVersion + 1 else 0
        saveSession(cur.copy(profileId = id, profileName = name, profileHasAvatar = hasAvatar, profileAvatarVersion = bump, profileAvatarKey = avatarKey, lastProfileId = id))
    }

    /** Back to the picker (Switch profile); remembers which profile we came from. */
    suspend fun clearProfile() {
        val cur = _session.value
        saveSession(cur.copy(profileId = null, profileName = "", profileHasAvatar = false, lastProfileId = cur.profileId ?: cur.lastProfileId))
    }

    /**
     * The server refused a request naming profile [id]: it was deleted on another device.
     * If it is still the active one, back to the picker, where it is no longer "the one
     * used last" either. A profile picked meanwhile is left alone. Any thread.
     */
    fun forgetProfile(id: String) {
        if (_session.value.profileId != id) return
        scope.launch {
            val cur = _session.value
            if (cur.profileId != id) return@launch
            val next = cur.copy(profileId = null, profileName = "", profileHasAvatar = false, lastProfileId = cur.lastProfileId?.takeIf { it != id })
            _session.value = next // before the file is written: the next request must not name it again
            onProfileForgotten?.invoke(id)
            saveSession(next)
        }
    }

    /** Told which profile [forgetProfile] dropped (set by RoxyApp: its queued reports go too). */
    @Volatile var onProfileForgotten: ((String) -> Unit)? = null

    /**
     * Why the server signed this device out, in words for the sign-in page (the server's
     * reason, docs/api/errors.md); null after a sign-in, and after a log out of one's own.
     */
    val signedOut: StateFlow<String?> get() = _signedOut

    /**
     * Back to the sign-in: everything of the session but the address goes. [signedOutWhy]:
     * the server ended this sign-in, and the sign-in page says so; the user name stays in
     * the form then (a person signed out elsewhere signs in again as the same user).
     */
    suspend fun clearSession(signedOutWhy: String? = null) {
        val was = _session.value
        val keepUrl = was.serverUrl
        val keepUser = if (signedOutWhy != null) was.userName else ""
        _signedOut.value = signedOutWhy
        _session.value = Session(serverUrl = keepUrl, userName = keepUser)
        _cachedProfiles.value = null
        // Whether there is music is the server's: the next sign-in may be to one with none.
        _hasMusic.value = false
        _hasManga.value = false
        _hasListen.value = false
        // Everything of the session but the address, so the file says what memory says: keys
        // left behind (admin, the avatar's version and key, setup) came back at the next start,
        // on a session with no login.
        write {
            it.remove(KEY_TOKEN)
            if (keepUser.isEmpty()) it.remove(KEY_USER) else it[KEY_USER] = keepUser
            it.remove(KEY_ADMIN)
            it.remove(KEY_COMMENTS)
            it.remove(KEY_MUSIC_DISCOVER)
            it.remove(KEY_PROFILE_ID)
            it.remove(KEY_PROFILE_NAME)
            it.remove(KEY_PROFILE_AVATAR)
            it.remove(KEY_PROFILE_AVATAR_V)
            it.remove(KEY_PROFILE_AVATAR_KEY)
            it.remove(KEY_LAST_PROFILE)
            it.remove(KEY_PROFILES_CACHE)
            it.remove(KEY_TERMS)
            it.remove(KEY_SETUP)
            it.remove(KEY_ADDRESSES)
            it.remove(KEY_SERVER_ID)
            it.remove(KEY_OWN_ADDRESSES)
            it.remove(KEY_HAS_MUSIC)
            it.remove(KEY_HAS_MANGA)
            it.remove(KEY_HAS_LISTEN)
        }
    }

    suspend fun saveSettings(s: PlayerSettings) {
        _settings.value = s
        write {
            it[KEY_HWDEC] = s.hwdec
            it[KEY_VO] = s.vo
            it[KEY_SMOOTH] = s.smoothMotion
            it[KEY_HDR_MODE] = if (s.hdrNative) HDR_NATIVE else HDR_TONEMAP
            it[KEY_ALANG] = s.audioLangs.joinToString(",")
            it[KEY_SUBMODE] = s.subMode
            it[KEY_SLANG] = s.subLang
            it[KEY_STATS] = s.showStats
            it[KEY_AUTOPLAY] = s.autoplay
            it[KEY_AUTOSKIP] = s.autoSkip
            it[KEY_SKIP_WINDOW_2] = s.skipWindowSec
            it[KEY_NEXT_CARD] = s.nextCard
            it[KEY_PASSTHROUGH] = s.passthrough
            it[KEY_QUALITY_WIFI] = s.qualityWifi
            it[KEY_QUALITY_MOBILE] = s.qualityMobile
            it[KEY_QUALITY_AUTO] = true
        }
    }

    private fun Preferences.toSession() = Session(
        serverUrl = this[KEY_SERVER].orEmpty(),
        token = this[KEY_TOKEN]?.takeIf { it.isNotEmpty() },
        userName = this[KEY_USER].orEmpty(),
        isAdmin = this[KEY_ADMIN] ?: false,
        comments = this[KEY_COMMENTS] ?: false,
        musicDiscover = this[KEY_MUSIC_DISCOVER] ?: false,
        profileId = this[KEY_PROFILE_ID]?.takeIf { it.isNotEmpty() },
        profileName = this[KEY_PROFILE_NAME].orEmpty(),
        profileHasAvatar = this[KEY_PROFILE_AVATAR] ?: false,
        profileAvatarVersion = this[KEY_PROFILE_AVATAR_V] ?: 0,
        profileAvatarKey = this[KEY_PROFILE_AVATAR_KEY].orEmpty(),
        acceptedTerms = this[KEY_TERMS].orEmpty(),
        lastProfileId = this[KEY_LAST_PROFILE]?.takeIf { it.isNotEmpty() },
        setupInProgress = this[KEY_SETUP] ?: false,
        addresses = this[KEY_ADDRESSES].orEmpty().split(ADDR_SEP).filter { it.isNotEmpty() },
        serverId = this[KEY_SERVER_ID].orEmpty(),
        ownAddresses = this[KEY_OWN_ADDRESSES].orEmpty().split(ADDR_SEP).filter { it.isNotEmpty() },
    )

    private fun Preferences.toPins(): List<ServerPin> =
        this[KEY_SERVER_PINS].orEmpty().mapNotNull { e ->
            val parts = e.split(PIN_SEP)
            if (parts.size == 3 && parts[0].isNotBlank()) ServerPin(parts[0], parts[1], parts[2]) else null
        }

    /**
     * A quality as it was saved. Every settings save stored the default of its day,
     * "original": before there was Auto that is nobody's choice, and Auto plays the same at
     * home. Saved since, it is one.
     */
    private fun Preferences.chosenQuality(saved: String?): String? = saved.takeIf { it != "original" || this[KEY_QUALITY_AUTO] == true }

    private fun Preferences.toSettings(): PlayerSettings {
        val d = PlayerSettings()
        return PlayerSettings(
            hwdec = this[KEY_HWDEC] ?: d.hwdec,
            vo = (this[KEY_VO] ?: d.vo).let { if (it == "gpu-next") "gpu" else it },
            smoothMotion = this[KEY_SMOOTH] ?: d.smoothMotion,
            hdrNative = hdrNativeFor(this[KEY_HDR_MODE], this[KEY_HDR_NATIVE], television),
            audioLangs = this[KEY_ALANG]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.takeIf { it.isNotEmpty() } ?: d.audioLangs,
            subMode = this[KEY_SUBMODE] ?: d.subMode,
            subLang = this[KEY_SLANG] ?: d.subLang,
            showStats = this[KEY_STATS] ?: d.showStats,
            autoplay = this[KEY_AUTOPLAY] ?: d.autoplay,
            autoSkip = this[KEY_AUTOSKIP] ?: d.autoSkip,
            // The default went from 15 to 20 s (2026-11-08); every settings save stored the old
            // one, so a 15 saved before then counts as the default. A choice made since is
            // kept under its own key.
            skipWindowSec = this[KEY_SKIP_WINDOW_2] ?: this[KEY_SKIP_WINDOW]?.takeIf { it != 15 } ?: d.skipWindowSec,
            nextCard = this[KEY_NEXT_CARD] ?: d.nextCard,
            passthrough = this[KEY_PASSTHROUGH] ?: d.passthrough,
            qualityWifi = chosenQuality(this[KEY_QUALITY_WIFI]) ?: d.qualityWifi,
            qualityMobile = chosenQuality(this[KEY_QUALITY_MOBILE]) ?: d.qualityMobile,
        )
    }

    private companion object {
        val KEY_SERVER = stringPreferencesKey("server_url")
        val KEY_TOKEN = stringPreferencesKey("token")
        val KEY_USER = stringPreferencesKey("user_name")
        val KEY_ADMIN = booleanPreferencesKey("is_admin")
        val KEY_COMMENTS = booleanPreferencesKey("server_comments")
        val KEY_MUSIC_DISCOVER = booleanPreferencesKey("server_music_discover")
        val KEY_PROFILE_ID = stringPreferencesKey("profile_id")
        val KEY_PROFILE_NAME = stringPreferencesKey("profile_name")
        val KEY_PROFILE_AVATAR = booleanPreferencesKey("profile_has_avatar")
        val KEY_PROFILE_AVATAR_V = intPreferencesKey("profile_avatar_v")
        val KEY_PROFILE_AVATAR_KEY = stringPreferencesKey("profile_avatar_key")
        val KEY_TERMS = stringPreferencesKey("accepted_terms")
        val KEY_SETUP = booleanPreferencesKey("setup_in_progress")
        val KEY_LAST_PROFILE = stringPreferencesKey("last_profile_id")
        val KEY_ADDRESSES = stringPreferencesKey("server_addresses")
        val KEY_SERVER_ID = stringPreferencesKey("server_id")
        const val ADDR_SEP = "\n"
        const val MAX_ADDRESSES = 8
        val KEY_OWN_ADDRESSES = stringPreferencesKey("own_addresses")
        const val MAX_OWN_ADDRESSES = 4
        // "_v2": "auto" (zero-copy first) became the default on 2026-10-31; the old key held
        // the previous default, mediacodec-copy, for everyone who ever saved a setting.
        val KEY_HWDEC = stringPreferencesKey("hwdec_v2")
        val KEY_SMOOTH = booleanPreferencesKey("smooth_motion")
        /** The old switch ("Native HDR (no styled subtitles)", off unless turned on): only its "on" is still read. */
        val KEY_HDR_NATIVE = booleanPreferencesKey("hdr_native")
        val KEY_HDR_MODE = stringPreferencesKey("hdr_mode")
        val KEY_VO = stringPreferencesKey("vo")
        val KEY_ALANG = stringPreferencesKey("audio_langs")
        // "_v2": full subtitles became the default on 2026-10-28; the old key held the previous default.
        val KEY_SUBMODE = stringPreferencesKey("sub_mode_v2")
        val KEY_SLANG = stringPreferencesKey("sub_lang")
        val KEY_STATS = booleanPreferencesKey("show_stats")
        val KEY_AUTOPLAY = booleanPreferencesKey("autoplay")
        val KEY_AUTOSKIP = booleanPreferencesKey("auto_skip")
        val KEY_SKIP_WINDOW = intPreferencesKey("skip_window_sec")
        val KEY_SKIP_WINDOW_2 = intPreferencesKey("skip_window_sec_2")
        val KEY_NEXT_CARD = booleanPreferencesKey("next_card")
        val KEY_PASSTHROUGH = stringPreferencesKey("audio_passthrough")
        val KEY_QUALITY_WIFI = stringPreferencesKey("quality_wifi")
        val KEY_QUALITY_MOBILE = stringPreferencesKey("quality_mobile")
        /** Saved by an app that has Auto: see [chosenQuality]. */
        val KEY_QUALITY_AUTO = booleanPreferencesKey("quality_auto_known")
        val KEY_DL_WIFI = booleanPreferencesKey("downloads_wifi_only")
        val KEY_PROFILES_CACHE = stringPreferencesKey("profiles_cache")
        val KEY_DISMISSED_UPDATE = intPreferencesKey("dismissed_update")
        val KEY_TOLD_UPDATE = intPreferencesKey("told_update")
        val KEY_SIDE = stringPreferencesKey("app_side")
        val KEY_HAS_MUSIC = booleanPreferencesKey("server_has_music")
        val KEY_HAS_MANGA = booleanPreferencesKey("server_has_manga")
        val KEY_HAS_LISTEN = booleanPreferencesKey("server_has_podcasts")
        val KEY_LISTEN_SPEED = androidx.datastore.preferences.core.floatPreferencesKey("listen_speed")
        val KEY_LISTEN_SKIP_SILENCE = booleanPreferencesKey("listen_skip_silence")
        val KEY_LAST_SOUND = stringPreferencesKey("last_sound")
        val KEY_MANGA_LOOK = stringPreferencesKey("manga_look")
        /** What levelling was before it had a Loud: on or off. Read for [KEY_MUSIC_LEVELLING_MODE] when that is not set. */
        val KEY_MUSIC_LEVELLING = booleanPreferencesKey("music_levelling")
        val KEY_MUSIC_LEVELLING_MODE = stringPreferencesKey("music_levelling_mode")
        val KEY_MUSIC_AUTOPLAY = booleanPreferencesKey("music_autoplay")
        val KEY_MUSIC_MOBILE_QUALITY = stringPreferencesKey("music_mobile_quality")
        val KEY_MUSIC_BACKDROP = stringPreferencesKey("music_backdrop")
        val KEY_MUSIC_TV_BESIDE = stringPreferencesKey("music_tv_beside")
        val KEY_MUSIC_BACKDROP_MOVES = booleanPreferencesKey("music_backdrop_moves")
        val KEY_MUSIC_HOME_HIDDEN = androidx.datastore.preferences.core.stringSetPreferencesKey("music_home_hidden")
        val KEY_MUSIC_VISUALISERS = androidx.datastore.preferences.core.stringSetPreferencesKey("music_visualisers")
        val VISUALISERS_AT_FIRST = setOf("rings", "burst", "particles")
        /** The open player's background until one is chosen: rising discs of light in the cover's colours (the owner, 2026-12-27; the blurred cover before). */
        val BACKDROP_AT_FIRST = "bokeh"
        val KEY_MUSIC_THEME_BEHIND = stringPreferencesKey("music_theme_behind")
        val KEY_MUSIC_THEME_OVER = stringPreferencesKey("music_theme_over")
        val KEY_MUSIC_THEMES_ANNOUNCED = androidx.datastore.preferences.core.stringSetPreferencesKey("music_themes_announced")
        val KEY_SERVER_PINS = stringSetPreferencesKey("server_pins")
        const val PIN_SEP = "\u001f"
        const val MAX_PINS = 8
    }
}

internal const val HDR_NATIVE = "native"
internal const val HDR_TONEMAP = "tonemap"

/**
 * Whether HDR files are shown as native HDR. A choice made since native HDR has
 * subtitles ([mode]) is kept. Without one: on where it was turned on before
 * ([oldSwitch]), and on a TV, whose graphics chip cannot tone-map a 4K film in time
 * (about 15 frames a second, measured); off on a phone, which can. The old switch's
 * "off" is not a choice: it was the only way to have subtitles.
 */
internal fun hdrNativeFor(mode: String?, oldSwitch: Boolean?, television: Boolean): Boolean = when (mode) {
    HDR_NATIVE -> true
    HDR_TONEMAP -> false
    else -> oldSwitch == true || television
}
