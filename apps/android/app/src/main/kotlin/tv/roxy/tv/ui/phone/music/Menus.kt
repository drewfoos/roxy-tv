package tv.roxy.tv.ui.phone.music

import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material.icons.filled.CheckBox
import androidx.compose.material.icons.outlined.Equalizer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddPhotoAlternate
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.filled.RadioButtonChecked
import androidx.compose.material.icons.outlined.Wallpaper
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tv.roxy.tv.api.MusicActions
import tv.roxy.tv.api.MusicPlaylist
import tv.roxy.tv.api.MusicTrack
import tv.roxy.tv.api.RadioOf
import tv.roxy.tv.music.KEPT_ALONE
import tv.roxy.tv.music.KeptSongs
import tv.roxy.tv.music.PlayedFrom

/*
 * The menus of the music's side: a song's, and that of a thing made of songs (an album, an
 * artist, a playlist). What they offer, in what order, and what each says when it is done
 * are the web's (apps/web/src/music/Menus.tsx). Not carried over: "Copy link" and
 * "Download", which are a browser's.
 */

// ---- a word said in passing

/** How long a word of the music's side stays up. */
const val TOAST_SHOWN_MS = 2_600L

/** What the music's side says in passing ("Added to the queue"): one thing at a time, the newer in the older's place. */
/** One thing to do about what was just said: a word to press, and what the press does. */
class ToastAction(val label: String, val onClick: () -> Unit)

/** What is being waited for is said once it takes this long: an answer sooner than that says it itself. */
const val SAID_AFTER_MS = 700L

/** A saying that offers something to do stays this long: long enough to read it and reach it. */
const val TOAST_WITH_ACTION_MS = 6_000L

class ToastHost {
    /** What is said now, with a count that tells one saying from the next of the same words. */
    var said by mutableStateOf<Pair<Int, String>?>(null)
        private set
    private var count = 0

    /** What can be done about what is said (Undo), while it is said. */
    var action by mutableStateOf<ToastAction?>(null)
        private set

    /** What is said stays until [letGo]: something under way (an update downloading), its words changing as it goes. */
    var held by mutableStateOf(false)
        private set

    fun show(text: String, action: ToastAction? = null) {
        held = false
        this.action = action
        said = ++count to text
    }

    /** Says [text] until [letGo], in place of what was said; a held saying keeps its number, so its words change where they stand. */
    fun hold(text: String) {
        val n = said?.first?.takeIf { held } ?: ++count
        held = true
        action = null
        said = n to text
    }

    /** What was held is over: it goes (a saying that is not held has its own time). */
    fun letGo() {
        if (!held) return
        held = false
        said = null
    }

    /** The saying numbered [n] has had its time: it goes, unless another took its place. */
    fun gone(n: Int) {
        if (said?.first == n) { said = null; action = null }
    }
}

val LocalToast = staticCompositionLocalOf { ToastHost() }

/** Draws what [host] says, above the bars at the screen's foot ([bottomInset]), for [TOAST_SHOWN_MS]. */
@Composable
fun ToastLayer(host: ToastHost, bottomInset: Dp, modifier: Modifier = Modifier) {
    val said = host.said ?: return
    val look = LocalMusicLook.current
    val action = host.action
    val held = host.held
    LaunchedEffect(said.first, held) {
        if (held) return@LaunchedEffect
        delay(if (action != null) TOAST_WITH_ACTION_MS else TOAST_SHOWN_MS)
        host.gone(said.first)
    }
    Box(modifier = modifier.fillMaxSize().padding(bottom = bottomInset + 14.dp, start = 24.dp, end = 24.dp), contentAlignment = Alignment.BottomCenter) {
        // A quiet card with a hairline, not a filled pill: it says something in passing and is gone.
        Row(
            modifier = Modifier.clip(MusicShape.toast).background(look.cardHigh).border(0.5.dp, look.text.copy(alpha = 0.25f), MusicShape.toast).padding(start = 18.dp, end = if (action != null) 6.dp else 18.dp).semantics(mergeDescendants = true) {}.testTag("music-toast"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The words give way to the action, never the other way: measured first and unweighted, a long message
            // ("<a long song's name> is in your library") took the whole width and left "Play" none (Drew's phone,
            // 2026-12-20). Weighted but not filled, a short one still hugs its words; a long one takes two lines.
            Text(said.second, fontSize = MusicType.medium, fontWeight = FontWeight.SemiBold, color = look.text, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false).padding(vertical = 11.dp))
            if (action != null) Text(
                action.label, fontSize = MusicType.medium, fontWeight = FontWeight.Bold, color = look.accent,
                modifier = Modifier.padding(start = 8.dp).clip(MusicShape.button).clickable(role = Role.Button) { action.onClick(); host.gone(said.first) }.padding(horizontal = 12.dp, vertical = 11.dp).testTag("music-toast-action"),
            )
        }
    }
}

// ---- asking for a name

/** A name is at most this long (docs/api/music.md, "Playlists"). */
const val NAME_MOST = 120

/** A name as it is sent: without the blanks around it; null when nothing is left to send. */
fun nameToSend(typed: String, most: Int = NAME_MOST): String? = typed.trim().take(most).takeIf { it.isNotEmpty() }

/** A name to ask for: for what ([title]), the button's word ([action]), what stands there to begin with, and what is done with the name. */
class NameAsk(
    val title: String, val action: String, val initial: String = "",
    /** What the empty field says, a sentence under the title, and the most that is taken: an address to ask for is none of a name's. */
    val hint: String = "Name", val note: String? = null, val most: Int = NAME_MOST, val address: Boolean = false,
    val submit: suspend (String) -> Unit,
)

class NameHost {
    var ask by mutableStateOf<NameAsk?>(null)
        private set

    fun show(ask: NameAsk) {
        this.ask = ask
    }

    fun close() {
        ask = null
    }
}

val LocalNames = staticCompositionLocalOf { NameHost() }

/**
 * Asks for the name [host] wants: a field, Cancel and the action. The action is there
 * once a name is typed (blanks alone are none). What the server refuses is said in its own
 * words, under the field, and the window stays; done, it closes.
 */
@Composable
fun NameLayer(host: NameHost, scope: CoroutineScope, modifier: Modifier = Modifier) {
    val ask = host.ask ?: return
    val look = LocalMusicLook.current
    var typed by remember(ask) { mutableStateOf(ask.initial) }
    var refused by remember(ask) { mutableStateOf<String?>(null) }
    var busy by remember(ask) { mutableStateOf(false) }
    val name = nameToSend(typed, ask.most)
    val send = {
        if (name != null && !busy) {
            busy = true
            refused = null
            scope.launch {
                try {
                    ask.submit(name)
                    if (host.ask === ask) host.close()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    refused = e.message?.takeIf { it.isNotBlank() } ?: "That did not work."
                } finally {
                    busy = false
                }
            }
        }
    }
    androidx.activity.compose.BackHandler { host.close() }
    Box(modifier = modifier.fillMaxSize().testTag("music-name"), contentAlignment = Alignment.Center) {
        Box(
            modifier = Modifier.fillMaxSize().background(look.scrim)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { host.close() }.semantics { contentDescription = "Cancel" },
        )
        Column(
            modifier = Modifier.padding(horizontal = 28.dp).imePadding().navigationBarsPadding().fillMaxWidth().clip(MusicShape.window).background(look.sheet)
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {}.padding(22.dp),
        ) {
            Text(ask.title, fontSize = MusicType.head, fontWeight = FontWeight.Bold, color = look.text)
            if (ask.note != null) Text(ask.note, fontSize = MusicType.medium, lineHeight = 18.sp, color = look.soft, modifier = Modifier.padding(top = 8.dp))
            TextField(
                value = typed, onValueChange = { typed = it.take(ask.most); refused = null }, singleLine = true,
                placeholder = { Text(ask.hint, color = look.soft, maxLines = 1) },
                keyboardOptions = if (ask.address) KeyboardOptions(imeAction = ImeAction.Done, keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri, autoCorrectEnabled = false) else KeyboardOptions(imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { send() }),
                // A field with a frame and nothing inside it (the reference's), not a filled one.
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent, focusedTextColor = look.text, unfocusedTextColor = look.text,
                    cursorColor = look.accent, focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                ),
                modifier = Modifier.fillMaxWidth().padding(top = 14.dp).clip(RoundedCornerShape(16.dp)).border(1.dp, look.text.copy(alpha = 0.39f), RoundedCornerShape(16.dp)).testTag("name-field"),
            )
            if (refused != null) Text(refused.orEmpty(), fontSize = 13.sp, lineHeight = 17.sp, color = look.accent, modifier = Modifier.padding(top = 10.dp).testTag("name-refused"))
            Row(modifier = Modifier.fillMaxWidth().padding(top = 18.dp), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
                Text(
                    "Cancel", fontSize = MusicType.medium, fontWeight = FontWeight.SemiBold, color = look.soft,
                    modifier = Modifier.clip(MusicShape.button).clickable(role = Role.Button) { host.close() }.padding(horizontal = 16.dp, vertical = 10.dp).testTag("name-cancel"),
                )
                val can = name != null && !busy
                Text(
                    ask.action, fontSize = MusicType.medium, fontWeight = FontWeight.SemiBold, color = if (can) look.onFill else look.soft,
                    modifier = Modifier.padding(start = 6.dp).clip(MusicShape.button).background(if (can) look.fill else look.cardHigh)
                        .clickable(enabled = can, role = Role.Button) { send() }.semantics { if (!can) disabled() }.padding(horizontal = 18.dp, vertical = 10.dp).testTag("name-action"),
                )
            }
        }
    }
}

/** The player's own entry of its song's menu: volume levelling, with how it stands; a press turns it the other way. */
fun levellingEntry(mode: String, open: () -> Unit): SheetEntry = SheetEntry("Volume levelling", detail = LEVELLINGS.firstOrNull { it.first == mode }?.second ?: "Normal") { open() }

/** Levelling's choices, in the list's order: the setting, its name, what it does (the web's words; short enough to stand beside the name on a narrow phone: SheetRowTest). */
val LEVELLINGS = listOf(
    Triple(tv.roxy.tv.music.LEVEL_OFF, "Off", "As each song was made"),
    Triple(tv.roxy.tv.music.LEVEL_QUIET, "Quiet", "Even, a little quieter"),
    Triple(tv.roxy.tv.music.LEVEL_NORMAL, "Normal", "Even loudness"),
)

/** The list of levelling's choices, the one in use marked; a press uses it. */
fun levellingChoices(mode: String, set: (String) -> Unit): SheetAsk = SheetAsk(
    "Volume levelling", "How loud songs play",
    entries = LEVELLINGS.map { (k, name, what) ->
        SheetEntry(name, icon = if (k == mode) Icons.Filled.RadioButtonChecked else Icons.Outlined.RadioButtonUnchecked, detail = what) { set(k) }
    },
)

/** The player's menu entry for the quality songs are streamed at on mobile data (music/SongStreams.kt): what it is, and a press opens the list. */
fun mobileQualityEntry(quality: String, open: () -> Unit): SheetEntry =
    SheetEntry("Quality on mobile data", detail = tv.roxy.tv.music.SONG_QUALITIES.firstOrNull { it.first == quality }?.second ?: "High") { open() }

/** The qualities for mobile data, the one in use marked; a press uses it. On Wi-Fi a song is the file as it is, and a song kept on the phone is its copy. */
fun mobileQualityChoices(quality: String, set: (String) -> Unit): SheetAsk = SheetAsk(
    "Quality on mobile data", "On Wi-Fi songs play as they are",
    entries = tv.roxy.tv.music.SONG_QUALITIES.map { (k, name, what) ->
        SheetEntry(name, icon = if (k == quality) Icons.Filled.RadioButtonChecked else Icons.Outlined.RadioButtonUnchecked, detail = what) { set(k) }
    },
)

/** The player's menu entry that says which background it wears and opens the list of them ([backdropChoices]; Backdrop.kt). */
fun backdropEntry(kind: String, open: () -> Unit): SheetEntry =
    SheetEntry("Background", icon = Icons.Outlined.Wallpaper, detail = BACKDROPS.firstOrNull { it.first == kind }?.second ?: "Off") { open() }

/**
 * The list of backgrounds, the one worn marked; a press wears it. "Your picture" with no
 * picture chosen yet asks for one first ([pickPicture]: Android's photo picker), and once
 * there is one, the list offers to choose another. On a TV, which has no picker, there is
 * no such choice ([pickPicture] null).
 */
fun backdropChoices(kind: String, hasPicture: Boolean, set: (String) -> Unit, pickPicture: (() -> Unit)?): SheetAsk = SheetAsk(
    "Background", "Behind the player",
    entries = BACKDROPS.filter { pickPicture != null || it.first != IMAGE }.map { (k, name) ->
        val worn = k == kind || (k == "off" && !backdropWorn(kind))
        SheetEntry(name, icon = if (worn) Icons.Filled.RadioButtonChecked else Icons.Outlined.RadioButtonUnchecked, detail = if (k == IMAGE && !hasPicture) "Choose one" else null) {
            if (k == IMAGE && !hasPicture) pickPicture?.invoke() else set(k)
        }
    } + listOfNotNull(if (hasPicture && pickPicture != null) SheetEntry("Choose another picture", icon = Icons.Outlined.AddPhotoAlternate) { pickPicture() } else null),
)

/** The player's menu entry that says which visualisers are on and opens the list of them ([visualiserChoices]; Visualisers.kt). */
fun visualiserEntry(choice: VisualiserChoice, open: () -> Unit): SheetEntry =
    SheetEntry("Visualiser", icon = Icons.Outlined.Equalizer, detail = choice.summary) { open() }

/**
 * The list of visualisers, as the reference lists them: the main styles (one at a time,
 * the one on marked), then the extras that go with anything (each ticked or not), then the
 * cover's colours. A press changes the choice ([set]); the list is shown again with it.
 */
fun visualiserChoices(choice: VisualiserChoice, set: (VisualiserChoice) -> Unit): SheetAsk = SheetAsk(
    "Visualiser", "Moves with the music",
    entries = VISUALISER_MAINS.map { (k, name) ->
        SheetEntry(name, icon = if (choice.main == k) Icons.Filled.RadioButtonChecked else Icons.Outlined.RadioButtonUnchecked) { set(choice.withMain(k)) }
    } + VISUALISER_EXTRAS.map { (k, name) ->
        SheetEntry(name, icon = if (choice.has(k)) Icons.Filled.CheckBox else Icons.Outlined.CheckBoxOutlineBlank) { set(choice.toggled(k)) }
    } + SheetEntry("Colours from the cover", icon = if (choice.coverColours) Icons.Filled.CheckBox else Icons.Outlined.CheckBoxOutlineBlank) { set(choice.toggled(COVER_COLOURS)) },
)

/** The player's menu entry for a theme layer ([over]: over the whole app, else behind the music's pages): what it shows, and a press opens the list ([themeChoices]). */
fun themeEntry(chosen: String, now: java.time.LocalDateTime, over: Boolean, open: () -> Unit): SheetEntry {
    val shown = tv.roxy.tv.music.Themes.shown(chosen, now)
    val detail = if (chosen == tv.roxy.tv.music.Themes.AUTO) {
        if (shown == tv.roxy.tv.music.Themes.NONE) "By the calendar" else "By the calendar: ${tv.roxy.tv.music.Themes.nameOf(shown)}"
    } else {
        tv.roxy.tv.music.Themes.nameOf(chosen)
    }
    return SheetEntry(if (over) "Theme over everything" else "Theme", icon = if (over) Icons.Outlined.Layers else Icons.Outlined.AutoAwesome, detail = detail) { open() }
}

/** The list of themes for a layer: by the calendar, none, then each; the one chosen marked. */
fun themeChoices(chosen: String, over: Boolean, set: (String) -> Unit): SheetAsk = SheetAsk(
    if (over) "Theme over everything" else "Theme", if (over) "Over every page, faintly" else "Behind the music's pages",
    entries = (listOf(tv.roxy.tv.music.Themes.AUTO, tv.roxy.tv.music.Themes.NONE) + tv.roxy.tv.music.Themes.ALL.map { it.first }).map { k ->
        SheetEntry(tv.roxy.tv.music.Themes.nameOf(k), icon = if (k == chosen) Icons.Filled.RadioButtonChecked else Icons.Outlined.RadioButtonUnchecked) { set(k) }
    },
)

/** The player's menu entry that has its background move with the music or keep still. */
fun backdropMovesEntry(on: Boolean, set: (Boolean) -> Unit): SheetEntry = SheetEntry("Background moves with the music", detail = if (on) "On" else "Off") { set(!on) }


/** The player's menu entry that turns autoplay (songs like the last go on when the queue runs out) on or off. */
fun autoplayEntry(on: Boolean, set: (Boolean) -> Unit): SheetEntry = SheetEntry("Autoplay similar songs", detail = if (on) "On" else "Off") { set(!on) }

// ---- the menus

/** Where a menu's "Go to" leads. Set by the phone's shell (it puts the player away and opens the page on the music's side). */
class MusicGo(val album: (id: String) -> Unit = {}, val artist: (id: String) -> Unit = {})

private fun songs(n: Int) = plural(n, "song")

/**
 * What is said when songs are kept ([what]: "it", "6 songs"): when they will come, if not
 * now ("Keeping 6 songs on the phone" while they only waited for Wi-Fi: PM-5).
 */
internal fun keepingWords(what: String, waits: tv.roxy.tv.music.KeptWait?): String = "Keeping $what on the phone" + when (waits) {
    tv.roxy.tv.music.KeptWait.Wifi -> " when you're on Wi-Fi"
    tv.roxy.tv.music.KeptWait.SignIn -> " when you sign in"
    tv.roxy.tv.music.KeptWait.Network -> " when the phone is connected"
    null -> ""
}

/**
 * The menus of the music's side and what their entries do. One is made by the phone's
 * shell with the player's hands, the sheet the menus rise in, the window that asks for a
 * name, the words said in passing, the ways to a page, and the server.
 */
class MusicMenus(
    private val hands: PlayerHands, val sheet: SheetHost, private val names: NameHost, private val toast: ToastHost,
    private val go: MusicGo, private val server: MusicActions, private val scope: CoroutineScope,
    /** The songs kept on the phone; without it (a test of something else) the menus do not speak of keeping. */
    private val kept: KeptSongs? = null,
    /** The hearts; without them a song's menu has no "Like". */
    private val hearts: tv.roxy.tv.music.Hearts? = null,
    /** Albums, playlists and the liked songs kept as a whole (music/KeptGroups.kt); without them a group is kept as its songs are now. */
    groups: tv.roxy.tv.music.KeptGroups? = null,
    /** What is kept for later while the server cannot be reached (music/Marks.kt; OA-3); without it, such a change is refused. */
    private val later: tv.roxy.tv.music.Later? = null,
    /** Whether the server is known to be away just now: what only it has is not asked for then. */
    private val away: () -> Boolean = { false },
) {
    /** Keeping a group whole, as the pages' keep buttons, these menus and the Playlists tab ask it (KeptGroups.kt). */
    val keep: KeepHands? = groups?.let { KeepHands(it, sheet, toast, scope) }

    /** A song's heart, as an entry of its menu: given or taken there as on its row. */
    private fun liking(track: MusicTrack): SheetEntry? {
        val h = hearts ?: return null
        val on = h.isOn("track", track.id, track.favorite)
        // Said once the server has it: "Added" for a heart that was not saved was the one false "done" of the
        // music's side (error audit 2026-12-20, PM-1). Not saved, the hearts say that instead (Hearts.notSaved).
        return SheetEntry(if (on) "Unlike" else "Like") { h.toggle("track", track.id, track.favorite, saved = { toast.show(if (on) "Taken from your liked songs" else "Added to your liked songs") }) }
    }

    /**
     * A song's own entry for keeping: one that could not be kept is tried again (it offered
     * "Remove from the phone" for a song that was not there: PM-4); kept for its own sake it
     * can be let go; else it can be kept.
     */
    private fun keeping(track: MusicTrack): SheetEntry? {
        val k = kept ?: return null
        val had = k.index.value.songs[track.id]
        return when {
            had?.state == tv.roxy.tv.music.KeptState.Failed -> SheetEntry("Try keeping again") { k.retry(track.id); toast.show(keepingWords("it", k.waitsNow())) }
            KEPT_ALONE in had?.groups.orEmpty() -> SheetEntry("Remove from the phone") { k.dropSong(track.id); toast.show("Removed from the phone") }
            // On the phone because of an album, a playlist or the liked songs (the menu's head says which): it can be kept
            // on its own as well, and then stays when they go (OM-11: it offered "Keep on the phone" as if it were not there).
            had != null -> SheetEntry("Keep on its own too") { k.keep(listOf(track)); toast.show("Kept on its own too: it stays when the others go") }
            else -> SheetEntry("Keep on the phone") { k.keep(listOf(track)); toast.show(keepingWords("it", k.waitsNow())) }
        }
    }

    /**
     * Why the song is on the phone, or coming to it, in a line under its menu's head: on its
     * own, and with which album, playlist or the liked songs (OM-11). Null: it is not kept.
     */
    private fun keptNote(track: MusicTrack): String? {
        val k = kept ?: return null
        val had = k.index.value.songs[track.id] ?: return null
        val names = keep?.groups?.list()?.associate { it.key to it.title }.orEmpty()
        return tv.roxy.tv.music.keptReason(had, names)
    }

    /**
     * An album's or a playlist's entry for keeping its songs (an artist is not one thing to
     * keep, as it is not one to save on the web). With the kept groups ([keep]) it is kept
     * whole and follows its changes, a big batch asked about first, and letting it go is
     * asked about; without them, its songs as they are now.
     */
    private fun keeping(from: PlayedFrom?, title: String, tracks: suspend () -> List<MusicTrack>): SheetEntry? {
        val k = kept ?: return null
        if (from == null || (from.kind != "album" && from.kind != "playlist")) return null
        val group = from.kind + ":" + from.id
        keep?.let { hands ->
            val ref = GroupRef(group, title)
            return if (hands.groups.isKept(group)) SheetEntry("Remove from the phone") { hands.askToLetGo(ref) }
            else SheetEntry("Keep on the phone") { hands.keep(ref, tracks) }
        }
        return if (k.index.value.has(group)) SheetEntry("Remove from the phone") { k.drop(group); toast.show("Removed from the phone") }
        else SheetEntry("Keep on the phone") { with(tracks, { n -> keepingWords(songs(n), k.waitsNow()) }) { k.keep(it, group) } }
    }

    private var asks = 0
    private var waits = 0

    /**
     * Songs being asked for, to be started when they come: whether they come too late.
     *  - Something else was pressed since: that is what is wanted, and it plays on. On a slow
     *    line a mix pressed a while ago took the place of the song pressed after it.
     *  - A video was opened since, and it plays on (on the phone a song that starts closes
     *    the video: the same mix ended the episode started after it). That is said.
     */
    private inner class Start {
        private val mine = ++asks
        private val starts = hands.starts()
        private val videos = hands.gaveWay()
        fun overtaken(): Boolean = mine != asks || starts != hands.starts()
        fun tooLate(): Boolean = overtaken() || (hands.gaveWay() != videos).also { if (it) toast.show("The music was not started: a video plays") }
    }

    /**
     * Does [ask], which waits for the server, and says [words] while it takes longer than a
     * moment: on a slow line a press that shows nothing for seconds is pressed again.
     */
    private suspend fun <T> saying(words: String, ask: suspend () -> T): T {
        // (Something held already, an update coming down, is not talked over; and it is said until the newest ask is over.)
        val mine = ++waits
        val says = scope.launch { delay(SAID_AFTER_MS); if (!toast.held) toast.hold(words) }
        try {
            return ask()
        } finally {
            says.cancel()
            if (mine == waits && toast.held && toast.said?.second == words) toast.letGo()
        }
    }

    /**
     * Reads the songs and does [what] with them, saying [said] of it; a failed read is said
     * instead, and nothing done. [starts]: it starts the music, so it is not done over what was
     * started meanwhile ([Start]).
     */
    private fun with(tracks: suspend () -> List<MusicTrack>, said: ((Int) -> String)? = null, starts: Boolean = false, what: (List<MusicTrack>) -> Unit) {
        val start = if (starts) Start() else null
        scope.launch {
            val t = try {
                if (start != null) saying("Loading the songs…", tracks) else tracks()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (start?.overtaken() != true) toast.show("That could not be read from the server")
                return@launch
            }
            if (t.isEmpty() || start?.tooLate() == true) return@launch
            what(t)
            // Songs, each once: the queue and the phone take a song once (a list can hold one twice).
            said?.let { toast.show(it(t.distinctBy { s -> s.id }.size)) }
        }
    }

    /** The song of this [id] as its copy on the phone has it; null: it is not on the phone. */
    fun onPhone(id: String): MusicTrack? = kept?.index?.value?.songs?.get(id)?.takeIf { it.state == tv.roxy.tv.music.KeptState.Kept }?.track

    /** That song for its menu: as its copy has it, else as the server says; null: it is gone, or could not be asked for. */
    suspend fun find(id: String): MusicTrack? = onPhone(id) ?: if (away()) null else try {
        saying("Loading the song…") { server.tracksByIds(listOf(id)) }.firstOrNull()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /**
     * Plays one song known from earlier by its [id] alone (a recent search), and tells
     * [started] once it is in the player. Its copy on the phone plays at once, whatever the
     * connection; any other is asked for as it is now (its file may have changed since, or be
     * gone), and what is in the way is said.
     */
    fun playAgain(id: String, started: () -> Unit = {}) {
        val here = onPhone(id)
        if (here != null) {
            hands.play(listOf(here), 0, null)
            started()
            return
        }
        val start = Start()
        if (away()) {
            toast.show("That song is not on this phone")
            return
        }
        scope.launch {
            val found = try {
                saying("Loading the song…") { server.tracksByIds(listOf(id)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!start.overtaken()) toast.show(tv.roxy.tv.data.friendlyError(e, "the song"))
                return@launch
            }
            if (start.tooLate()) return@launch
            if (found.isEmpty()) {
                toast.show("That song is not in the library any more")
                return@launch
            }
            hands.play(found, 0, null)
            started()
        }
    }

    /**
     * A radio: songs that go with this one (or this artist, this album), picked by the
     * server and played from the first. It takes the queue's place, as Play does; an empty
     * one, or one that could not be made, leaves the queue as it is.
     */
    fun radio(of: RadioOf) {
        val start = Start()
        scope.launch {
            val r = try {
                saying("Making the radio…") { server.radio(of) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!start.overtaken()) toast.show("The radio could not be made")
                return@launch
            }
            if (r.isEmpty() || start.tooLate()) return@launch
            hands.play(r, 0, null)
            toast.show("Radio started: " + songs(r.size))
        }
    }

    /**
     * The playlists to add [tracks] to: "New playlist" first, then the profile's, the one
     * changed last first, each with what it holds. With no answer from the server, those kept
     * on the phone, and what is added to one waits there to be sent (OA-3: it was refused, in
     * words that blamed the server).
     */
    private fun pickPlaylist(tracks: suspend () -> List<MusicTrack>) {
        // The menu it was asked for in stays up meanwhile ([SheetEntry.opens]). Closed, or another opened: the list is not wanted any more.
        val over = sheet.ask
        fun show(list: SheetAsk) { if (sheet.ask === over) sheet.show(list) }
        fun refuse(words: String) { if (over != null && sheet.ask === over) sheet.close(); toast.show(words) }
        scope.launch {
            val lists = try {
                saying("Loading your playlists…") { server.playlists() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val l = later?.takeIf { tv.roxy.tv.music.noAnswer(e) }
                if (l == null) {
                    refuse("That could not be read from the server")
                    return@launch
                }
                val known = l.playlists()
                if (known.isEmpty()) refuse("No playlist is on this phone to add it to")
                else show(SheetAsk("Add to playlist", null, known.map { list -> SheetEntry(list.name, detail = songs(list.trackCount)) { addTo(list, tracks) } }, note = l.pickWords()))
                return@launch
            }
            show(
                SheetAsk(
                    "Add to playlist", null,
                    listOf(SheetEntry("New playlist") { newPlaylist(tracks) }) + lists.map { list -> SheetEntry(list.name, detail = songs(list.trackCount)) { addTo(list, tracks) } },
                ),
            )
        }
    }

    /**
     * The songs go to the end of [list]; one that is in it already is added again, unasked (as
     * the web does). With no answer from the server they are added on the phone for now, and
     * sent when it can be reached (an addition never undoes another: OA-3).
     */
    private fun addTo(list: MusicPlaylist, tracks: suspend () -> List<MusicTrack>) {
        scope.launch {
            val t = try {
                tracks()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                toast.show("Could not add to " + list.name)
                return@launch
            }
            if (t.isEmpty()) return@launch
            try {
                server.addToPlaylist(list.id, t.map { it.id })
                toast.show("Added " + songs(t.size) + " to " + list.name)
                // Kept on the phone: what was added is fetched.
                keep?.groups?.refresh(tv.roxy.tv.music.groupKey(tv.roxy.tv.music.GROUP_PLAYLIST, list.id))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val l = later?.takeIf { tv.roxy.tv.music.noAnswer(e) }
                if (l != null) {
                    l.add(list.id, list.name, t.map { it.id })
                    toast.show(l.addWords(t.size, list.name))
                } else toast.show("Could not add to " + list.name)
            }
        }
    }

    /** Asks for a name and makes the playlist with the songs in it, in one go. */
    private fun newPlaylist(tracks: suspend () -> List<MusicTrack>) {
        names.show(
            NameAsk("New playlist", "Create") { name ->
                val t = tracks()
                val made = server.createPlaylist(name, t.map { it.id })
                toast.show(if (t.isNotEmpty()) "Added " + songs(t.size) + " to " + made.name else "Made " + made.name)
                keep?.groups?.madeHere(made.id)
            },
        )
    }

    /**
     * What a playlist's page adds to its menu: Rename, and Delete, which asks once more (a
     * playlist is not brought back; its songs stay). [changed]: the page reads itself
     * again; [gone]: the playlist is no more, and its page is left.
     */
    fun playlistOwn(list: MusicPlaylist, changed: () -> Unit, gone: () -> Unit): List<SheetEntry> = listOf(
        SheetEntry("Rename") {
            names.show(NameAsk("Rename the playlist", "Rename", initial = list.name) { name ->
                server.renamePlaylist(list.id, name)
                keep?.groups?.refresh(tv.roxy.tv.music.groupKey(tv.roxy.tv.music.GROUP_PLAYLIST, list.id))
                changed()
            })
        },
        SheetEntry("Delete", danger = true) {
            sheet.show(
                SheetAsk(
                    "Delete " + list.name + "?", "Its songs stay in the library.",
                    // "Keep it" lies where "Delete" lay: a second press of the same finger keeps.
                    listOf(
                        SheetEntry("Delete it for good", danger = true, second = true) {
                            scope.launch {
                                try {
                                    server.deletePlaylist(list.id)
                                    // Kept on the phone: its songs go with it (those kept otherwise stay).
                                    keep?.groups?.letGo(tv.roxy.tv.music.groupKey(tv.roxy.tv.music.GROUP_PLAYLIST, list.id))
                                    gone()
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    toast.show("The playlist could not be deleted")
                                }
                            }
                        },
                        SheetEntry("Keep it") {},
                    ),
                ),
            )
        },
    )

    /**
     * What a playlist's row adds to its song's menu: the song is taken out of the playlist
     * (this entry of it: a song can be in it twice). It is gone from the page at once
     * ([removed]); not saved, it is put back ([back]) and that is said; saved, the page
     * reads itself again ([changed]).
     */
    fun takeOut(listId: String, entryId: Long, removed: () -> Unit, back: () -> Unit, changed: () -> Unit): SheetEntry = SheetEntry("Remove from this playlist", danger = true) {
        removed()
        scope.launch {
            try {
                server.removeFromPlaylist(listId, listOf(entryId))
                // Kept on the phone: the song taken out goes (unless it is in the playlist again, or kept otherwise).
                keep?.groups?.refresh(tv.roxy.tv.music.groupKey(tv.roxy.tv.music.GROUP_PLAYLIST, listId))
                changed()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                back()
                toast.show("That change was not saved")
            }
        }
    }

    /** Asks for a name and makes an empty playlist ([changed]: the list of playlists reads itself again). */
    fun newPlaylist(changed: () -> Unit) {
        names.show(NameAsk("New playlist", "Create") { name ->
            val made = server.createPlaylist(name, emptyList())
            toast.show("Made " + made.name)
            keep?.groups?.madeHere(made.id)
            changed()
        })
    }

    /** The queue as a playlist of its own: asks for its name. */
    fun saveQueue(tracks: List<MusicTrack>) {
        if (tracks.isEmpty()) return
        names.show(NameAsk("Save the queue as a playlist", "Save") { name ->
            val made = server.createPlaylist(name, tracks.map { it.id })
            toast.show("Saved as " + made.name)
            keep?.groups?.madeHere(made.id)
        })
    }

    /**
     * A song's menu: Play next, Add to queue, Add to playlist…, Start radio, Go to artist
     * (the main one), Go to album (a song that has one), then the place's own ([extra]: a
     * queue row's, a playlist row's).
     */
    fun song(track: MusicTrack, extra: List<SheetEntry> = emptyList()): SheetAsk = SheetAsk(
        track.title, listOfNotNull(track.artist.takeIf { it.isNotEmpty() }, track.album?.takeIf { it.isNotEmpty() }).joinToString("  \u2022  "), art = track.art,
        note = keptNote(track),
        entries = buildList {
            add(SheetEntry("Play next") { hands.playNext(listOf(track)); toast.show("Playing next") })
            add(SheetEntry("Add to queue") { hands.playLast(listOf(track)); toast.show("Added to the queue") })
            add(SheetEntry("Add to playlist…", opens = true) { pickPlaylist { listOf(track) } })
            liking(track)?.let(::add)
            keeping(track)?.let(::add)
            add(SheetEntry("Start radio") { radio(RadioOf("track", track.id)) })
            if (track.artistId.isNotEmpty()) add(SheetEntry("Go to artist") { go.artist(track.artistId) })
            track.albumId?.takeIf { it.isNotEmpty() }?.let { id -> add(SheetEntry("Go to album") { go.album(id) }) }
            addAll(extra)
        },
    )

    /**
     * The menu of a thing made of songs. [tracks] reads them when an entry is chosen (a
     * tile has not got them). [from]: what it is; a radio can be made of an album and of
     * an artist, not of a playlist. [play]: offer Play and Shuffle too (a tile has no
     * button of its own for them; a page has).
     */
    fun songsOf(title: String, subtitle: String?, from: PlayedFrom?, play: Boolean, extra: List<SheetEntry> = emptyList(), tracks: suspend () -> List<MusicTrack>): SheetAsk = SheetAsk(
        title, subtitle,
        buildList {
            if (play) {
                add(SheetEntry("Play") { with(tracks, starts = true) { hands.play(it, 0, from) } })
                add(SheetEntry("Shuffle") { with(tracks, starts = true) { hands.shuffle(it, from) } })
            }
            add(SheetEntry("Play next") { with(tracks, { n -> if (n == 1) "Playing next" else songs(n) + " playing next" }) { hands.playNext(it) } })
            add(SheetEntry("Add to queue") { with(tracks, { n -> if (n == 1) "Added to the queue" else songs(n) + " added to the queue" }) { hands.playLast(it) } })
            add(SheetEntry("Add to playlist…", opens = true) { pickPlaylist(tracks) })
            keeping(from, title, tracks)?.let(::add)
            if (from != null && (from.kind == "album" || from.kind == "artist")) add(SheetEntry("Start radio") { radio(RadioOf(from.kind, from.id)) })
            addAll(extra)
        },
    )
}

/** The menus, for any page of the music's side. A page drawn on its own (a test, a drawing) has none, and draws no three dots. */
val LocalMenus = staticCompositionLocalOf<MusicMenus?> { null }
