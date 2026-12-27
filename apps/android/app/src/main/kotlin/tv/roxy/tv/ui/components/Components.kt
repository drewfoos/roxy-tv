package tv.roxy.tv.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.Card
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import tv.roxy.tv.isTelevision
import tv.roxy.tv.ui.phone.shimmerBrush
import tv.roxy.tv.ui.phone.WitchHat
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.alpha
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.compose.LocalPlatformContext
import tv.roxy.tv.ui.theme.RoxyColors

/**
 * tv-material clickables (Surface, Button, Card) only fire on D-pad Enter; they ignore pointer
 * taps. This adds a tap handler so the same screens work by touch on a phone. Tap gestures
 * never come from key events, so D-pad clicks are not doubled.
 */
fun Modifier.tapClick(onClick: () -> Unit): Modifier =
    pointerInput(onClick) { detectTapGestures(onTap = { onClick() }) }

val PosterWidth = 112.dp
val ThumbWidth = 176.dp

/** Image with a dark tile + title underneath; the tile stays visible when there is no image or it fails. */
/**
 * Remembers the exact URL (with its `?w=` size) each image path was last shown at, so a
 * bigger view of the same art can start from the bitmap Coil already holds in memory
 * instead of a grey box while the larger file arrives.
 */
object ImageMemo {
    private val last = LinkedHashMap<String, String>()

    fun saw(url: String) { synchronized(last) { last[url.substringBefore('?')] = url; if (last.size > 600) last.remove(last.keys.first()) } }

    /** The URL this image path was last loaded at, if any view has shown it. */
    fun lastFor(url: String?): String? = url?.let { synchronized(last) { last[it.substringBefore('?')] } }
}

/**
 * [placeholderKey]: a URL already loaded elsewhere (see [ImageMemo]); its cached bitmap
 * stands in until [url] lands.
 */
@Composable
fun RoxyImage(
    url: String?, title: String, modifier: Modifier = Modifier, placeholderTextSize: Int = 14, placeholderKey: String? = null,
    /** The same picture as it is on the phone, smaller: drawn under [url]'s until that has come, and in its place when it does not. */
    under: String? = null,
) {
    if (url != null) ImageMemo.saw(url)
    // The title only stands in when there is no picture or it failed; while one loads the
    // card is a plain tile (Netflix / Crunchyroll), so text never flashes behind art.
    var failed by remember(url) { mutableStateOf(false) }
    var loaded by remember(url) { mutableStateOf(false) }
    // The shimmer is one infinite animation per loading card: fine on a phone, a frame
    // drain on a TV's processor with thirty cards in view, so the TV shows a plain tile.
    val context = androidx.compose.ui.platform.LocalContext.current
    val onTv = remember { isTelevision(context) }
    // The grey tile is drawn only until the picture covers it: one fill per card, not two.
    Box(modifier = if (loaded) modifier else modifier.background(RoxyColors.surfaceHigh), contentAlignment = Alignment.Center) {
        // The skeleton shimmer while the picture is on its way (the same as the page skeletons).
        // (Not over a picture that is on the phone: it is read in a moment, and a shimmer says that something is being waited for.)
        if (!onTv && url != null && !failed && !loaded && under == null && !onThePhone(url)) Box(modifier = Modifier.matchParentSize().background(shimmerBrush()))
        if ((url == null || failed) && under == null) ArtFallback(title, placeholderTextSize)
        if (under != null) {
            val context = LocalPlatformContext.current
            AsyncImage(model = remember(under) { ImageRequest.Builder(context).data(under).crossfade(false).build() }, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
        }
        if (url != null) {
            val context = LocalPlatformContext.current
            val request = remember(url, placeholderKey) {
                ImageRequest.Builder(context).data(url).apply {
                    if (placeholderKey != null && placeholderKey != url) placeholderMemoryCacheKey(placeholderKey)
                    // Nothing to fade in from: it is there with its row.
                    if (onThePhone(url)) crossfade(false)
                }.build()
            }
            AsyncImage(model = request, contentDescription = title, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize(), onError = { failed = true }, onSuccess = { loaded = true })
        }
    }
}

/** Whether the picture at [url] is a file on the phone (a download's, a kept song's): it is drawn as it is, with nothing that says "loading". */
internal fun onThePhone(url: String): Boolean = url.startsWith("file:")

/**
 * Stand-in art for a title with no picture: a deep gradient tinted per title (blue to
 * violet, so a row of them isn't one flat grey), a faint hat and the name, like a
 * designed card rather than a missing one.
 */
@Composable
private fun ArtFallback(title: String, textSize: Int) {
    val hue = remember(title) { 200f + (title.lowercase().hashCode() and 0x7fffffff) % 70 }
    val brush = remember(hue) { Brush.verticalGradient(listOf(Color.hsv(hue, 0.55f, 0.30f), Color.hsv(hue, 0.45f, 0.11f))) }
    BoxWithConstraints(modifier = Modifier.fillMaxSize().background(brush), contentAlignment = Alignment.Center) {
        val hat = minOf(maxWidth * 0.3f, maxHeight * 0.28f, 64.dp)
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(horizontal = 10.dp)) {
            if (hat >= 18.dp) WitchHat(size = hat, modifier = Modifier.alpha(0.3f).padding(bottom = 8.dp))
            // A card that prints the name over its picture itself passes 0: no second copy.
            if (textSize > 0) Text(
                // File-style names (test-hevc10-ass, One.Pace.Arc) wrap at their separators, not mid-word.
                remember(title) { title.replace(Regex("""([-_.])(?=\S)"""), "\$1​") },
                color = Color.White.copy(alpha = 0.92f),
                fontSize = textSize.sp,
                lineHeight = (textSize * 1.25f).sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun ProgressBar(fraction: Float?, modifier: Modifier = Modifier) {
    if (fraction == null) return
    Box(modifier = modifier.fillMaxWidth().height(4.dp).background(Color(0x88000000))) {
        Box(modifier = Modifier.fillMaxHeight().fillMaxWidth(fraction).background(tv.roxy.tv.ui.theme.ShowsColors.accent))
    }
}

/** Convert a card width to a pixel size hint for the server's `?w=` resizing. */
@Composable
fun widthPx(width: Dp): Int {
    val density = LocalDensity.current
    return remember(width, density) { with(density) { width.roundToPx() } }
}

/** Accent-coloured primary action (Play, Connect). */
@Composable
fun PrimaryButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.tapClick { if (enabled) onClick() },
        colors = ButtonDefaults.colors(
            containerColor = RoxyColors.accent,
            contentColor = Color.White,
            focusedContainerColor = Color.White,
            focusedContentColor = RoxyColors.background,
        ),
    ) { Text(text, fontWeight = FontWeight.SemiBold) }
}

/** Dark single-line text field with a visible focus border (tv-material has no TextField). */
@Composable
fun RoxyTextField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    password: Boolean = false,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Next,
) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    Column(modifier = modifier) {
        Text(label, fontSize = 12.sp, color = RoxyColors.muted, modifier = Modifier.padding(bottom = 4.dp))
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            interactionSource = interaction,
            textStyle = TextStyle(color = RoxyColors.onBackground, fontSize = 16.sp),
            cursorBrush = SolidColor(RoxyColors.accent),
            visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType, imeAction = imeAction, autoCorrectEnabled = false),
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .background(RoxyColors.surfaceHigh)
                .border(2.dp, if (focused) RoxyColors.focusBorder else Color.Transparent, RoundedCornerShape(6.dp))
                .padding(horizontal = 14.dp, vertical = 12.dp),
        )
    }
}
