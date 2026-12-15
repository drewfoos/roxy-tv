package tv.roxy.tv.ui.phone.music

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import tv.roxy.tv.music.Hearts

/** The hearts pressed on this phone. A page drawn on its own (a test, a drawing) has none, and draws no heart. */
val LocalHearts = staticCompositionLocalOf<Hearts?> { null }

/**
 * The heart of a song, an album or an artist ([kind]: track, album, artist). Filled when
 * it is a favourite: what was pressed here since, else what its list was [loaded] with
 * (music/Hearts.kt). A press shows at once, wherever that thing is drawn.
 */
@Composable
fun HeartButton(kind: String, id: String, loaded: Boolean, name: String, modifier: Modifier = Modifier, size: Dp = 40.dp, glyph: Dp = size * 0.5f) {
    val hearts = LocalHearts.current ?: return
    val look = LocalMusicLook.current
    val version by hearts.version.collectAsState()
    val on = remember(version, kind, id, loaded) { hearts.isOn(kind, id, loaded) }
    Box(
        modifier = modifier.size(size).clip(CircleShape).clickable(role = Role.Button) { hearts.toggle(kind, id, loaded) }
            .semantics { contentDescription = if (on) "Take the heart from $name" else "Give $name a heart"; selected = on }.testTag("heart"),
        contentAlignment = Alignment.Center,
    ) { Icon(if (on) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder, contentDescription = null, tint = if (on) look.accent else look.soft, modifier = Modifier.size(glyph)) }
}
