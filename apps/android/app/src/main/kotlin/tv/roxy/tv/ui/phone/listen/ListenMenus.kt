package tv.roxy.tv.ui.phone.listen

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Notes
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.BedtimeOff
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContentCut
import androidx.compose.material.icons.outlined.DownloadForOffline
import androidx.compose.material.icons.outlined.MoreTime
import androidx.compose.material.icons.outlined.PhonelinkErase
import androidx.compose.material.icons.outlined.PlaylistRemove
import androidx.compose.material.icons.outlined.Podcasts
import androidx.compose.material.icons.outlined.RadioButtonUnchecked
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.SkipPrevious
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.outlined.SwapVert
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tv.roxy.tv.api.ListenChange
import tv.roxy.tv.api.ListenChoices
import tv.roxy.tv.api.ListenItem
import tv.roxy.tv.api.ListenShow
import tv.roxy.tv.listen.CopyState
import tv.roxy.tv.listen.ListenNow
import tv.roxy.tv.listen.ListenPlayer
import tv.roxy.tv.listen.Sleep
import tv.roxy.tv.listen.begun
import tv.roxy.tv.listen.byOf
import tv.roxy.tv.listen.clockOf
import tv.roxy.tv.listen.heard
import tv.roxy.tv.listen.speedSaid
import tv.roxy.tv.listen.speedText
import tv.roxy.tv.ui.phone.music.LocalMusicLook
import tv.roxy.tv.ui.phone.music.MusicType
import tv.roxy.tv.ui.phone.music.SheetAsk
import tv.roxy.tv.ui.phone.music.SheetEntry

// The menus of podcasts and audiobooks, in the one sheet the app has (music/Sheet.kt).

/** What can be done with an item. [ofShow]: on its podcast's own page, which needs no way to itself. */
internal fun itemMenu(item: ListenItem, lined: Boolean, kept: CopyState?, ofShow: Boolean, hands: ListenHands): SheetAsk = SheetAsk(
    item.title, byOf(item).ifEmpty { null },
    buildList {
        add(SheetEntry("Play next", Icons.Outlined.SkipNext) { hands.addNext(item, true) })
        add(if (lined) SheetEntry("Take out of Up Next", Icons.Outlined.PlaylistRemove) { hands.removeNext(item) } else SheetEntry("Add to Up Next", Icons.AutoMirrored.Outlined.PlaylistAdd) { hands.addNext(item, false) })
        add(
            when (kept) {
                null -> SheetEntry("Keep on this phone", Icons.Outlined.DownloadForOffline) { hands.keep(item) }
                CopyState.Failed -> SheetEntry("Keep on this phone", Icons.Outlined.DownloadForOffline, detail = "Try again") { hands.keep(item) }
                CopyState.Here -> SheetEntry("Remove from this phone", Icons.Outlined.PhonelinkErase) { hands.unkeep(item) }
                else -> SheetEntry("Stop the download", Icons.Outlined.PhonelinkErase) { hands.unkeep(item) }
            },
        )
        add(if (heard(item)) SheetEntry("Mark as not played", Icons.Outlined.RadioButtonUnchecked) { hands.mark(item, false) } else SheetEntry("Mark as played", Icons.Outlined.CheckCircle) { hands.mark(item, true) })
        if (begun(item)) add(SheetEntry("Start over", Icons.Outlined.Replay) { hands.play(item.id, 0) })
        if (item.showId != null && !ofShow) add(SheetEntry("Go to the podcast", Icons.Outlined.Podcasts) { hands.openShow(item.showId) })
    },
    picture = { size -> ListenCover(item.image, byOf(item), size) },
)

/** How much of a podcast's start and end can be left out, in seconds. */
internal val LEFT_OUT = listOf(0, 10, 15, 20, 30, 45, 60, 90, 120, 180)

internal fun secondsText(s: Int): String = when {
    s == 0 -> "Nothing"
    s < 60 -> "$s seconds"
    s % 60 != 0 -> "${s / 60} min ${s % 60} s"
    else -> "${s / 60} min"
}

/** What can be set of a podcast. [show]: puts another sheet in this one's place. */
internal fun showMenu(s: ListenShow, choices: ListenChoices, oldest: Boolean, show: (SheetAsk) -> Unit, choose: (ListenChange) -> Unit, refresh: () -> Unit, website: (String) -> Unit): SheetAsk {
    val picture: @Composable (androidx.compose.ui.unit.Dp) -> Unit = { size -> ListenCover(s.image, s.title, size) }
    fun pick(title: String, all: List<Pair<String, ListenChange>>, chosen: Int, icon: ImageVector) = SheetAsk(title, s.title, all.mapIndexed { i, (label, what) -> SheetEntry(label, icon, detail = "Now".takeIf { i == chosen }) { choose(what) } }, picture = picture)
    fun leaveOut(title: String, ms: Long, what: (Long) -> ListenChange): () -> Unit = {
        val now = (ms / 1000).toInt()
        val all = (LEFT_OUT + now).distinct().sorted()
        show(pick(title, all.map { secondsText(it) to what(it * 1000L) }, all.indexOf(now), Icons.Outlined.ContentCut))
    }
    return SheetAsk(
        s.title, s.author,
        buildList {
            add(SheetEntry("Speed", Icons.Outlined.Speed, detail = if (choices.speed > 0) speedText(choices.speed) else "As usual", opens = true) {
                val all = (listOf(0f) + ListenPlayer.SPEEDS + choices.speed).distinct().sorted()
                show(pick("Speed", all.map { (if (it == 0f) "As usual" else speedText(it)) to ListenChange(speed = it) }, all.indexOf(choices.speed), Icons.Outlined.Speed))
            })
            add(SheetEntry("Skip at the start", Icons.Outlined.SkipNext, detail = secondsText((choices.skipStartMs / 1000).toInt()), opens = true, onSelect = leaveOut("Skip at the start", choices.skipStartMs) { ListenChange(skipStartMs = it) }))
            add(SheetEntry("Skip at the end", Icons.Outlined.SkipPrevious, detail = secondsText((choices.skipEndMs / 1000).toInt()), opens = true, onSelect = leaveOut("Skip at the end", choices.skipEndMs) { ListenChange(skipEndMs = it) }))
            add(SheetEntry(if (oldest) "Newest first" else "Oldest first", Icons.Outlined.SwapVert) { choose(ListenChange(oldestFirst = !oldest)) })
            add(SheetEntry("Look for new episodes", Icons.Outlined.Refresh, onSelect = refresh))
            s.link?.takeIf { it.startsWith("http://") || it.startsWith("https://") }?.let { link -> add(SheetEntry("Its website", Icons.AutoMirrored.Outlined.OpenInNew) { website(link) }) }
        },
        picture = picture,
    )
}

/**
 * How fast it is heard: a twentieth more or less, the usual ones to press, silences left
 * out or not. It stays up while it is changed.
 */
internal fun speedMenu(title: String, usual: Float, skipsSilence: Boolean, hands: ListenHands, again: (skipsSilence: Boolean) -> Unit): SheetAsk = SheetAsk(
    "Speed", "For $title",
    listOf(
        SheetEntry("Leave out silences", Icons.Outlined.ContentCut, detail = if (skipsSilence) "On" else "Off", opens = true) { hands.skipSilence(!skipsSilence); again(!skipsSilence) },
        SheetEntry("Make it my usual speed", Icons.Outlined.Speed, detail = "Now " + speedText(usual)) { hands.makeUsual() },
    ),
    top = { SpeedSteps(LocalListenNow.current.speed, hands.setSpeed) },
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SpeedSteps(speed: Float, set: (Float) -> Unit) {
    val look = LocalMusicLook.current
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StepButton(Icons.Filled.Remove, "Slower", enabled = speed > 0.5f, tag = "listen-slower") { set(speed - 0.05f) }
            Text(
                speedText(speed), fontSize = 28.sp, fontWeight = FontWeight.Bold, color = look.text, textAlign = TextAlign.Center,
                modifier = Modifier.widthIn(min = 116.dp).semantics { liveRegion = LiveRegionMode.Polite; contentDescription = speedSaid(speed) }.testTag("listen-speed-now"),
            )
            StepButton(Icons.Filled.Add, "Faster", enabled = speed < 3.5f, tag = "listen-faster") { set(speed + 0.05f) }
        }
        FlowRow(Modifier.padding(top = 12.dp, bottom = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            for (s in ListenPlayer.SPEEDS) {
                val on = s == speed
                Box(
                    Modifier.height(36.dp).widthIn(min = 52.dp).clip(CircleShape).background(if (on) look.fill else look.cardHigh).border(0.5.dp, look.line, CircleShape)
                        .clickable(role = Role.Button) { set(s) }.semantics { selected = on; contentDescription = speedSaid(s) }.padding(horizontal = 12.dp).testTag("listen-speed-" + s),
                    contentAlignment = Alignment.Center,
                ) { Text(speedText(s), fontSize = MusicType.medium, fontWeight = FontWeight.SemiBold, color = if (on) look.onFill else look.mid) }
            }
        }
    }
}

@Composable
private fun StepButton(icon: ImageVector, says: String, enabled: Boolean, tag: String, onClick: () -> Unit) {
    val look = LocalMusicLook.current
    Box(
        Modifier.size(48.dp).clip(CircleShape).background(look.cardHigh).clickable(enabled = enabled, role = Role.Button, onClick = onClick).semantics { contentDescription = says }.testTag(tag),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = null, tint = look.text, modifier = Modifier.size(24.dp).alpha(if (enabled) 1f else 0.3f)) }
}

internal val SLEEPS = listOf(5, 10, 15, 30, 45, 60)

/** What the sleep timer says of itself; [leftMs]: what it has left, where it counts. */
internal fun sleepSays(s: Sleep?, leftMs: Long?): String = when (s) {
    null -> "Sleep timer"
    is Sleep.At -> "Stops in " + clockOf((leftMs ?: 0) + 999)
    Sleep.Chapter -> "Stops at the end of this chapter"
    Sleep.End -> "Stops at the end"
}

/** When it stops by itself: after some minutes, at the end of the chapter, at its own end. */
internal fun sleepMenu(now: ListenNow, hands: ListenHands): SheetAsk {
    val s = now.sleep
    val book = now.item?.isBook == true
    return SheetAsk(
        "Sleep timer", if (s == null) "Stop playing after" else sleepSays(s, hands.sleepLeft()),
        buildList {
            if (s != null) add(SheetEntry("Turn the timer off", Icons.Outlined.BedtimeOff) { hands.setSleep(null) })
            if (s is Sleep.At) add(SheetEntry("5 minutes more", Icons.Outlined.MoreTime) { hands.setSleep(Sleep.At(s.whenMs + 5 * 60_000)) })
            for (m in SLEEPS) add(SheetEntry("$m minutes", Icons.Outlined.Bedtime) { hands.sleepIn(m) })
            if ((now.item?.chapters?.size ?: 0) > 1) add(SheetEntry("The end of this chapter", Icons.Outlined.Bedtime) { hands.setSleep(Sleep.Chapter) })
            add(SheetEntry(if (book) "The end of the book" else "The end of this episode", Icons.Outlined.Bedtime) { hands.setSleep(Sleep.End) })
        },
    )
}

/** What the player offers besides its buttons. */
internal fun playerMenu(now: ListenNow, kept: CopyState?, hands: ListenHands): SheetAsk {
    val page = now.item ?: return SheetAsk("", null, emptyList())
    val item = page.item
    return SheetAsk(
        item.title, byOf(item).ifEmpty { null },
        buildList {
            add(SheetEntry(if (item.isBook) "About the book" else "Notes and more", Icons.AutoMirrored.Outlined.Notes) { hands.openItem(item.id) })
            if (item.showId != null) add(SheetEntry("Go to the podcast", Icons.Outlined.Podcasts) { hands.openShow(item.showId) })
            add(if (kept == null || kept == CopyState.Failed) SheetEntry("Keep on this phone", Icons.Outlined.DownloadForOffline) { hands.keep(item) } else SheetEntry("Remove from this phone", Icons.Outlined.PhonelinkErase) { hands.unkeep(item) })
            add(SheetEntry("Start over", Icons.Outlined.Replay) { hands.seek(0) })
            add(SheetEntry("Mark as played", Icons.Outlined.CheckCircle) { hands.mark(item, true) })
        },
        picture = { size -> ListenCover(item.image, byOf(item), size) },
    )
}

/** A podcast added by its address: what is typed is followed and its page opened; what the server says against it stands under the field. */
internal fun addressAsk(app: tv.roxy.tv.RoxyApp, typed: String, open: (String) -> Unit) = tv.roxy.tv.ui.phone.music.NameAsk(
    "Add a podcast by its address", "Add", initial = typed, hint = "https://example.com/feed.xml", most = 2000, address = true,
    note = "Its feed, or a page that has it. A paid podcast gives you an address of your own: only this server keeps it.",
) { url ->
    val id = try {
        app.api.listen.addShow(url)
    } catch (e: kotlinx.coroutines.CancellationException) {
        throw e
    } catch (e: Exception) {
        throw IllegalStateException(tv.roxy.tv.api.errorWords(e).text)
    }
    app.listen.changed()
    open(id)
}
