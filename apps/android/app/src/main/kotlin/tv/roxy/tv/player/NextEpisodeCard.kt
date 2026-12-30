package tv.roxy.tv.player

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.filled.Close
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import tv.roxy.tv.ui.components.tapClick
import tv.roxy.tv.ui.phone.OnBrand
import tv.roxy.tv.ui.theme.RoxyColors

/** What the next-episode card shows: the episode, its thumb, and the countdown (null when autoplay is off). */
data class NextCard(
    val title: String,          // "S01E03  A Panty Treasure in This Right Hand!"
    val thumbUrl: String?,
    val secondsLeft: Int?,      // counts down to 0; null = no countdown, wait for the user
    /** What was passed over to get here ("S1 E3 isn't on this phone": offline audit OV-11); null for nothing. */
    val note: String? = null,
    /** What the countdown began at. */
    val of: Int = 15,
)

/** What the card says over the episode's name. */
private fun words(card: NextCard): String = when (val s = card.secondsLeft) { null -> "Next episode"; 0 -> "Starting\u2026"; else -> "Next episode in $s s" }

/**
 * Netflix's end-of-episode card on the phone, bottom-right over the video: the next
 * episode's thumb and name, "Next episode in 8 s", then Play now and Watch credits. Shows
 * when the outro starts (or in the last 15 s without a marker) and stays until it fires or
 * is dismissed. It stands in the corner, and over the bar while the [controls] are there, as
 * Skip does. The television's is [TvNextEpisode]. While a place is looked for on the bar
 * it is [away].
 */
@Composable
fun NextEpisodeCard(card: NextCard, onPlayNow: () -> Unit, onDismiss: () -> Unit, compact: Boolean = false, away: Boolean = false, controls: Boolean = false) {
    val up = phoneCornerUp(compact, controls)
    // In the page's 16:9 box the card is one slim row: countdown and name, Play, dismiss.
    if (compact) {
        Box(modifier = Modifier.fillMaxSize().awayIf(away).padding(end = phoneCorner(compact), bottom = up.value), contentAlignment = Alignment.BottomEnd) {
            Row(
                modifier = Modifier.testTag("next-card").widthIn(max = 300.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xF2141418)).border(BorderStroke(1.dp, Color(0x33FFFFFF)), RoundedCornerShape(8.dp)).padding(start = 10.dp, top = 6.dp, bottom = 6.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f, fill = false)) {
                    Text(
                        when (val s = card.secondsLeft) { null -> "Next episode"; 0 -> "Starting..."; else -> "Next in $s s" },
                        color = RoxyColors.accent, fontSize = 10.sp, fontWeight = FontWeight.SemiBold,
                    )
                    Text(card.title, color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    card.note?.let { Text(it, color = RoxyColors.muted, fontSize = 10.sp, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
                Spacer(Modifier.width(8.dp))
                CardButton("Play", primary = true, height = 28.dp, fontSize = 12.sp, onClick = onPlayNow)
                Spacer(Modifier.width(6.dp))
                Icon(Icons.Filled.Close, contentDescription = "Watch credits", tint = Color.White, modifier = Modifier.size(28.dp).clip(CircleShape).tapClick(onDismiss).padding(6.dp))
            }
        }
        return
    }
    Box(modifier = Modifier.fillMaxSize().awayIf(away).padding(end = phoneCorner(compact), bottom = up.value), contentAlignment = Alignment.BottomEnd) {
        Column(
            modifier = Modifier.testTag("next-card").width(340.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xF2141418)).border(BorderStroke(1.dp, Color(0x33FFFFFF)), RoundedCornerShape(8.dp)).padding(12.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Still(card, width = 112.dp)
                Column(modifier = Modifier.padding(start = 12.dp)) {
                    Text(words(card), color = RoxyColors.accent, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    Text(card.title, color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp))
                    card.note?.let { Text(it, color = RoxyColors.muted, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 2.dp)) }
                }
            }
            Row(modifier = Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CardButton("Play now", primary = true, modifier = Modifier.weight(1f), onClick = onPlayNow)
                CardButton("Watch credits", primary = false, modifier = Modifier.weight(1f), onClick = onDismiss)
            }
        }
    }
}

@Composable
private fun Still(card: NextCard, width: Dp) = Box(modifier = Modifier.width(width).aspectRatio(16f / 9f).clip(RoundedCornerShape(4.dp)).background(RoxyColors.surfaceHigh)) {
    if (card.thumbUrl != null) AsyncImage(model = card.thumbUrl, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
}

/**
 * The next episode's card on the television, in the screen's bottom right corner, fading in
 * and out ([card] null: none, or gone). The controls make way for it (see
 * PlayerSession.showNextCard), so it is alone there and the remote is its own: Left and
 * Right go between its two buttons and stop at the ends, Up and Down do nothing, Back is
 * "Watch credits". Only the button the remote is on is lit; "Play now" fills up as the
 * countdown runs. On "Watch credits" nothing counts any more ([onHold]).
 *
 * With a list open ([sheetOpen], the panel down the right side) it stands beside the panel
 * and takes the remote when the list closes: over it, OK on the row the viewer was on ended
 * the episode. While the remote looks for a place on the bar it is [away], and its countdown
 * stands.
 */
@Composable
fun TvNextEpisode(card: NextCard?, onPlayNow: () -> Unit, onDismiss: () -> Unit, onHold: () -> Unit = {}, sheetOpen: Boolean = false, away: Boolean = false) {
    // What it said last, for while it fades out.
    val last = remember { mutableStateOf<NextCard?>(null) }
    if (card != null) last.value = card
    AnimatedVisibility(visible = card != null, enter = fadeIn(tween(250)) + slideInHorizontally(tween(250)) { it / 24 }, exit = fadeOut(tween(200)), modifier = Modifier.fillMaxSize()) {
        // (A box of its own: what fades is made as large as the screen, whatever part of it is asked for.)
        Box(Modifier.fillMaxSize()) { last.value?.let { TvNextCard(it, going = card == null, onPlayNow, onDismiss, onHold, sheetOpen, away) } }
    }
}

@Composable
private fun TvNextCard(card: NextCard, going: Boolean, onPlayNow: () -> Unit, onDismiss: () -> Unit, onHold: () -> Unit, sheetOpen: Boolean, away: Boolean) {
    val play = remember { FocusRequester() }
    val credits = remember { FocusRequester() }
    LaunchedEffect(sheetOpen, away) { if (!sheetOpen && !away) { withFrameNanos { }; runCatching { play.requestFocus() } } }
    // How much of the wait is over, moving on through every second.
    val full = remember { Animatable(if (card.secondsLeft == null) 1f else (card.of - card.secondsLeft).toFloat() / card.of) }
    LaunchedEffect(card.secondsLeft, card.of) {
        val left = card.secondsLeft
        if (left == null) full.snapTo(1f) else full.animateTo(((card.of - left + 1f) / card.of).coerceIn(0f, 1f), tween(1000, easing = LinearEasing))
    }
    Box(
        modifier = Modifier.fillMaxHeight().fillMaxWidth(if (sheetOpen) 1f - TvPanelShare else 1f).awayIf(away).padding(end = if (sheetOpen) 24.dp else TvCorner, bottom = TvCorner),
        contentAlignment = Alignment.BottomEnd,
    ) {
        Column(
            modifier = Modifier.testTag("next-card").width(400.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xF2141418)).border(BorderStroke(1.dp, Color(0x33FFFFFF)), RoundedCornerShape(8.dp))
                .onKeyEvent { ev ->
                    val down = ev.type == KeyEventType.KeyDown
                    when (ev.key) {
                        Key.DirectionLeft -> { if (down) play.requestFocus(); true }
                        Key.DirectionRight -> { if (down) credits.requestFocus(); true }
                        Key.DirectionUp, Key.DirectionDown -> true
                        else -> false
                    }
                }
                .padding(14.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Still(card, width = 150.dp)
                Column(modifier = Modifier.padding(start = 14.dp)) {
                    Text(words(card), color = RoxyColors.accent, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    Text(card.title, color = Color.White, fontSize = 16.sp, lineHeight = 20.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
                    card.note?.let { Text(it, color = RoxyColors.muted, fontSize = 13.sp, lineHeight = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp)) }
                }
            }
            Row(modifier = Modifier.padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TvCardButton("Play now", Icons.Filled.PlayArrow, onPlayNow, going, Modifier.weight(1f).focusRequester(play), full = { full.value })
                TvCardButton("Watch credits", null, onDismiss, going, Modifier.weight(1f).focusRequester(credits), onFocus = onHold)
            }
        }
    }
}

/** One of the television card's buttons: white under the remote, grey otherwise. [full]: how much of the white is there yet (the countdown). */
@Composable
private fun TvCardButton(label: String, icon: ImageVector?, onClick: () -> Unit, going: Boolean, modifier: Modifier, full: () -> Float = { 1f }, onFocus: () -> Unit = {}) {
    var focused by remember { mutableStateOf(false) }
    val press = { if (!going) onClick() }
    val ink = if (focused) Color.Black else Color.White
    Row(
        modifier = modifier.height(40.dp)
            .focusProperties { canFocus = !going }
            .onFocusChanged { if (it.isFocused && !focused) onFocus(); focused = it.isFocused }
            .focusable()
            .onOkPress { press() }
            .clip(RoundedCornerShape(20.dp))
            .drawBehind {
                if (!focused) drawRect(Color(0xFF2E2E36))
                else { drawRect(Color(0xFF9C9CA6)); drawRect(Color.White, size = Size(size.width * full(), size.height)) }
            }
            .tapClick(press),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        if (icon != null) { Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(22.dp)); Spacer(Modifier.width(4.dp)) }
        Text(label, color = ink, fontSize = 15.sp, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}

@Composable
private fun CardButton(label: String, primary: Boolean, modifier: Modifier = Modifier, height: Dp = 38.dp, fontSize: TextUnit = 14.sp, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val bg = when { focused -> Color.White; primary -> RoxyColors.accent; else -> Color(0xFF2E2E36) }
    val fg = when { focused -> Color.Black; primary -> OnBrand; else -> Color.White }
    Row(
        modifier = modifier.height(height)
            .onFocusChanged { focused = it.isFocused }
            .focusable()
            .onOkPress { onClick() }
            .clip(RoundedCornerShape(19.dp)).background(bg).tapClick(onClick).padding(horizontal = if (height < 38.dp) 10.dp else 0.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        if (primary) { Icon(Icons.Filled.PlayArrow, contentDescription = null, tint = fg, modifier = Modifier.size(if (height < 38.dp) 16.dp else 20.dp)); Spacer(Modifier.width(4.dp)) }
        Text(label, color = fg, fontSize = fontSize, fontWeight = FontWeight.Bold, maxLines = 1)
    }
}
