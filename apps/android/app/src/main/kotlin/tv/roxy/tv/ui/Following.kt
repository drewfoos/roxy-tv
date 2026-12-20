package tv.roxy.tv.ui

import androidx.compose.runtime.Composable

/**
 * [content] with what [read] reads now, in a scope of its own: a value that changes many
 * times a second (where a song or a video is) composes this again, and not the page that
 * holds it. A page that read the place itself was composed whole at every look: the TV's
 * page of what plays ran 146 scopes a look, twice a second, on a 32-bit TV whose app frames
 * were already late (measured 2026-12-20; `MusicTickTest`).
 */
@Composable
fun <T> Following(read: () -> T, content: @Composable (T) -> Unit) = content(read())
