package tv.roxy.tv.ui.components

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp

/**
 * "Showing results for apothecary diaries": how the server read a search when a word of it
 * had to be read otherwise than it was typed ("apothacary diarys"). Nothing when the words
 * were taken as they stand. The colours are the page's own (the music's follow its look).
 */
@Composable
fun ReadAs(corrected: String, soft: Color, strong: Color, modifier: Modifier = Modifier, fontSize: TextUnit = 13.sp) {
    if (corrected.isEmpty()) return
    Text(
        buildAnnotatedString {
            append("Showing results for ")
            withStyle(SpanStyle(color = strong, fontWeight = FontWeight.SemiBold)) { append(corrected) }
        },
        color = soft, fontSize = fontSize, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = modifier.testTag("search-read-as").semantics { liveRegion = LiveRegionMode.Polite },
    )
}
