package tv.roxy.tv.ui.phone.listen

import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Forward30
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tv.roxy.tv.listen.ListenNow
import tv.roxy.tv.listen.ListenPlayer
import tv.roxy.tv.listen.byOf
import tv.roxy.tv.listen.chapterIn
import tv.roxy.tv.ui.Following
import tv.roxy.tv.ui.components.LoadingCircle
import tv.roxy.tv.ui.phone.music.BAR_INSET
import tv.roxy.tv.ui.phone.music.BAR_SWIPE_AWAY
import tv.roxy.tv.ui.phone.music.BarSwipe
import tv.roxy.tv.ui.phone.music.LaunchedWhileStarted
import tv.roxy.tv.ui.phone.music.LocalMusicLook
import tv.roxy.tv.ui.phone.music.MusicBarPanel
import tv.roxy.tv.ui.phone.music.MusicShape
import tv.roxy.tv.ui.phone.music.MusicType
import tv.roxy.tv.ui.phone.music.barSwipe
import tv.roxy.tv.ui.phone.music.played

/**
 * Which of the two bars is on the screen: the one of what sounded last ([last]: the phone's
 * own memory of it, "music" or "listen"), and none while a video's player is there.
 */
fun listenBarShown(listen: ListenNow, musicActive: Boolean, last: String, videoOpen: Boolean): Boolean = listen.active && !videoOpen && (last == "listen" || !musicActive)

/** Where it is, read again [everyMs] while this is on the screen; set at once where it is moved by hand. */
@Composable
internal fun rememberListenPosition(id: String?, everyMs: Long): MutableLongState {
    val hands = LocalListen.current
    val position = remember(id) { mutableLongStateOf(hands.position()) }
    LaunchedWhileStarted(id) { while (true) { position.longValue = hands.position(); delay(everyMs) } }
    return position
}

/** Under its name: the chapter it is in, and whose it is. */
internal fun underName(now: ListenNow, ms: Long): String {
    val item = now.item ?: return ""
    val chapter = if (item.chapters.size > 1) item.chapters.getOrNull(chapterIn(item, ms))?.title.orEmpty() else ""
    return listOf(chapter, byOf(item)).filter { it.isNotEmpty() }.joinToString(" · ")
}

/**
 * The bar of a podcast or a book, over the bottom bar: the music's in its measures and its
 * ways (a press opens the player, a swipe to a side puts it away), with the buttons of
 * something spoken.
 */
@Composable
fun ListenBar(now: ListenNow, ground: Color, modifier: Modifier = Modifier, onDismiss: () -> Unit, onOpen: () -> Unit) {
    val item = now.item ?: return
    val hands = LocalListen.current
    val look = LocalMusicLook.current
    val position = rememberListenPosition(item.id, everyMs = 1000)
    // On a narrow screen, or with large text, ten back is left to the open player: hardly a word of the name had room.
    val words = (LocalConfiguration.current.screenWidthDp - 240) / LocalDensity.current.fontScale
    Box(modifier.fillMaxWidth().background(ground).padding(start = 6.dp, end = 6.dp, top = 4.dp, bottom = 6.dp)) {
        val scope = rememberCoroutineScope()
        var carried by remember { mutableFloatStateOf(0f) }
        var settling by remember { mutableStateOf<Job?>(null) }
        val away = with(LocalDensity.current) { BAR_SWIPE_AWAY.toPx() }
        val backHome = { settling = scope.launch { animate(carried, 0f) { v, _ -> carried = v } } }
        Box(
            Modifier.fillMaxWidth().height(MusicBarPanel)
                .graphicsLayer { translationX = carried; alpha = 1f - (kotlin.math.abs(carried) / (away * 2.5f)).coerceIn(0f, 0.6f) }
                .pointerInput(Unit) {
                    detectHorizontalDragGestures(
                        onDragStart = { settling?.cancel() },
                        onDragEnd = { if (barSwipe(carried, away) == BarSwipe.Away) onDismiss(); backHome() },
                        onDragCancel = { backHome() },
                    ) { change, by -> change.consume(); carried += by }
                }
                .shadow(10.dp, MusicShape.panel, clip = false).clip(MusicShape.panel)
                .background(Brush.verticalGradient(listOf(look.panelTop(0.26f, ground), look.panelFoot(0.20f, ground)))).testTag("listen-bar"),
        ) {
            Row(
                Modifier.fillMaxSize().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onOpen)
                    .semantics { contentDescription = "Now playing: ${item.title}, ${byOf(item)}. Open the player" }.testTag("listen-bar-open").padding(start = BAR_INSET, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ListenCover(item.image, byOf(item).ifEmpty { item.title }, 58.dp, shape = MusicShape.smallCover)
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(item.title, fontSize = MusicType.medium, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, color = look.text, maxLines = if (now.error == null) 2 else 1, overflow = TextOverflow.Ellipsis)
                    if (now.error != null) Text(now.error, fontSize = MusicType.small, lineHeight = 15.sp, color = look.accent, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("listen-bar-error"))
                    else Following({ underName(now, position.longValue) }) { under -> Text(under, fontSize = MusicType.small, lineHeight = 15.sp, fontWeight = FontWeight.SemiBold, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
                if (words >= 95) ListenButton(Icons.Filled.Replay10, "10 seconds back", 42.dp, "listen-bar-back", tint = look.mid) { hands.skip(-ListenPlayer.BACK_MS) }
                ListenPlayPause(now, 44.dp, "listen-bar")
                ListenButton(Icons.Filled.Forward30, "30 seconds on", 42.dp, "listen-bar-on", tint = look.mid) { hands.skip(ListenPlayer.AHEAD_MS) }
            }
            Box(Modifier.align(Alignment.BottomStart).padding(horizontal = BAR_INSET).fillMaxWidth().height(2.dp)) {
                Following({ played(position.longValue, hands.length()) }) { done -> Box(Modifier.fillMaxHeight().fillMaxWidth(done).clip(CircleShape).background(look.accent.copy(alpha = 0.8f))) }
            }
        }
    }
}

/** Play or pause: what was asked for, with a circle round it while the sound is still on its way. */
@Composable
internal fun ListenPlayPause(now: ListenNow, size: Dp, tag: String) {
    val hands = LocalListen.current
    val look = LocalMusicLook.current
    Box(contentAlignment = Alignment.Center) {
        ListenButton(if (now.pauses) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (now.pauses) "Pause" else "Play", size, "$tag-toggle", filled = true, onClick = hands.toggle)
        if (now.pauses && now.waiting || now.opening != null) LoadingCircle(size = size, stroke = 2.dp, color = look.onFill, tag = "$tag-waiting")
    }
}

@Composable
internal fun ListenButton(icon: ImageVector, says: String, size: Dp, tag: String, filled: Boolean = false, tint: Color? = null, glyph: Float = if (filled) 0.56f else 0.62f, onClick: () -> Unit) {
    val look = LocalMusicLook.current
    Box(
        Modifier.size(size).clip(CircleShape)
            .then(if (filled) Modifier.background(Brush.linearGradient(listOf(look.disc, look.fill))).border(1.dp, Color.White.copy(alpha = 0.16f), CircleShape) else Modifier)
            .clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = says }.testTag(tag),
        contentAlignment = Alignment.Center,
    ) { Icon(icon, contentDescription = null, tint = tint ?: if (filled) look.onFill else look.text, modifier = Modifier.size(size * glyph)) }
}
