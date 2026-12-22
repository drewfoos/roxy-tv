package tv.roxy.tv.ui.phone

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.AirplanemodeActive
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.PublicOff
import androidx.compose.material.icons.outlined.WifiOff
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import tv.roxy.tv.data.Link
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.ShowsColors

/*
 * The one way the phone says that a page has nothing to show because something is in the way:
 * no network, the server away, a read that failed. It was drawn anew in each place (rings
 * round the hat high on Home, a cloud in the middle of Browse, the music's own with a filled
 * button, a line and a grey button elsewhere), and most stood off the middle, because the
 * bars at the foot were not counted (Drew 2026-12-22: "the ui of the no connection isnt
 * consistent and not always centered can we make this look better and raise the standard").
 *
 *  - [Scene]: a whole page: a picture (the hat on a disc, the reason in a badge at its
 *    edge), a title, a line or two, one main button and a quiet second one, in the very
 *    middle of what is free between the page's head and the bars;
 *  - [OfflineStrip]: over a page made of what is on the phone: the same badge, words and
 *    "look again" on one card.
 *
 * Both sides use both, each in its own colours ([SceneLook]); sizes, places and words' order
 * are the same.
 */

/**
 * What covers the foot of the page in front: the bars (the tabs, the music's small player, a
 * remote's) where it has them, else the system's own strip. Said once by the phone's shell, so
 * a page that has to stand in the middle of what can be seen does so without being told.
 */
val LocalBarsInset = androidx.compose.runtime.compositionLocalOf { 0.dp }

/** What a [Scene] and an [OfflineStrip] are drawn in: the side's page, cards, words and filled button. */
@Immutable
class SceneLook(val page: Color, val card: Color, val glow: Color, val words: Color, val soft: Color, val fill: Color, val onFill: Color)

/** The shows side's. */
val showsScene: SceneLook
    @Composable @ReadOnlyComposable get() = SceneLook(page = RoxyColors.background, card = RoxyColors.surface, glow = ShowsColors.accent, words = RoxyColors.onBackground, soft = RoxyColors.muted, fill = ShowsColors.accent, onFill = ShowsColors.onAccent)

/** The picture for what is in the way. */
fun linkIcon(link: Link): ImageVector = when (link) {
    Link.Airplane -> Icons.Outlined.AirplanemodeActive
    Link.NoNetwork -> Icons.Outlined.WifiOff
    Link.NoInternet -> Icons.Outlined.PublicOff
    Link.ServerAway, Link.Online -> Icons.Outlined.CloudOff
}

/** A button of a [Scene]. */
class SceneAction(val label: String, val icon: ImageVector, val tag: String = "", val onClick: () -> Unit)

/**
 * A page that has nothing to show, and why: see the head of this file. It takes the room it
 * is given and stands in its middle; [bottomInset] is what the bars cover at its foot. Where
 * the room is less than it needs the picture stands beside the words (sideways) or is smaller
 * (large words), and the page scrolls. [looking]: the server is being looked for just now, which rings about the picture
 * show. [body]: the words under the title when they are more than a text (an error with the
 * server's reference).
 */
@Composable
fun Scene(
    icon: ImageVector, title: String?, text: String?, modifier: Modifier = Modifier, look: SceneLook = showsScene, bottomInset: Dp = LocalBarsInset.current,
    main: SceneAction? = null, second: SceneAction? = null, looking: Boolean = false, tag: String = "scene", body: (@Composable () -> Unit)? = null,
) {
    BoxWithConstraints(modifier = modifier.fillMaxSize().padding(bottom = bottomInset)) {
        val room = if (constraints.hasBoundedHeight) maxHeight else 0.dp
        val base = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = room)
        // Sideways there is no height for all of it one under the other: the picture stands beside the words then.
        if (room in 1.dp..400.dp && maxWidth >= 520.dp) Row(
            modifier = base.padding(horizontal = 32.dp, vertical = 12.dp).testTag(tag), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
        ) {
            ScenePicture(icon, look, 136.dp, looking)
            Column(modifier = Modifier.padding(start = 36.dp)) { SceneWords(title, text, look, main, second, tag, start = true, body) }
        } else Column(
            modifier = base.padding(horizontal = 32.dp, vertical = 16.dp).testTag(tag), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center,
        ) {
            ScenePicture(icon, look, if (room in 1.dp..430.dp) 92.dp else 136.dp, looking)
            Spacer(Modifier.height(22.dp))
            SceneWords(title, text, look, main, second, tag, start = false, body)
        }
    }
}

/** A [Scene]'s words and buttons: under the picture in the middle, or beside it from its [start]. */
@Composable
private fun ColumnScope.SceneWords(title: String?, text: String?, look: SceneLook, main: SceneAction?, second: SceneAction?, tag: String, start: Boolean, body: (@Composable () -> Unit)?) {
    val align = if (start) TextAlign.Start else TextAlign.Center
    val gap = if (title != null) 8.dp else 0.dp
    if (title != null) Text(title, fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.Bold, color = look.words, textAlign = align, modifier = Modifier.testTag("$tag-title"))
    // Lines of about one length: no single word left over on the last.
    if (text != null) Text(text, style = LocalTextStyle.current.copy(lineBreak = LineBreak.Heading), fontSize = 14.sp, lineHeight = 21.sp, color = look.soft, textAlign = align, modifier = Modifier.padding(top = gap).widthIn(max = 320.dp).testTag("$tag-body"))
    if (body != null) Box(Modifier.padding(top = gap).widthIn(max = 320.dp)) { body() }
    if (main != null) Row(
        modifier = Modifier.padding(top = if (start) 18.dp else 26.dp).widthIn(min = 208.dp).height(46.dp).clip(CircleShape).background(look.fill).clickable(role = Role.Button, onClick = main.onClick).padding(horizontal = 22.dp).testTag(main.tag.ifEmpty { "$tag-main" }),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        Icon(main.icon, contentDescription = null, tint = look.onFill, modifier = Modifier.size(20.dp))
        Text(main.label, fontSize = 15.sp, fontWeight = FontWeight.Bold, color = look.onFill, maxLines = 1, modifier = Modifier.padding(start = 8.dp))
    }
    if (second != null) Row(
        modifier = Modifier.padding(top = 8.dp).widthIn(min = if (start) 208.dp else 0.dp).height(44.dp).clip(CircleShape).clickable(role = Role.Button, onClick = second.onClick).padding(horizontal = 18.dp).testTag(second.tag.ifEmpty { "$tag-second" }),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center,
    ) {
        Icon(second.icon, contentDescription = null, tint = look.words.copy(alpha = 0.86f), modifier = Modifier.size(18.dp))
        Text(second.label, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = look.words.copy(alpha = 0.86f), maxLines = 1, modifier = Modifier.padding(start = 6.dp))
    }
}

/** The hat on a disc with a faint light round it, the reason in a badge at its lower right; three rings go out from it while [looking]. */
@Composable
private fun ScenePicture(icon: ImageVector, look: SceneLook, size: Dp, looking: Boolean) {
    Box(modifier = Modifier.size(size).testTag("scene-picture"), contentAlignment = Alignment.Center) {
        if (looking) Rings(look.glow, size)
        Canvas(Modifier.fillMaxSize()) {
            drawCircle(look.glow.copy(alpha = 0.07f))
            drawCircle(look.glow.copy(alpha = 0.10f), radius = this.size.minDimension * 0.43f)
            drawCircle(look.card, radius = this.size.minDimension * 0.36f)
        }
        WitchHat(size = size * 0.44f)
        // At the disc's edge, cut out of it by a ring of the page's own colour.
        Box(modifier = Modifier.align(Alignment.BottomEnd).size(size * 0.36f).clip(CircleShape).background(look.page).padding(size * 0.028f)) {
            Box(modifier = Modifier.fillMaxSize().clip(CircleShape).background(look.fill), contentAlignment = Alignment.Center) {
                Icon(icon, contentDescription = null, tint = look.onFill, modifier = Modifier.size(size * 0.17f))
            }
        }
    }
}

/** Three rings swelling out of the picture and fading, like a sonar's ping: the server is being looked for. They lie outside its room and move nothing. */
@Composable
private fun Rings(colour: Color, size: Dp) {
    val going = rememberInfiniteTransition(label = "looking")
    val phases = (0 until 3).map { i ->
        going.animateFloat(0f, 1f, infiniteRepeatable(tween(2100, easing = LinearEasing), initialStartOffset = StartOffset(i * 700)), label = "ring$i")
    }
    Canvas(Modifier.size(size).testTag("scene-looking")) {
        for (p in phases) {
            val t = p.value
            drawCircle(colour.copy(alpha = (1f - t) * 0.5f), radius = this.size.minDimension * (0.43f + 0.45f * t), style = Stroke(1.5.dp.toPx()))
        }
    }
}

/**
 * Over a page made of what is on the phone: why it is, what it shows, and "look again" at its
 * end (the arrow turns while it looks). A press anywhere on it looks again.
 */
@Composable
fun OfflineStrip(icon: ImageVector, title: String, line: String, looking: Boolean, onRetry: () -> Unit, modifier: Modifier = Modifier, look: SceneLook = showsScene, inset: Dp = PhonePad, tag: String = "offline-strip") {
    Row(
        modifier = modifier.fillMaxWidth().padding(horizontal = inset).clip(RoundedCornerShape(16.dp)).background(look.card).clickable(role = Role.Button, onClick = onRetry).padding(start = 12.dp, end = 6.dp, top = 10.dp, bottom = 10.dp).testTag(tag),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(modifier = Modifier.size(38.dp).clip(CircleShape).background(look.glow.copy(alpha = 0.16f)), contentAlignment = Alignment.Center) {
            Icon(icon, contentDescription = null, tint = look.glow, modifier = Modifier.size(20.dp))
        }
        Column(modifier = Modifier.weight(1f).padding(start = 12.dp, end = 4.dp)) {
            Text(title, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.Bold, color = look.words, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(line, fontSize = 12.5.sp, lineHeight = 17.sp, color = look.soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        val turn = if (looking) rememberInfiniteTransition(label = "looking").animateFloat(0f, 360f, infiniteRepeatable(tween(900, easing = LinearEasing)), label = "arrow").value else 0f
        Box(modifier = Modifier.size(40.dp).semantics { contentDescription = if (looking) "Looking for Roxy" else "Try again" }, contentAlignment = Alignment.Center) {
            Icon(Icons.Filled.Refresh, contentDescription = null, tint = look.words.copy(alpha = 0.86f), modifier = Modifier.size(22.dp).rotate(turn))
        }
    }
}
