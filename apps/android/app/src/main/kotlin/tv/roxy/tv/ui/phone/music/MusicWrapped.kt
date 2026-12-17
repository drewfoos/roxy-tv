package tv.roxy.tv.ui.phone.music

import androidx.compose.animation.core.animateIntAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.launch
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Wrapped
import tv.roxy.tv.api.WrappedArtist
import tv.roxy.tv.api.WrappedSong
import tv.roxy.tv.ui.components.LoadingCircle
import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Roxy Wrapped (the owner, 2026-12-16): a profile's year in music as a story, a slide at a
 * time, as the streaming services show theirs at the year's end. The year is the server's
 * to work out (GET /v1/music/wrapped, counted in this phone's time zone); here it is told.
 * A press at a slide's left goes back, anywhere else on, and a swipe as well; the bars at
 * the top say where in the story it is.
 */

/** The slides of a story, in the order they are told. */
enum class WrappedSlide { Intro, TopArtist, TopArtists, TopSong, TopSongs, Albums, Genres, When, Found, Days, Missing, Summary }

/** The slides a year has: one with nothing in it has the opening alone, and a slide with nothing to tell is left out. */
fun wrappedSlides(w: Wrapped): List<WrappedSlide> {
    if (w.listens == 0) return listOf(WrappedSlide.Intro)
    return buildList {
        add(WrappedSlide.Intro)
        if (w.topArtists.isNotEmpty()) add(WrappedSlide.TopArtist)
        if (w.topArtists.size > 1) add(WrappedSlide.TopArtists)
        if (w.topSongs.isNotEmpty()) add(WrappedSlide.TopSong)
        if (w.topSongs.size > 1) add(WrappedSlide.TopSongs)
        if (w.topAlbums.isNotEmpty()) add(WrappedSlide.Albums)
        if (w.topGenres.isNotEmpty()) add(WrappedSlide.Genres)
        add(WrappedSlide.When)
        if (w.newArtists > 0) add(WrappedSlide.Found)
        if (w.biggestDay != null) add(WrappedSlide.Days)
        if (w.notInLibrary > 0 && w.missing.isNotEmpty()) add(WrappedSlide.Missing)
        add(WrappedSlide.Summary)
    }
}

private val MONTHS = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")

/** The index of the largest of [counts] (the first of equals), or -1 when all are 0. */
fun peakOf(counts: List<Int>): Int {
    val max = counts.maxOrNull() ?: return -1
    return if (max <= 0) -1 else counts.indexOf(max)
}

/** An hour of the day as said: "5 pm", "midnight", "noon". */
fun hourName(h: Int): String = when (h) {
    0 -> "midnight"
    12 -> "noon"
    in 1..11 -> "$h am"
    else -> "${h - 12} pm"
}

/** The part of the day with the most listens: "in the morning" (5-11), "in the afternoon" (12-16), "in the evening" (17-21), "at night" (22-4). */
fun partOfDay(hours: List<Int>): String? {
    if (hours.size != 24 || hours.sum() == 0) return null
    val parts = listOf(
        "in the morning" to (5..11), "in the afternoon" to (12..16), "in the evening" to (17..21), "at night" to (listOf(22, 23) + (0..4)),
    ).map { (name, range) -> name to range.sumOf { hours[it] } }
    return parts.maxBy { it.second }.first
}

/** A date of the year as said: "December 15". */
fun dayName(date: String): String = runCatching {
    LocalDate.parse(date).format(DateTimeFormatter.ofPattern("MMMM d", Locale.ENGLISH))
}.getOrDefault(date)

private fun n(x: Int): String = NumberFormat.getIntegerInstance().format(x)

/** The slides' colours: a bold pair each, white words on all of them. */
private val PALETTE = listOf(
    Color(0xFF4A1D96) to Color(0xFFE0457B), Color(0xFF0B4F6C) to Color(0xFF01BAEF), Color(0xFF7A1F1F) to Color(0xFFF26B38),
    Color(0xFF14532D) to Color(0xFF22C55E), Color(0xFF1E3A8A) to Color(0xFF8B5CF6), Color(0xFF831843) to Color(0xFFF59E0B),
)

@Composable
fun MusicWrappedPage(bottomInset: Dp, onBack: () -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    // In January's part of the season the story is of the year just ended (the server's own choice would be the new year's few days).
    var year by rememberSaveable { mutableStateOf(WrappedSeason.startYear(java.time.LocalDate.now())) }
    val tz = remember { java.time.ZoneId.systemDefault().id }
    val vm: ReadViewModel<Wrapped> = viewModel(key = "music-wrapped-" + (year ?: 0)) { ReadViewModel("your year in music") { app.api.music.wrapped(year, tz) } }
    LaunchedEffect(vm) { vm.load() }
    val state by vm.state.collectAsStateWithLifecycle()
    val hands = LocalPlayer.current
    val toast = LocalToast.current
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    // The songs under the slides: a player of the story's own; the music that played waits for it.
    val sound = remember { tv.roxy.tv.music.ExoStorySound(context, app.api.http) { app.api.baseUrl } }
    val playing = LocalNowPlaying.current.playing
    val prefs = remember { context.getSharedPreferences("roxy-wrapped", android.content.Context.MODE_PRIVATE) }
    var muted by remember { mutableStateOf(prefs.getBoolean("muted", false)) }
    androidx.compose.runtime.DisposableEffect(Unit) {
        val was = playing
        if (was) hands.toggle()
        onDispose {
            sound.release()
            if (was) hands.toggle()
        }
    }
    MusicWrappedBody(
        state, bottomInset, onBack, onRetry = { vm.load() }, onYear = { year = it },
        muted = muted,
        onMute = { on -> muted = on; prefs.edit().putBoolean("muted", on).apply(); sound.mute(on) },
        onSong = { sound.play(it) },
        onSaveImage = { bmp, y -> toast.show(if (saveWrappedImage(context, bmp, y)) "Saved to Pictures" else "The picture could not be saved") },
        onShareImage = { bmp, y -> if (!shareWrappedImage(context, bmp, y)) toast.show("The picture could not be shared") },
        onPlay = { ids ->
            scope.launch {
                // The songs as they are now, in the story's order; one gone from the library is left out.
                val found = runCatching { app.api.music.tracksByIds(ids) }.getOrDefault(emptyList()).associateBy { it.id }
                val songs = ids.mapNotNull { found[it] }
                if (songs.isEmpty()) toast.show("None of them is in the library") else hands.press(songs, 0, -1, null)
            }
        },
    )
}

@Composable
internal fun MusicWrappedBody(
    state: Read<Wrapped>, bottomInset: Dp, onBack: () -> Unit, onRetry: () -> Unit = {}, onYear: (Int) -> Unit = {}, onPlay: (List<String>) -> Unit = {},
    muted: Boolean = false, onMute: (Boolean) -> Unit = {}, onSong: (String?) -> Unit = {},
    onSaveImage: (android.graphics.Bitmap, Int) -> Unit = { _, _ -> }, onShareImage: (android.graphics.Bitmap, Int) -> Unit = { _, _ -> },
) {
    Box(modifier = Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(PALETTE[0].first, Color.Black))).testTag("wrapped")) {
        when (state) {
            Read.Loading -> Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { LoadingCircle(size = 36.dp, color = Color.White) }
            is Read.Failed -> Column(modifier = Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Text(state.message, color = Color.White, fontSize = 16.sp, textAlign = TextAlign.Center)
                Text("Try again", color = Color.White, fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 16.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.2f)).clickable(onClick = onRetry).padding(horizontal = 18.dp, vertical = 10.dp))
            }
            is Read.Ready -> Story(state.value, bottomInset, onYear, onPlay, muted, onSong, onSaveImage, onShareImage)
        }
        if (state is Read.Ready && state.value.topSongs.any { it.id != null }) Icon(
            if (muted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
            contentDescription = null, tint = Color.White,
            modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(top = 14.dp, end = 56.dp).size(44.dp).clip(CircleShape).clickable { onMute(!muted) }
                .semantics { contentDescription = if (muted) "Play the songs" else "Silence the songs" }.padding(10.dp).testTag("wrapped-mute"),
        )
        Icon(
            Icons.Filled.Close, contentDescription = null, tint = Color.White,
            modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(top = 14.dp, end = 8.dp).size(44.dp).clip(CircleShape).clickable(onClick = onBack)
                .semantics { contentDescription = "Close" }.padding(10.dp).testTag("wrapped-close"),
        )
    }
}

@Composable
private fun Story(
    w: Wrapped, bottomInset: Dp, onYear: (Int) -> Unit, onPlay: (List<String>) -> Unit, muted: Boolean, onSong: (String?) -> Unit,
    onSaveImage: (android.graphics.Bitmap, Int) -> Unit, onShareImage: (android.graphics.Bitmap, Int) -> Unit,
) {
    val slides = remember(w) { wrappedSlides(w) }
    val pager = rememberPagerState { slides.size }
    val scope = rememberCoroutineScope()
    val songs = remember(w) {
        tv.roxy.tv.music.storySoundtrack(slides.map { it.name }, w.topSongs.mapNotNull { it.id }, w.topArtists.firstOrNull()?.song, w.newArtistsTop.firstOrNull()?.song)
    }
    LaunchedEffect(pager.currentPage, muted) { onSong(if (muted) null else songs.getOrNull(pager.currentPage)) }
    Box(modifier = Modifier.fillMaxSize()) {
        HorizontalPager(pager, modifier = Modifier.fillMaxSize().testTag("wrapped-pager"), key = { slides[it].name }) { page ->
            val (top, bottom) = PALETTE[page % PALETTE.size]
            Box(
                modifier = Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(top, bottom)))
                    // A press at the left goes back, anywhere else on: the buttons of a slide take their own presses.
                    .pointerInput(page) {
                        detectTapGestures { at ->
                            val to = if (at.x < size.width / 3f) page - 1 else page + 1
                            if (to in slides.indices) scope.launch { pager.animateScrollToPage(to) }
                        }
                    }
                    .statusBarsPadding().padding(top = 64.dp, bottom = bottomInset + 24.dp, start = 24.dp, end = 24.dp)
                    .testTag("wrapped-slide-" + slides[page].name.lowercase()),
            ) {
                Slide(slides[page], w, active = pager.currentPage == page, onYear, onPlay, onSaveImage, onShareImage)
            }
        }
        // Where in the story: a bar a slide, the ones told filled.
        Row(modifier = Modifier.fillMaxWidth().statusBarsPadding().padding(start = 12.dp, end = 60.dp, top = 8.dp).testTag("wrapped-progress"), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            for (i in slides.indices) {
                Box(modifier = Modifier.weight(1f).height(3.dp).clip(CircleShape).background(Color.White.copy(alpha = if (i <= pager.currentPage) 0.95f else 0.3f)))
            }
        }
    }
}

/** A number that counts up to [target] when its slide comes, as the services' stories do. */
@Composable
private fun CountUp(target: Int, active: Boolean, size: Int, modifier: Modifier = Modifier) {
    val shown by animateIntAsState(if (active) target else 0, animationSpec = tween(if (active) 900 else 0), label = "count")
    Text(n(shown), fontSize = size.sp, lineHeight = (size * 1.05).sp, fontWeight = FontWeight.Black, color = Color.White, modifier = modifier)
}

@Composable
private fun Kicker(text: String) = Text(text.uppercase(), fontSize = 13.sp, letterSpacing = 1.5.sp, fontWeight = FontWeight.Bold, color = Color.White.copy(alpha = 0.8f))

@Composable
private fun Big(text: String, size: Int = 34) = Text(text, fontSize = size.sp, lineHeight = (size * 1.12).sp, fontWeight = FontWeight.Black, color = Color.White, maxLines = 3, overflow = TextOverflow.Ellipsis)

@Composable
private fun Line(text: String, alpha: Float = 0.85f) = Text(text, fontSize = 16.sp, lineHeight = 22.sp, color = Color.White.copy(alpha = alpha))

@Composable
private fun Slide(
    slide: WrappedSlide, w: Wrapped, active: Boolean, onYear: (Int) -> Unit, onPlay: (List<String>) -> Unit,
    onSaveImage: (android.graphics.Bitmap, Int) -> Unit = { _, _ -> }, onShareImage: (android.graphics.Bitmap, Int) -> Unit = { _, _ -> },
) {
    Column(modifier = Modifier.fillMaxSize(), verticalArrangement = Arrangement.Center) {
        when (slide) {
            WrappedSlide.Intro -> {
                Kicker("Roxy Wrapped")
                Big("Your ${w.year} in music", 40)
                Spacer(Modifier.height(28.dp))
                if (w.listens == 0) Line("Nothing was played in ${w.year}.")
                else {
                    CountUp(w.minutes, active, 64, Modifier.testTag("wrapped-minutes"))
                    Line("minutes of music")
                    Spacer(Modifier.height(16.dp))
                    Line("${n(w.listens)} songs played on ${n(w.days)} days, by ${n(w.artists)} artists.")
                }
                if (w.years.any { it != w.year }) {
                    Spacer(Modifier.height(28.dp))
                    Row(modifier = Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        for (y in if (w.year in w.years) w.years else listOf(w.year) + w.years) {
                            Text(
                                y.toString(), fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = if (y == w.year) Color.Black else Color.White,
                                modifier = Modifier.clip(CircleShape).background(if (y == w.year) Color.White else Color.White.copy(alpha = 0.2f))
                                    .clickable { if (y != w.year) onYear(y) }.padding(horizontal = 16.dp, vertical = 8.dp).testTag("wrapped-year-$y"),
                            )
                        }
                    }
                }
                if (w.listens > 0) {
                    Spacer(Modifier.height(36.dp))
                    Line("Tap to go on", alpha = 0.6f)
                }
            }
            WrappedSlide.TopArtist -> {
                val a = w.topArtists.first()
                Kicker("Your top artist")
                Spacer(Modifier.height(20.dp))
                Box(modifier = Modifier.align(Alignment.CenterHorizontally)) { Cover(a.art, a.name, 200.dp, shape = CircleShape) }
                Spacer(Modifier.height(20.dp))
                Big(a.name, 38)
                Line("${n(a.plays)} plays, ${n(a.minutes)} minutes.")
            }
            WrappedSlide.TopArtists -> {
                Kicker("Your top artists")
                Spacer(Modifier.height(16.dp))
                w.topArtists.take(5).forEachIndexed { i, a -> RankRow(i + 1, a.name, "${n(a.plays)} plays", a.art, round = true) }
            }
            WrappedSlide.TopSong -> {
                val s = w.topSongs.first()
                Kicker("Your top song")
                Spacer(Modifier.height(20.dp))
                Box(modifier = Modifier.align(Alignment.CenterHorizontally)) { Cover(s.art, s.title, 220.dp) }
                Spacer(Modifier.height(20.dp))
                Big(s.title, 32)
                Line(s.artist)
                Line("Played ${n(s.plays)} times.")
            }
            WrappedSlide.TopSongs -> {
                Kicker("Your top songs")
                Spacer(Modifier.height(12.dp))
                w.topSongs.take(8).forEachIndexed { i, s -> RankRow(i + 1, s.title, s.artist, s.art, small = true) }
                val ids = w.topSongs.mapNotNull { it.id }
                if (ids.isNotEmpty()) {
                    Spacer(Modifier.height(12.dp))
                    Text(
                        "Play them", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Color.Black,
                        modifier = Modifier.clip(CircleShape).background(Color.White).clickable { onPlay(ids) }.padding(horizontal = 22.dp, vertical = 11.dp).testTag("wrapped-play"),
                    )
                }
            }
            WrappedSlide.Albums -> {
                Kicker("Albums you played most")
                Spacer(Modifier.height(16.dp))
                w.topAlbums.forEachIndexed { i, a -> RankRow(i + 1, a.title, a.artist, a.art) }
            }
            WrappedSlide.Genres -> {
                Kicker("Your sound")
                Big(w.topGenres.first().name, 40)
                Spacer(Modifier.height(20.dp))
                val most = w.topGenres.first().plays.coerceAtLeast(1)
                for (g in w.topGenres) {
                    Text(g.name, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = Color.White, modifier = Modifier.padding(top = 8.dp))
                    Box(modifier = Modifier.padding(top = 4.dp).fillMaxWidth(g.plays.toFloat() / most).height(10.dp).clip(CircleShape).background(Color.White.copy(alpha = 0.85f)))
                }
            }
            WrappedSlide.When -> {
                Kicker("When you listened")
                val month = peakOf(w.months)
                if (month >= 0) Big("${MONTHS[month]} was your month", 32)
                Spacer(Modifier.height(16.dp))
                Bars(w.months, listOf("J", "F", "M", "A", "M", "J", "J", "A", "S", "O", "N", "D"), month)
                Spacer(Modifier.height(20.dp))
                val hour = peakOf(w.hours)
                partOfDay(w.hours)?.let { Line("Mostly $it" + (if (hour >= 0) ", most of all around ${hourName(hour)}." else ".")) }
                val day = peakOf(w.weekdays)
                if (day >= 0) Line(listOf("Mondays", "Tuesdays", "Wednesdays", "Thursdays", "Fridays", "Saturdays", "Sundays")[day] + " had the most music.")
            }
            WrappedSlide.Found -> {
                Kicker("New to you")
                Row(verticalAlignment = Alignment.Bottom) {
                    CountUp(w.newArtists, active, 56)
                    Text(" artists", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.padding(bottom = 10.dp))
                }
                Line("heard for the first time this year. The ones you came back to most:")
                Spacer(Modifier.height(12.dp))
                w.newArtistsTop.forEachIndexed { i, a -> RankRow(i + 1, a.name, "${n(a.plays)} plays", a.art, round = true, small = true) }
            }
            WrappedSlide.Days -> {
                val d = w.biggestDay!!
                Kicker("Your biggest day")
                Big(dayName(d.date), 38)
                Line("${n(d.listens)} songs in one day.")
                w.streak?.takeIf { it.days > 1 }?.let { s ->
                    Spacer(Modifier.height(24.dp))
                    Kicker("Longest streak")
                    Big("${n(s.days)} days in a row", 30)
                    Line("${dayName(s.from)} to ${dayName(s.to)}.")
                }
                w.first?.let { f ->
                    Spacer(Modifier.height(24.dp))
                    Kicker("Your first song of ${w.year}")
                    Line("${f.title} · ${f.artist}", alpha = 0.95f)
                }
            }
            WrappedSlide.Missing -> {
                Kicker("Not in your library")
                Row(verticalAlignment = Alignment.Bottom) {
                    CountUp(w.notInLibrary, active, 52)
                    Text(" plays", fontSize = 24.sp, fontWeight = FontWeight.Bold, color = Color.White, modifier = Modifier.padding(bottom = 10.dp))
                }
                Line("of songs you played elsewhere and do not have yet:")
                Spacer(Modifier.height(12.dp))
                w.missing.take(5).forEachIndexed { i, s -> RankRow(i + 1, s.title, s.artist, null, small = true) }
            }
            WrappedSlide.Summary -> ShareableSummary(w, onSaveImage, onShareImage)
        }
    }
}

/** A place in a list of the story: its number, a picture, a name and a line under it. */
@Composable
private fun RankRow(rank: Int, title: String, sub: String, art: String?, round: Boolean = false, small: Boolean = false) {
    val cover = if (small) 42.dp else 54.dp
    Row(modifier = Modifier.fillMaxWidth().padding(vertical = if (small) 4.dp else 6.dp).testTag("wrapped-rank"), verticalAlignment = Alignment.CenterVertically) {
        Text("$rank", fontSize = if (small) 18.sp else 22.sp, fontWeight = FontWeight.Black, color = Color.White, modifier = Modifier.width(34.dp))
        if (art != null || !small) Cover(art, title, cover, shape = if (round) CircleShape else MusicShape.cover)
        Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
            Text(title, fontSize = if (small) 15.sp else 17.sp, fontWeight = FontWeight.Bold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (sub.isNotEmpty()) Text(sub, fontSize = 13.sp, color = Color.White.copy(alpha = 0.75f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Bars for a count each, the [marked] one full white. */
@Composable
private fun Bars(counts: List<Int>, labels: List<String>, marked: Int) {
    val most = (counts.maxOrNull() ?: 0).coerceAtLeast(1)
    Row(modifier = Modifier.fillMaxWidth().height(140.dp), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.Bottom) {
        counts.forEachIndexed { i, c ->
            Column(modifier = Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                // The bar stands in what the label leaves, so every label is on one line however tall its bar.
                Box(modifier = Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.BottomCenter) {
                    Box(modifier = Modifier.fillMaxWidth().fillMaxHeight((c.toFloat() / most).coerceIn(0.02f, 1f)).clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp)).background(Color.White.copy(alpha = if (i == marked) 1f else 0.45f)))
                }
                Text(labels.getOrElse(i) { "" }, fontSize = 11.sp, color = Color.White.copy(alpha = 0.8f), modifier = Modifier.padding(top = 4.dp))
            }
        }
    }
}

/**
 * The summary as a picture to keep or share: the card drawn into a bitmap on the phone (in
 * the slide's own colours), holding pixels and nothing else: no address of the server.
 */
@Composable
private fun ShareableSummary(w: Wrapped, onSaveImage: (android.graphics.Bitmap, Int) -> Unit, onShareImage: (android.graphics.Bitmap, Int) -> Unit) {
    val layer = androidx.compose.ui.graphics.rememberGraphicsLayer()
    val scope = rememberCoroutineScope()
    val (top, bottom) = PALETTE[0]
    Box(
        // The picture is recorded inside the rounding: on the screen the card is round-cornered, the picture whole.
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
            .drawWithContent {
                layer.record { this@drawWithContent.drawContent() }
                drawLayer(layer)
            }
            .background(Brush.verticalGradient(listOf(top, bottom))).padding(12.dp).testTag("wrapped-card-picture"),
    ) { Summary(w) }
    fun picture(then: (android.graphics.Bitmap) -> Unit) = scope.launch {
        // A software copy: what the screen drew may be a bitmap a file cannot be written from.
        val bmp = layer.toImageBitmap().asAndroidBitmap().copy(android.graphics.Bitmap.Config.ARGB_8888, false)
        then(bmp)
    }
    Row(modifier = Modifier.padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(
            "Save image", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.Black,
            modifier = Modifier.clip(CircleShape).background(Color.White).clickable { picture { onSaveImage(it, w.year) } }.padding(horizontal = 20.dp, vertical = 10.dp).testTag("wrapped-save"),
        )
        Text(
            "Share", fontSize = 15.sp, fontWeight = FontWeight.Bold, color = Color.White,
            modifier = Modifier.clip(CircleShape).background(Color.White.copy(alpha = 0.2f)).clickable { picture { onShareImage(it, w.year) } }.padding(horizontal = 20.dp, vertical = 10.dp).testTag("wrapped-share"),
        )
    }
}

/** Keeps the picture in the phone's Pictures/Roxy (no leave needed from Android 10). */
internal fun saveWrappedImage(context: android.content.Context, bmp: android.graphics.Bitmap, year: Int): Boolean = runCatching {
    if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.Q) return shareWrappedImage(context, bmp, year)
    val values = android.content.ContentValues().apply {
        put(android.provider.MediaStore.Images.Media.DISPLAY_NAME, "roxy-wrapped-$year.png")
        put(android.provider.MediaStore.Images.Media.MIME_TYPE, "image/png")
        put(android.provider.MediaStore.Images.Media.RELATIVE_PATH, android.os.Environment.DIRECTORY_PICTURES + "/Roxy")
    }
    val uri = context.contentResolver.insert(android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return false
    context.contentResolver.openOutputStream(uri)?.use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) } ?: return false
    true
}.getOrDefault(false)

/** Hands the picture to another app through Android's share sheet: a file of the app's own cache, read through its FileProvider. */
internal fun shareWrappedImage(context: android.content.Context, bmp: android.graphics.Bitmap, year: Int): Boolean = runCatching {
    val dir = java.io.File(context.cacheDir, "shared").apply { mkdirs() }
    val file = java.io.File(dir, "roxy-wrapped-$year.png")
    file.outputStream().use { bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
    val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".files", file)
    val send = android.content.Intent(android.content.Intent.ACTION_SEND).setType("image/png")
        .putExtra(android.content.Intent.EXTRA_STREAM, uri).addFlags(android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(android.content.Intent.createChooser(send, "Roxy Wrapped $year").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    true
}.getOrDefault(false)

/** The last slide: the year on one card, to be kept as a picture. */
@Composable
private fun Summary(w: Wrapped) {
    Column(modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Color.Black.copy(alpha = 0.35f)).padding(20.dp).testTag("wrapped-summary")) {
        Kicker("Roxy Wrapped ${w.year}")
        Spacer(Modifier.height(12.dp))
        w.topArtists.firstOrNull()?.let { a ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Cover(a.art, a.name, 72.dp, shape = CircleShape)
                Column(modifier = Modifier.padding(start = 14.dp)) {
                    Line("Top artist", alpha = 0.7f)
                    Text(a.name, fontSize = 22.sp, fontWeight = FontWeight.Black, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        Row {
            SummaryList("Top artists", w.topArtists.take(5).map(WrappedArtist::name), Modifier.weight(1f))
            SummaryList("Top songs", w.topSongs.take(5).map(WrappedSong::title), Modifier.weight(1f).padding(start = 12.dp))
        }
        Spacer(Modifier.height(16.dp))
        Row {
            Column(modifier = Modifier.weight(1f)) {
                Line("Minutes", alpha = 0.7f)
                Text(n(w.minutes), fontSize = 26.sp, fontWeight = FontWeight.Black, color = Color.White)
            }
            w.topGenres.firstOrNull()?.let { g ->
                Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
                    Line("Top genre", alpha = 0.7f)
                    Text(g.name, fontSize = 22.sp, fontWeight = FontWeight.Black, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

@Composable
private fun SummaryList(title: String, names: List<String>, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Line(title, alpha = 0.7f)
        names.forEachIndexed { i, name ->
            Text("${i + 1}  $name", fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
        }
    }
}
