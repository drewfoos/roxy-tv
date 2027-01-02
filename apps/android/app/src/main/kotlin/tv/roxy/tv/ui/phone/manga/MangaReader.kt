package tv.roxy.tv.ui.phone.manga

import android.content.pm.ActivityInfo
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.FormatListBulleted
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import timber.log.Timber
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.MangaChange
import tv.roxy.tv.manga.MangaLook
import tv.roxy.tv.manga.PageFiles
import tv.roxy.tv.manga.READING_LINE
import tv.roxy.tv.manga.ReadMode
import tv.roxy.tv.manga.Zone
import tv.roxy.tv.manga.chapterAt
import tv.roxy.tv.manga.openingOf
import tv.roxy.tv.manga.pageWords
import tv.roxy.tv.ui.phone.Turning
import tv.roxy.tv.ui.phone.findActivity
import tv.roxy.tv.ui.phone.onBigScreen
import tv.roxy.tv.ui.components.LoadError
import tv.roxy.tv.ui.components.LoadingCircle
import tv.roxy.tv.ui.components.OnServerBack
import tv.roxy.tv.ui.phone.BackCircle
import tv.roxy.tv.ui.phone.rememberAway
import tv.roxy.tv.ui.phone.rememberRead
import tv.roxy.tv.ui.phone.takesTouches

/** How long the controls show when a volume is opened. */
private const val CONTROLS_AT_FIRST_MS = 2_600L

/**
 * The reader: a volume over the whole screen, page by page or as a strip (Paged.kt,
 * Strip.kt), its controls and panels over it. Another volume opens in this one's place, on
 * the same page of the app, so Back leaves the reader whichever is open. [onSeries] goes to
 * the series' page.
 */
@Composable
fun MangaReaderPage(volumeId: String, onBack: () -> Unit, onSeries: (String) -> Unit) {
    var open by rememberSaveable(volumeId) { mutableStateOf(volumeId) }
    WholeScreen()
    key(open) { OpenVolume(open, onBack, onOpen = { open = it }, onSeries) }
}

@Composable
private fun OpenVolume(volumeId: String, onBack: () -> Unit, onOpen: (String) -> Unit, onSeries: (String) -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    val reading = app.manga
    val scope = rememberCoroutineScope()
    val look by app.prefs.mangaLook.collectAsStateWithLifecycle()
    // (Read ahead near the end of the volume before it, it opens at once.)
    val volume = rememberRead(volumeId, "this volume", { reading.volumes.remove(volumeId) }, {}, on = false) { reading.places.after { app.api.manga.volume(volumeId) } }
    LaunchedEffect(volume) { if (volume.value == null) volume.again() }
    OnServerBack { if (volume.value == null) volume.again() }
    val v = volume.value
    if (v == null) {
        Box(Modifier.fillMaxSize().background(Color.Black).statusBarsPadding()) {
            val error = volume.error ?: if (rememberAway()) "" else null
            if (error != null) LoadError(error, onRetry = { volume.again() })
            else {
                var late by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) { delay(500); late = true }
                if (late) LoadingCircle(40.dp, Modifier.align(Alignment.Center), tag = "manga-opening")
            }
            BackCircle(onBack, Modifier.padding(8.dp))
        }
        return
    }
    var unsaved by remember(v) { mutableStateOf(false) }
    val keeper = remember(v) { reading.places.Keeper(volumeId, v.volume.pages, app.scope) { unsaved = it } }
    DisposableEffect(keeper) { onDispose { keeper.close() } }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) { keeper.flush() }
    OnServerBack { keeper.flush() }
    // (On the main thread whatever the page's own scope runs on: the lane keeps its books there.)
    val lane = remember(scope) { CoroutineScope(scope.coroutineContext + Dispatchers.Main.immediate) }
    val model = remember(v) {
        ReaderModel(
            v, unsent = reading.places.unsent(volumeId)?.takeIf { later(it.at, v.volume.progress?.readAt) }?.page, reading.line, lane, { reading.files.file(it) }, app.api.manga::pageUrl,
            readNext = { id ->
                try { app.api.manga.volume(id).also { reading.volumes[id] = it } } catch (e: CancellationException) { throw e } catch (e: Exception) { Timber.i("manga: the next volume could not be read ahead: %s", e.message); null }
            },
            told = keeper::reached,
        )
    }
    DisposableEffect(model) { onDispose { model.lane.close() } }
    OnServerBack { model.serverBack() }
    ReaderBody(
        model, reading.files, look, unsaved, onBack, onOpen, onSeries = { onSeries(v.series.id) },
        onChoose = { change ->
            model.choose(change)
            app.scope.launch {
                try { app.api.manga.choose(v.series.id, change) } catch (e: CancellationException) { throw e } catch (e: Exception) {
                    // (What was chosen stays as long as the volume is open: it is what the reader sees.)
                    app.saveFailures.tell("How you read \"${v.series.title}\" is not kept for next time", e)
                }
            }
        },
        onLook = { app.scope.launch { app.prefs.setMangaLook(it) } },
    )
}

/** Whether a place reached at [at] on this phone is later than the server's own word ([readAt]). */
internal fun later(at: Long, readAt: String?): Boolean =
    readAt.isNullOrEmpty() || runCatching { at > java.time.OffsetDateTime.parse(readAt).toInstant().toEpochMilli() }.getOrDefault(true)

/** While the reader is open the screen stays on and turns with the phone; afterwards it is as the app has it. */
@Composable
private fun WholeScreen() {
    val view = LocalView.current
    val activity = LocalContext.current.findActivity()
    DisposableEffect(activity, onBigScreen()) {
        view.keepScreenOn = true
        activity?.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_FULL_USER
        onDispose {
            view.keepScreenOn = false
            activity?.requestedOrientation = Turning.resting(activity.onBigScreen())
            activity?.window?.let { WindowCompat.getInsetsController(it, view).show(WindowInsetsCompat.Type.systemBars()) }
        }
    }
}

@Composable
private fun SystemBars(shown: Boolean) {
    val view = LocalView.current
    val activity = LocalContext.current.findActivity()
    LaunchedEffect(shown) {
        val bars = activity?.window?.let { WindowCompat.getInsetsController(it, view) } ?: return@LaunchedEffect
        if (shown) bars.show(WindowInsetsCompat.Type.systemBars())
        else { bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE; bars.hide(WindowInsetsCompat.Type.systemBars()) }
    }
}

@Composable
internal fun ReaderBody(
    model: ReaderModel, files: PageFiles, look: MangaLook, unsaved: Boolean, onBack: () -> Unit, onOpen: (String) -> Unit, onSeries: () -> Unit,
    onChoose: (MangaChange) -> Unit, onLook: (MangaLook) -> Unit, controlsAtFirst: Boolean = true, panelAtFirst: Panel? = null,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    var controls by rememberSaveable { mutableStateOf(controlsAtFirst) }
    var panel by rememberSaveable { mutableStateOf(panelAtFirst) }
    var touched by remember { mutableStateOf(false) }
    // The controls show as the volume opens, and go by themselves unless somebody is at them.
    LaunchedEffect(Unit) { delay(CONTROLS_AT_FIRST_MS); if (!touched) controls = false }
    SystemBars(controls || panel != null)
    val toast = tv.roxy.tv.ui.phone.music.LocalToast.current
    val back = when (look.back) { "white" -> Color.White; "grey" -> Color(0xFF26262B); else -> Color.Black }
    BoxWithConstraints(Modifier.fillMaxSize().background(back).testTag("manga-reader")) {
        val w = constraints.maxWidth.toFloat()
        val h = constraints.maxHeight.toFloat()
        remember(model, w, h) { model.windowIs(w, h, density.density); w }
        // The page a panel or the slider goes to; each way of reading has its own way there.
        var go: (Int) -> Unit = {}
        val end: @Composable () -> Unit = { EndCard(model.volume, onNext = { onOpen(it.id) }, onSeries = onSeries) }
        val middle = { touched = true; controls = !controls }
        val mode = model.mode
        if (model.pages == 0) Text("This volume has no pages Roxy can show.", color = if (look.back == "white") Color.Black else Color.White, fontSize = 15.sp, modifier = Modifier.align(Alignment.Center).padding(32.dp))
        else if (mode == ReadMode.Strip) {
            // Sideways a strip as wide as the window is a few lines high: narrower unless it is asked for.
            val width = if (w > h && look.whole) minOf(w, with(density) { 600.dp.toPx() }) else w
            val pieces by remember(model, width) { derivedStateOf { Pieces(model, width) } }
            val list = remember(model, width, h) { pieces.start(minOf(model.page, model.pages - 1), h * READING_LINE).let { (i, off) -> LazyListState(i, off) } }
            key(list) { Strip(model, files, list, pieces, w, h, seams = !model.volume.volume.strip, onZone = { middle() }, end) }
            go = { p -> scope.launch { pieces.start(p, h * READING_LINE).let { (i, off) -> list.scrollToItem(i, off) } } }
        } else {
            val all = model.all
            key(model, all) {
                val pager = rememberPagerState(if (model.atEnd) all.size else openingOf(all, model.page)) { all.size + 1 }
                fun turn(to: Int) = scope.launch { if (look.slides) pager.animateScrollToPage(to) else pager.scrollToPage(to) }
                val zone: (Zone) -> Unit = { z ->
                    val at = pager.targetPage
                    when (z) {
                        Zone.Middle -> middle()
                        Zone.On -> if (at < all.size) turn(at + 1) else model.volume.next?.let { onOpen(it.id) }
                        Zone.Back -> if (at > 0) turn(at - 1) else toast.show("This is the first page")
                    }
                    if (z != Zone.Middle) { touched = true; controls = false }
                }
                Paged(model, files, pager, w, h, look.whole, zone, end)
                go = { p -> scope.launch { pager.scrollToPage(openingOf(all, p)) } }
            }
        }
        val goNow by rememberUpdatedState(go)
        val jump: (Int) -> Unit = { p -> touched = true; goNow(p) }
        Controls(model, controls && panel == null, unsaved, onBack, jump, open = { touched = true; panel = it })
        ReaderPanel(panel == Panel.Chapters, if (model.volume.chapters.isEmpty()) model.volume.volume.name else "Chapters", { panel = null }) {
            Chapters(model.volume, model.opening.lastOrNull() ?: model.pages, onGo = { panel = null; controls = false; jump(it) }, onVolume = { panel = null; onOpen(it) })
        }
        ReaderPanel(panel == Panel.Settings, "How it is read", { panel = null }) { ReaderSettings(model, look, wideWindow = w > h, onChoose, onLook) }
    }
}

/** What is being read, at the top; where one is in it, at the foot. */
@Composable
private fun Controls(model: ReaderModel, shown: Boolean, unsaved: Boolean, onBack: () -> Unit, onGo: (Int) -> Unit, open: (Panel) -> Unit) {
    val v = model.volume
    val edges = WindowInsets.systemBars.union(WindowInsets.displayCutout)
    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(shown, Modifier.align(Alignment.TopCenter), enter = fadeIn(), exit = fadeOut()) {
            Row(
                Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.94f), Color.Black.copy(alpha = 0.82f), Color.Transparent))).takesTouches()
                    .windowInsetsPadding(edges.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)).padding(start = 6.dp, end = 16.dp, top = 6.dp, bottom = 26.dp).testTag("manga-controls"),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BackCircle(onBack)
                Column(Modifier.weight(1f).padding(start = 8.dp)) {
                    Text(v.series.title, fontSize = 16.sp, lineHeight = 21.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val chapter = model.opening.lastOrNull()?.let { chapterAt(v.chapters, it) }
                    Text(listOfNotNull(v.volume.name, chapter?.name, chapter?.title?.takeIf { it.isNotBlank() }).distinct().joinToString(" · "), fontSize = 13.sp, lineHeight = 17.sp, color = Color.White.copy(alpha = 0.76f), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        AnimatedVisibility(shown, Modifier.align(Alignment.BottomCenter), enter = fadeIn(), exit = fadeOut()) {
            Column(
                Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = 0.84f), Color.Black.copy(alpha = 0.95f)))).takesTouches()
                    .windowInsetsPadding(edges.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)).padding(start = 20.dp, end = 20.dp, top = 30.dp, bottom = 6.dp),
            ) {
                if (unsaved) Text("Your place isn't saved on the server yet. Roxy keeps trying.", fontSize = 12.sp, lineHeight = 16.sp, color = Color.White, modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = 4.dp).testTag("manga-unsaved"))
                val app = RoxyApp.get(LocalContext.current)
                if (model.pages > 1) PageSlider(model, { p -> app.api.manga.pageUrl(v.volume.id, p, v.version, 320) }, onGo)
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    ControlButton(Icons.AutoMirrored.Filled.FormatListBulleted, "Chapters", "manga-open-chapters") { open(Panel.Chapters) }
                    Text(
                        if (model.atEnd) "The end" else pageWords(model.opening.ifEmpty { listOf(model.page) }, model.pages), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1,
                        textAlign = androidx.compose.ui.text.style.TextAlign.Center, modifier = Modifier.weight(1f).testTag("manga-page-words"),
                    )
                    ControlButton(Icons.Filled.Tune, "How it is read", "manga-open-settings") { open(Panel.Settings) }
                }
            }
        }
    }
}

@Composable
private fun ControlButton(icon: ImageVector, words: String, tag: String, onClick: () -> Unit) {
    Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick).testTag(tag), contentAlignment = Alignment.Center) { Icon(icon, contentDescription = words, tint = Color.White, modifier = Modifier.size(24.dp)) }
}
