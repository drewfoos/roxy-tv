package tv.roxy.tv.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.foundation.layout.width
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.flow.Flow
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import tv.roxy.tv.data.tvOfflineWords
import tv.roxy.tv.ui.tv.PageMessage
import kotlinx.coroutines.flow.drop
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.isTelevision
import tv.roxy.tv.ui.phone.OfflinePage
import tv.roxy.tv.ui.phone.Scene
import tv.roxy.tv.ui.phone.SceneAction
import tv.roxy.tv.ui.phone.SceneLook
import tv.roxy.tv.ui.phone.showsScene
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.tv.TvButton
import tv.roxy.tv.ui.tv.TvDims

/**
 * The TV's notice that the server is away (restart, Wi-Fi drop): a quiet dark pill at the
 * top, the way the streaming apps say it, not a red alarm; green "Back online" for a
 * moment when the server answers. Not focusable, so the D-pad never lands on it. Hidden
 * before anyone is signed in.
 */
@Composable
fun ServerBanner(tv: Boolean, modifier: Modifier = Modifier) {
    val app = RoxyApp.get(LocalContext.current)
    val online by app.server.online.collectAsStateWithLifecycle()
    val hasNetwork by app.server.hasNetwork.collectAsStateWithLifecycle()
    val playing by app.server.playerActive.collectAsStateWithLifecycle()
    val session by app.prefs.session.collectAsStateWithLifecycle()
    var back by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { app.server.backOnline.drop(1).collect { back = true; delay(2500); back = false } }
    val signedIn = session.isLoggedIn && !session.setupInProgress
    val show = signedIn && !playing && (!online || back)
    // On the TV the pill stands in the top right corner: centred, it sat over the list pages'
    // own centred title (MUSIC, MY LISTS) for as long as the TV was offline (OA-8).
    Box(modifier = modifier.fillMaxWidth().then(if (tv) Modifier.padding(top = 18.dp, end = 28.dp) else Modifier.statusBarsPadding().padding(top = 6.dp)), contentAlignment = if (tv) Alignment.TopEnd else Alignment.TopCenter) {
        AnimatedVisibility(show, enter = fadeIn(), exit = fadeOut()) {
            Row(
                modifier = Modifier.background(if (online) Color(0xF01E8E3E) else Color(0xF026262B), RoundedCornerShape(50)).padding(horizontal = if (tv) 18.dp else 14.dp, vertical = if (tv) 8.dp else 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(if (online) Icons.Filled.Check else Icons.Outlined.CloudOff, contentDescription = null, tint = Color.White, modifier = Modifier.size(if (tv) 18.dp else 14.dp))
                Text(
                    if (online) "Back online" else tvOfflineWords(hasNetwork).pill,
                    color = Color.White, fontSize = if (tv) 14.sp else 13.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
    }
}

/**
 * A TV page that cannot load because the server is away: the crossed-out cloud, what is
 * wrong and what to check, and Try again (which also looks for the server at once). The
 * page's caller reloads it when the server is back (OnServerBack). [takeFocus] puts the
 * remote on the button: for a whole page, not for one under tabs the remote is already on.
 */
@Composable
fun TvOfflinePage(onRetry: () -> Unit, modifier: Modifier = Modifier, takeFocus: Boolean = true, button: Modifier = Modifier) {
    val app = RoxyApp.get(LocalContext.current)
    val hasNetwork by app.server.hasNetwork.collectAsStateWithLifecycle()
    val words = tvOfflineWords(hasNetwork)
    var checking by remember { mutableStateOf(0) }
    LaunchedEffect(checking) { if (checking > 0) { delay(2500); checking = 0 } }
    val focus = remember { FocusRequester() }
    Column(modifier = modifier.fillMaxSize().padding(bottom = 40.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Icon(Icons.Outlined.CloudOff, contentDescription = null, tint = RoxyColors.muted, modifier = Modifier.size(64.dp))
        Text(words.title, color = RoxyColors.onBackground, fontSize = 26.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 18.dp))
        Text(words.body, color = RoxyColors.muted, fontSize = 15.sp, lineHeight = 22.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 8.dp, bottom = 26.dp).widthIn(max = 460.dp))
        TvButton(if (checking > 0) "Checking…" else "Try again", onClick = { checking++; app.server.checkSoon(); onRetry() }, modifier = button.focusRequester(focus).testTag("page-retry"))
    }
    if (takeFocus) TakeFocusUnlessThePageHasIt(focus, "offline page: take focus")
}

/**
 * A TV page's "could not load" under its own heading or tabs: the offline page while the
 * server is away; otherwise [TvErrorPanel]. The page retries once by itself (OnServerBack);
 * when that fails too, with the server there, the button is the only way to ask again
 * short of leaving the page. Either takes the remote's focus when nothing on the page has
 * it, and gives it back to the page after a retry that worked (see [TvErrorPanel]).
 */
@Composable
fun TvPageError(message: String, onRetry: () -> Unit, modifier: Modifier = Modifier, returnFocus: FocusRequester? = null, start: androidx.compose.ui.unit.Dp = TvDims.ContentStart) {
    val online by RoxyApp.get(LocalContext.current).server.online.collectAsStateWithLifecycle()
    // Either takes the focus when it comes, unless something on the page has it (the tab row above it).
    if (!online) TvOfflinePage(onRetry, modifier = modifier, takeFocus = true)
    else TvErrorPanel(message, onRetry = onRetry, modifier = modifier, returnFocus = returnFocus, start = start)
}

/**
 * Takes the focus with [focus] once the page has settled, unless something else on the
 * rail page has it ([tv.roxy.tv.ui.tv.LocalPageFocused]: a tab row the error sits under,
 * a list beside it). Read after the frame in which the error came: the element that had
 * the focus (and went with the page's content) has let it go by then.
 */
@Composable
private fun TakeFocusUnlessThePageHasIt(focus: FocusRequester, what: String) {
    val pageFocused = tv.roxy.tv.ui.tv.LocalPageFocused.current
    LaunchedEffect(Unit) {
        androidx.compose.runtime.withFrameNanos { }
        if (pageFocused?.value == true) return@LaunchedEffect
        retryEachFrame(what, budgetMs = 1_000) { runCatching { focus.requestFocus() }.getOrDefault(false) }
    }
}

/**
 * The TV's one error panel (error audit TV-4, -6, -7, -10, -11, -12; Drew's rule 8: the
 * remote can always act on an error). The words (with the server's reference small under
 * them, see [ErrorLines]) and a button ("Try again", or what the failure asks for: "Sign
 * in", "New code"):
 * - it takes the remote's focus when it comes, unless [takeFocus] is false (something else
 *   on the page has it: a tab row the error sits under, where Down reaches the button);
 * - when it goes with the focus on it (a retry that worked), the focus goes back to the
 *   page: [returnFocus] when given, else the rail page's own entry (the element it had
 *   last), so the arrows never go dead under a page that has filled in.
 * [extra] is a second button beside the first (Log out under "Who's watching?").
 */
@Composable
fun TvErrorPanel(
    message: String,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    button: String = "Try again",
    takeFocus: Boolean = true,
    returnFocus: FocusRequester? = null,
    start: androidx.compose.ui.unit.Dp = TvDims.ContentStart,
    extra: (@Composable () -> Unit)? = null,
) {
    val focus = remember { FocusRequester() }
    val entry = tv.roxy.tv.ui.tv.LocalPageEntry.current
    // Whether the focus was on the panel as it went: on its button, or Try again was pressed
    // with it (the button lets the focus go as it leaves, before the panel's own end is heard).
    val held = remember { booleanArrayOf(false, false) }
    val latestReturn by rememberUpdatedState(returnFocus)
    Column(modifier = modifier.testTag("error-panel")) {
        ErrorLines(message, color = RoxyColors.error, fontSize = 16.sp, modifier = Modifier.fillMaxWidth().padding(start = start, end = TvDims.ContentStart, top = 24.dp, bottom = 24.dp))
        Row(modifier = Modifier.padding(start = start), verticalAlignment = Alignment.CenterVertically) {
            TvButton(button, onClick = { held[1] = true; onRetry() }, modifier = Modifier.focusRequester(focus).onFocusChanged { held[0] = it.isFocused }.testTag("page-retry"))
            if (extra != null) { Box(Modifier.width(16.dp)); extra() }
        }
    }
    if (takeFocus) TakeFocusUnlessThePageHasIt(focus, "error panel: take focus")
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose {
            if (!held[0] && !held[1]) return@onDispose
            // The page that comes in its place is composed after this: the focus is handed to it then.
            val r = latestReturn
            if (r != null) focusSoon { runCatching { r.requestFocus() }.getOrDefault(false) }
            else entry?.reenter?.invoke()
        }
    }
}

/** [attempt] on the main thread each frame for up to a second, until it says it is done (a page still composing). */
private fun focusSoon(attempt: () -> Boolean) {
    val main = android.os.Handler(android.os.Looper.getMainLooper())
    val until = android.os.SystemClock.uptimeMillis() + 1_000
    fun next() { main.postDelayed({ if (!attempt() && android.os.SystemClock.uptimeMillis() < until) next() }, 16) }
    next()
}

/**
 * An error's words, with the server's reference (the last line of an [ErrorWords] as one
 * text, "Reference 6004615f") small and quiet under them: the owner finds the cause in the
 * server's log by it (decision D3).
 */
@Composable
fun ErrorLines(text: String, color: Color, fontSize: androidx.compose.ui.unit.TextUnit, modifier: Modifier = Modifier, textAlign: TextAlign? = null, lineHeight: androidx.compose.ui.unit.TextUnit = androidx.compose.ui.unit.TextUnit.Unspecified) {
    val w = remember(text) { tv.roxy.tv.api.ErrorWords.of(text) }
    Column(modifier = modifier, horizontalAlignment = if (textAlign == TextAlign.Center) Alignment.CenterHorizontally else Alignment.Start) {
        Text(w.text, color = color, fontSize = fontSize, textAlign = textAlign, lineHeight = lineHeight)
        w.ref?.let { Text("${tv.roxy.tv.api.ErrorWords.REFERENCE} $it", color = RoxyColors.muted, fontSize = fontSize * 0.75f, textAlign = textAlign, modifier = Modifier.padding(top = 4.dp).testTag("error-ref")) }
    }
}

/**
 * Runs [block] each time the server answers again after being away: a screen that failed
 * to load puts this beside its error so it fills in by itself once Roxy is back.
 *
 * A page under another one (a title page under the player, a tab left for Downloads) is
 * not drawn, so it cannot hear the return when it happens. It remembers the last return it
 * saw instead, and catches up when it is shown again: before, it came back still saying
 * "Can't reach your server" under a strip that had already gone.
 */
@Composable
fun OnServerBack(block: () -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    val latest by rememberUpdatedState(block)
    var seen by rememberSaveable { mutableIntStateOf(app.server.reloads.value) }
    LaunchedEffect(Unit) { onReturns(app.server.reloads, seen = { seen }, mark = { seen = it }) { latest() } }
}

/**
 * [block] for each change of [returns] (ServerStatus.backOnline, a count) from the count
 * last [seen]: the returns that happen while collecting, and the one that happened while
 * nobody was (the count moved on from [seen]).
 */
internal suspend fun onReturns(returns: Flow<Int>, seen: () -> Int, mark: (Int) -> Unit, block: () -> Unit) {
    returns.collect { n -> if (n != seen()) { mark(n); block() } }
}

/**
 * A page that could not load: what went wrong (see friendlyError) and a Retry, instead of
 * a blank page or a dead-end line. Reloads by itself when the server comes back. On the TV
 * the Retry button takes focus, so the remote can reach it at once.
 */
@Composable
fun LoadError(message: String, onRetry: () -> Unit, modifier: Modifier = Modifier, /** What the phone's page is drawn in (null: the shows' colours). */ look: SceneLook? = null, /** Another way on from the phone's page, under Retry. */ second: SceneAction? = null) {
    val context = LocalContext.current
    val tv = remember { isTelevision(context) }
    val online by RoxyApp.get(context).server.online.collectAsStateWithLifecycle()
    OnServerBack(onRetry)
    if (tv && !online) {
        TvOfflinePage(onRetry = onRetry, modifier = modifier)
    } else if (tv) {
        val focus = remember { FocusRequester() }
        Column(modifier = modifier.fillMaxWidth().padding(start = TvDims.ContentStart, end = TvDims.ContentStart, top = 120.dp)) {
            ErrorLines(message, color = RoxyColors.onBackground, fontSize = 18.sp)
            Box(Modifier.padding(top = 20.dp)) { TvButton("Retry", onClick = onRetry, modifier = Modifier.focusRequester(focus)) }
        }
        LaunchedEffect(Unit) { runCatching { focus.requestFocus() } }
    } else if (!online) {
        // The server is away, whatever this call's own error said: the offline page.
        OfflinePage(onRetry = onRetry, modifier = modifier)
    } else {
        // The server is there and the read failed: the same page as the offline one's, with what went wrong.
        val colours = look ?: showsScene
        Scene(
            Icons.Outlined.ErrorOutline, title = null, text = null, modifier = modifier, look = colours, tag = "load-error",
            main = SceneAction("Retry", Icons.Filled.Refresh, onClick = onRetry), second = second,
        ) { ErrorLines(message, color = colours.words, fontSize = 15.sp, lineHeight = 22.sp, textAlign = TextAlign.Center) }
    }
}
