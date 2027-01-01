package tv.roxy.tv.ui.phone

import android.net.Uri
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import tv.roxy.tv.api.ArtistsQuery
import tv.roxy.tv.api.MusicArtist
import tv.roxy.tv.api.ImportMatch
import tv.roxy.tv.api.ImportAlias
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.ImportSummary
import tv.roxy.tv.data.friendlyError
import tv.roxy.tv.ui.components.LoadingCircle
import tv.roxy.tv.music.NotAHistory
import tv.roxy.tv.music.takeoutEntriesOf
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.ShowsColors
import java.io.IOException
import java.io.InterruptedIOException
import java.text.NumberFormat

/**
 * The profile's listening history brought in from a Google Takeout of YouTube Music (the
 * web's Account → Listening History: pages/account/ImportHistory.tsx). On the phone the
 * Takeout's zip can be picked as it came: the history file is found inside it. The file is
 * read and sent a piece at a time (music/Takeout.kt), then matched to the library by the
 * server, which says what it came to.
 */
@Composable
fun PhoneListeningHistory(onBack: () -> Unit) {
    val context = LocalContext.current
    val app = RoxyApp.get(context)
    val scope = rememberCoroutineScope()
    var summary by remember { mutableStateOf<ImportSummary?>(null) }
    var working by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var said by remember { mutableStateOf<String?>(null) }
    var sentSoFar by remember { mutableStateOf(0) }

    var aliases by remember { mutableStateOf<List<ImportAlias>>(emptyList()) }
    var matches by remember { mutableStateOf<List<ImportMatch>>(emptyList()) }
    var artists by remember { mutableStateOf<List<MusicArtist>?>(null) }
    suspend fun readNames() {
        runCatching { app.api.music.importAliases() }.onSuccess { aliases = it }
        runCatching { app.api.music.importMatches() }.onSuccess { matches = it }
    }

    LaunchedEffect(Unit) {
        runCatching { app.api.music.importState() }.onSuccess { summary = it }.onFailure { error = friendlyError(it) }
        readNames()
    }

    fun naming(run: suspend () -> ImportSummary, done: (ImportSummary) -> String?) = scope.launch {
        error = null
        said = null
        working = "Matching them to your library…"
        try {
            val r = run()
            summary = r
            said = done(r)
            readNames()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            error = friendlyError(e)
        } finally {
            working = null
        }
    }

    // A large history can be matched for longer than one answer is waited for: the server
    // keeps what it settled, so asking again goes on from there.
    suspend fun match(video: Boolean? = null): ImportSummary {
        var tries = 0
        while (true) {
            try {
                return app.api.music.importMatch(video)
            } catch (e: InterruptedIOException) {
                if (++tries >= MATCH_TRIES) throw e
            }
        }
    }

    fun importFrom(uri: Uri) = scope.launch {
        error = null
        said = null
        working = "Reading the file…"
        try {
            var sent = 0
            var read = 0
            sentSoFar = 0
            withContext(Dispatchers.IO) {
                val input = context.contentResolver.openInputStream(uri) ?: throw NotAHistory("The file could not be opened.")
                input.use {
                    val entries = takeoutEntriesOf(it)
                    while (true) {
                        val piece = try {
                            entries.next()
                        } catch (e: IOException) {
                            throw NotAHistory("The file could not be read: ${e.message ?: "it may be damaged"}.")
                        }
                        if (piece.isEmpty()) break
                        read += app.api.music.importTakeout(piece).read
                        sent += piece.size
                        withContext(Dispatchers.Main) {
                            sentSoFar = sent
                            working = "Sent ${count(sent)} entries…"
                        }
                    }
                }
            }
            if (sent == 0) throw NotAHistory("The history in this file is empty.")
            if (read == 0) throw NotAHistory("Nothing in this file was something played. Pick watch-history from Takeout/YouTube and YouTube Music/history (not search-history).")
            working = "Matching them to your library…"
            val r = match()
            summary = r
            said = if (r.added > 0) "${count(r.added)} listens added." else "No new listens: everything in this file was here already."
            readNames()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            error = friendlyError(e) + stoppedAfter(sentSoFar)
            runCatching { app.api.music.importState() }.onSuccess { summary = it }
        } finally {
            working = null
        }
    }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) importFrom(uri) }

    ListeningHistoryBody(
        summary = summary, working = working, error = error, said = said, onBack = onBack,
        onPick = { pick.launch(arrayOf("*/*")) },
        aliases = aliases, matches = matches, artists = artists,
        onNaming = {
            if (artists == null) scope.launch {
                runCatching { app.api.music.allArtists(ArtistsQuery(sort = "name")) }.onSuccess { artists = it }.onFailure { error = friendlyError(it) }
            }
        },
        onName = { name, id ->
            val artist = artists?.firstOrNull { it.id == id }?.name ?: "that artist"
            naming({ app.api.music.setImportAlias(name, id) }) { "\"$name\" is $artist now: ${count(it.added)} listens added." }
        },
        onForgetName = { name -> naming({ app.api.music.setImportAlias(name, "") }) { null } },
        onFinish = {
            scope.launch {
                error = null
                said = null
                working = "Matching them to your library…"
                try {
                    val r = match()
                    summary = r
                    said = "${count(r.added)} listens added."
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = friendlyError(e)
                } finally {
                    working = null
                }
            }
        },
        onVideo = { on ->
            scope.launch {
                error = null
                said = null
                working = if (on) "Counting songs played on YouTube…" else "Saving…"
                try {
                    val r = match(on)
                    summary = r
                    if (r.added > 0) said = "${count(r.added)} listens added."
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = friendlyError(e)
                } finally {
                    working = null
                }
            }
        },
        onTakeBack = {
            scope.launch {
                error = null
                said = null
                working = "Removing…"
                try {
                    val gone = app.api.music.importForget()
                    summary = app.api.music.importState()
                    said = "The import was taken back: ${count(gone.listens)} listens removed."
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    error = friendlyError(e)
                } finally {
                    working = null
                }
            }
        },
    )
}

/** What a stopped import adds to its error: how far it came, and how to finish it. */
internal fun stoppedAfter(sent: Int): String =
    if (sent == 0) "" else " ${count(sent)} entries were sent before it stopped: pick the file again to send the rest. Nothing is counted twice."

/** How often a match that ran past the wait for its answer is asked again. */
private const val MATCH_TRIES = 5

private fun count(n: Int): String = NumberFormat.getIntegerInstance().format(n)

/** The page as drawn: [summary] null is not read yet; [working] says what is under way (nothing can be pressed meanwhile). */
@Composable
fun ListeningHistoryBody(
    summary: ImportSummary?,
    working: String?,
    error: String?,
    said: String?,
    onBack: () -> Unit,
    onPick: () -> Unit,
    onVideo: (Boolean) -> Unit,
    onTakeBack: () -> Unit,
    onFinish: () -> Unit = {},
    aliases: List<ImportAlias> = emptyList(),
    matches: List<ImportMatch> = emptyList(),
    artists: List<MusicArtist>? = null,
    onNaming: () -> Unit = {},
    onName: (name: String, artistId: String) -> Unit = { _, _ -> },
    onForgetName: (String) -> Unit = {},
) {
    val busy = working != null
    var naming by remember { mutableStateOf<String?>(null) }
    Column(modifier = Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = besideColumn()).navigationBarsPadding().padding(bottom = 24.dp)) {
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            BackCircle(onBack)
            Text("Listening history", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground, modifier = Modifier.weight(1f).padding(start = 12.dp))
        }
        Text(
            "Bring in what you played on YouTube Music. Songs that are in your library get their plays here, and the ones that are not keep theirs until you add them.",
            fontSize = 13.sp, lineHeight = 18.sp, color = RoxyColors.muted, modifier = Modifier.padding(horizontal = PhonePad),
        )
        error?.let { Note(it, RoxyColors.error, Modifier.testTag("import-error")) }
        said?.let { Note(it, ShowsColors.accent, Modifier.testTag("import-said")) }

        SectionTitle("From Google Takeout", modifier = Modifier.padding(top = 12.dp))
        for ((i, step) in STEPS.withIndex()) {
            Row(modifier = Modifier.padding(horizontal = PhonePad, vertical = 3.dp)) {
                Text("${i + 1}.", fontSize = 14.sp, lineHeight = 20.sp, color = RoxyColors.muted, modifier = Modifier.width(22.dp))
                Text(step, fontSize = 14.sp, lineHeight = 20.sp, color = RoxyColors.onBackground)
            }
        }
        Box(modifier = Modifier.padding(horizontal = PhonePad, vertical = 12.dp)) {
            Text(
                "Choose the Takeout file",
                fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = if (busy) Color.White else ShowsColors.onAccent,
                modifier = Modifier.clip(RoundedCornerShape(100.dp)).background(if (busy) RoxyColors.muted else ShowsColors.accent)
                    .clickable(enabled = !busy, onClick = onPick).padding(horizontal = 20.dp, vertical = 11.dp).testTag("import-pick"),
            )
        }
        if (working != null) {
            Row(modifier = Modifier.padding(horizontal = PhonePad, vertical = 4.dp).testTag("import-working"), verticalAlignment = Alignment.CenterVertically) {
                LoadingCircle(size = 18.dp)
                Spacer(Modifier.width(10.dp))
                Text("$working Keep this page open until it is done.", fontSize = 14.sp, color = RoxyColors.onBackground)
            }
        }

        if (summary == null) return@Column
        if (summary.pending && !busy) {
            Column(modifier = Modifier.padding(horizontal = PhonePad, vertical = 8.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(ShowsColors.accent.copy(alpha = 0.16f)).padding(12.dp).testTag("import-pending")) {
                Text(
                    "The last import stopped before it was counted. Pick the file again to send the rest (nothing is counted twice), or count what was sent.",
                    fontSize = 14.sp, lineHeight = 19.sp, color = RoxyColors.onBackground,
                )
                Text(
                    "Count what was sent", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = ShowsColors.accent,
                    modifier = Modifier.padding(top = 8.dp).clickable(onClick = onFinish).padding(vertical = 4.dp).testTag("import-finish"),
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth().clickable(enabled = !busy) { onVideo(!summary.video) }.padding(start = PhonePad, end = 12.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text("Count songs played on YouTube too", fontSize = 16.sp, color = RoxyColors.onBackground)
                Text("Music videos of songs in your library, played on youtube.com rather than in YouTube Music.", fontSize = 13.sp, color = RoxyColors.muted)
            }
            Switch(
                checked = summary.video, onCheckedChange = { onVideo(it) }, enabled = !busy, modifier = Modifier.testTag("import-video"),
                colors = SwitchDefaults.colors(checkedThumbColor = ShowsColors.mark, checkedTrackColor = ShowsColors.accent, uncheckedThumbColor = RoxyColors.muted, uncheckedTrackColor = ChipGrey),
            )
        }
        if (summary.entries == 0) return@Column

        SectionTitle("What it came to", modifier = Modifier.padding(top = 12.dp))
        Fact("Listens counted", summary.listens)
        Fact("Too short to count", summary.short)
        Fact("Plays of songs you don't have", summary.missing)
        if (!summary.video && summary.other > 0) Fact("Played on YouTube, not counted", summary.other)

        if (summary.misses.isNotEmpty()) {
            SectionTitle("Played most, not in your library", modifier = Modifier.padding(top = 12.dp))
            for (m in summary.misses) {
                Row(modifier = Modifier.fillMaxWidth().padding(horizontal = PhonePad, vertical = 8.dp).testTag("import-miss"), verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(m.title, fontSize = 15.sp, color = RoxyColors.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        if (m.artist.isNotEmpty()) Text(m.artist, fontSize = 13.sp, color = RoxyColors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(if (m.plays == 1) "1 play" else "${count(m.plays)} plays", fontSize = 13.sp, color = RoxyColors.muted, modifier = Modifier.padding(start = 12.dp))
                }
                if (m.artist.isNotEmpty() && naming != m.artist) {
                    Text(
                        "${m.artist} is in my library", fontSize = 13.sp, color = ShowsColors.accent,
                        modifier = Modifier.padding(horizontal = PhonePad).clickable(enabled = !busy) { naming = m.artist; onNaming() }.padding(vertical = 4.dp).testTag("import-same"),
                    )
                }
                if (naming == m.artist) {
                    NamePicker(m.artist, artists, onPick = { id -> naming = null; onName(m.artist, id) }, onCancel = { naming = null })
                }
            }
        }

        if (aliases.isNotEmpty()) {
            SectionTitle("Names you matched", modifier = Modifier.padding(top = 12.dp))
            for (a in aliases) {
                Row(modifier = Modifier.fillMaxWidth().padding(horizontal = PhonePad, vertical = 8.dp).testTag("import-alias"), verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("${a.name} is ${a.artist}", fontSize = 15.sp, color = RoxyColors.onBackground)
                        if (a.gone) Text("No artist of that name now: say it again above", fontSize = 13.sp, color = RoxyColors.error)
                    }
                    Text(
                        "Undo", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = ShowsColors.accent,
                        modifier = Modifier.clickable(enabled = !busy) { onForgetName(a.name) }.padding(8.dp).testTag("import-undo-name"),
                    )
                }
            }
            Text("Undo stops matching the name and takes back the listens it brought.", fontSize = 13.sp, lineHeight = 18.sp, color = RoxyColors.muted, modifier = Modifier.padding(horizontal = PhonePad))
        }

        if (matches.isNotEmpty()) {
            SectionTitle("Matched under another name", modifier = Modifier.padding(top = 12.dp))
            Text("What your history played under another title or artist, and the song in your library it counts for.", fontSize = 13.sp, lineHeight = 18.sp, color = RoxyColors.muted, modifier = Modifier.padding(horizontal = PhonePad))
            for (m in matches.take(50)) {
                Row(modifier = Modifier.fillMaxWidth().padding(horizontal = PhonePad, vertical = 8.dp).testTag("import-match"), verticalAlignment = Alignment.CenterVertically) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text("${m.title} · ${m.artist}", fontSize = 14.sp, color = RoxyColors.muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("→ ${m.track.title} · ${m.track.artist}", fontSize = 14.sp, color = RoxyColors.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    Text(if (m.plays == 1) "1 play" else "${count(m.plays)} plays", fontSize = 13.sp, color = RoxyColors.muted, modifier = Modifier.padding(start = 12.dp))
                }
            }
        }

        SectionTitle("Take it back", modifier = Modifier.padding(top = 12.dp))
        Text("Removes every listen the import counted and everything it read. Listens from Roxy's own players stay.", fontSize = 13.sp, lineHeight = 18.sp, color = RoxyColors.muted, modifier = Modifier.padding(horizontal = PhonePad))
        TakeBackButton(listens = summary.listens, enabled = !busy, onTakeBack = onTakeBack)
    }
}

private val STEPS = listOf(
    "At takeout.google.com, choose only \"YouTube and YouTube Music\".",
    "Under its data, keep \"history\". Either format works: HTML (Takeout's own choice) or JSON.",
    "When the export is ready, pick its zip here as it came, or watch-history.html (or .json) from inside it.",
)

/** Pressed once it asks; pressed again (not in the same breath) it takes the import back. */
@Composable
private fun TakeBackButton(listens: Int, enabled: Boolean, onTakeBack: () -> Unit) {
    var askedAt by remember { mutableLongStateOf(0L) }
    val asked = askedAt != 0L
    Box(modifier = Modifier.padding(horizontal = PhonePad, vertical = 12.dp)) {
        Text(
            if (asked) "Tap again to remove ${count(listens)} listens" else "Take back the import",
            fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = if (asked) Color.White else RoxyColors.onBackground,
            modifier = Modifier.clip(RoundedCornerShape(100.dp)).background(if (asked) RoxyColors.error else ChipGrey)
                .clickable(enabled = enabled) {
                    val now = SystemClock.uptimeMillis()
                    when {
                        !asked -> askedAt = now
                        now - askedAt >= SECOND_PRESS_MS -> { askedAt = 0L; onTakeBack() }
                    }
                }
                .padding(horizontal = 20.dp, vertical = 11.dp).testTag("import-take-back"),
        )
    }
}

/** A press this soon after the one that asked is the same press (a double tap), not the answer. */
private const val SECOND_PRESS_MS = 600L

@Composable
private fun Fact(label: String, value: Int) {
    Row(modifier = Modifier.fillMaxWidth().padding(horizontal = PhonePad, vertical = 9.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, fontSize = 15.sp, color = RoxyColors.muted)
        Text(count(value), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = RoxyColors.onBackground)
    }
}

@Composable
private fun Note(text: String, colour: Color, modifier: Modifier = Modifier) {
    Text(
        text, fontSize = 14.sp, lineHeight = 19.sp, color = RoxyColors.onBackground,
        modifier = modifier.padding(horizontal = PhonePad, vertical = 8.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp))
            .background(colour.copy(alpha = 0.16f)).padding(12.dp),
    )
}

/** Asks which artist of the library [name] is: typed to narrow the library's artists, one picked. */
@Composable
private fun NamePicker(name: String, artists: List<MusicArtist>?, onPick: (String) -> Unit, onCancel: () -> Unit) {
    var query by remember { mutableStateOf("") }
    Column(modifier = Modifier.padding(horizontal = PhonePad, vertical = 6.dp).fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(ShowsColors.cardHigh).padding(12.dp).testTag("import-picker")) {
        Text("Which artist in your library is $name?", fontSize = 14.sp, color = RoxyColors.onBackground)
        Box(modifier = Modifier.padding(top = 8.dp).fillMaxWidth().clip(RoundedCornerShape(6.dp)).background(ChipGrey).padding(horizontal = 10.dp, vertical = 9.dp)) {
            if (query.isEmpty()) Text("Type a name", fontSize = 14.sp, color = RoxyColors.muted)
            BasicTextField(
                query, { query = it }, singleLine = true, textStyle = TextStyle(color = RoxyColors.onBackground, fontSize = 14.sp),
                cursorBrush = SolidColor(ShowsColors.accent), modifier = Modifier.fillMaxWidth().testTag("import-picker-field"),
            )
        }
        if (artists == null) {
            Box(modifier = Modifier.padding(top = 10.dp)) { LoadingCircle(size = 18.dp) }
        } else {
            val shown = pickable(artists, query)
            for (a in shown) {
                Text(
                    a.name, fontSize = 15.sp, color = RoxyColors.onBackground, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.fillMaxWidth().clickable { onPick(a.id) }.padding(vertical = 9.dp).testTag("import-pick-artist"),
                )
            }
            if (shown.isEmpty()) Text("No artist in your library is called that.", fontSize = 13.sp, color = RoxyColors.muted, modifier = Modifier.padding(top = 8.dp))
        }
        Text("Cancel", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = RoxyColors.muted, modifier = Modifier.padding(top = 6.dp).clickable(onClick = onCancel).padding(vertical = 6.dp))
    }
}

/** The artists a picker offers for what was typed: those whose name holds it, the first eight. */
internal fun pickable(artists: List<MusicArtist>, query: String): List<MusicArtist> {
    val q = query.trim()
    if (q.isEmpty()) return emptyList()
    return artists.filter { it.name.contains(q, ignoreCase = true) }.sortedBy { !it.name.startsWith(q, ignoreCase = true) }.take(8)
}
