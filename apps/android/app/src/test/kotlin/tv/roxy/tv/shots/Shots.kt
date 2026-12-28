package tv.roxy.tv.shots

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.Item
import tv.roxy.tv.api.UserData
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onParent
import androidx.compose.ui.test.requestFocus
import tv.roxy.tv.player.NextCard
import tv.roxy.tv.player.TvNextEpisode
import tv.roxy.tv.player.PlayerActions
import tv.roxy.tv.player.PlayerControls
import tv.roxy.tv.player.PlayerPosition
import tv.roxy.tv.player.PlayerUiState
import tv.roxy.tv.player.Sheet
import tv.roxy.tv.ui.phone.ContinueRow
import tv.roxy.tv.ui.tv.ContinueCard
import tv.roxy.tv.ui.tv.TvDims
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import java.io.File

/**
 * Screens drawn without a device, to look at a layout change: ROXY_SHOTS=1 ./gradlew
 * testDebugUnitTest --tests '*Shots*' writes PNGs to app/build/shots. Skipped otherwise.
 * Images do not load here (no server): cards show their placeholders.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class Shots {
    @get:Rule val compose = createComposeRule()

    @Before fun only() = assumeTrue("set ROXY_SHOTS=1 to draw screens", System.getenv("ROXY_SHOTS") == "1")

    private fun shot(name: String) {
        val dir = File(System.getProperty("user.dir"), "build/shots").apply { mkdirs() }
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        File(dir, "$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private val app get() = ApplicationProvider.getApplicationContext<RoxyApp>()

    // A series page while it loads: the season row and Play as placeholders, then as known.
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun phoneSeriesLoadingRows() {
        compose.setContent {
            androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth().background(Color.Black).padding(top = 40.dp, bottom = 20.dp)) {
                tv.roxy.tv.ui.phone.SeasonRow(null, onOpen = {}) { tv.roxy.tv.ui.phone.BoneLine(width = 112.dp, height = 14.dp) }
                Box(Modifier.padding(16.dp)) { tv.roxy.tv.ui.phone.PlayButton(null, modifier = Modifier.fillMaxWidth(), height = 44.dp, pill = true, container = tv.roxy.tv.ui.theme.RoxyColors.accent, content = tv.roxy.tv.ui.phone.OnBrand, onClick = {}) }
                tv.roxy.tv.ui.phone.SeasonRow("Season 1", onOpen = {}) { androidx.compose.material3.Text("Download all", color = Color.White) }
                Box(Modifier.padding(16.dp)) { tv.roxy.tv.ui.phone.PlayButton("Start watching S01E01", modifier = Modifier.fillMaxWidth(), height = 44.dp, pill = true, container = tv.roxy.tv.ui.theme.RoxyColors.accent, content = tv.roxy.tv.ui.phone.OnBrand, onClick = {}) }
            }
        }
        shot("phone-series-loading-rows")
    }

    // A title page's lines under the logo: the facts, the rating on its own line with how
    // many ratings it comes from, the genres; then the TV's one line.
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun titleRatingLines() {
        val item = tv.roxy.tv.api.Item(id = "x", type = "series", title = "Overgeared", communityRating = 7.6, ratingCount = 4037, officialRating = "TV-14", genres = listOf("Action", "Adventure", "Fantasy"))
        compose.setContent {
            androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth().background(Color.Black).padding(vertical = 24.dp), horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                tv.roxy.tv.ui.phone.FactsLine(age = "14+", audio = "Dub | Sub", facts = listOf("2026", "1 Season"))
                tv.roxy.tv.ui.phone.RatingLine(item.communityRating, item.ratingCount)
                androidx.compose.material3.Text("Action, Adventure, Fantasy", fontSize = 13.sp, color = Color.White.copy(alpha = 0.72f), modifier = Modifier.padding(top = 8.dp))
                Box(Modifier.padding(top = 40.dp)) { tv.roxy.tv.ui.tv.FactsLine(item, item, rating = true) }
            }
        }
        shot("title-rating-lines")
    }

    // The Comments row of a phone's episode page, open: circles for the writers, a folded
    // long comment, covered spoilers, and the replies of the first comment unfolded.
    @Test @Config(qualifiers = "w412dp-h1600dp-xxhdpi")
    fun phoneComments() {
        fun c(id: Long, text: String, user: String, likes: Int = 0, replies: Int = 0, spoiler: Boolean = false, rating: Int? = null, review: Boolean = false, at: String = "2019-01-25T08:30:00Z", parts: List<tv.roxy.tv.api.CommentPart>? = null) =
            tv.roxy.tv.api.Comment(id = id, parts = parts ?: listOf(tv.roxy.tv.api.CommentPart(text)), spoiler = spoiler, review = review, likes = likes, replies = replies, createdAt = at, user = user, rating = rating)
        val page = tv.roxy.tv.api.CommentsPage(
            enabled = true, source = "trakt", url = "https://trakt.tv/shows/the-show/seasons/1/episodes/3", known = true, sorts = tv.roxy.tv.api.CommentsPage.SORTS, page = 1, pages = 2, total = 1284,
            comments = listOf(
                c(1, "This is the episode where the show finds its feet. The pacing is better, the jokes land, and the last scene on the roof is the best thing in it so far.", "Sean R", likes = 4100, replies = 2, rating = 9),
                c(2, "", "mika", likes = 12, at = "2026-11-20T08:30:00Z", parts = listOf(tv.roxy.tv.api.CommentPart("I did not expect to like it this much. "), tv.roxy.tv.api.CommentPart("The ending changes everything.", spoiler = true), tv.roxy.tv.api.CommentPart(" Great writing."))),
                c(3, "The whole plot of the finale is given away here.", "spoilerman", likes = 5, spoiler = true),
                c(4, "A long review of the episode, sentence after sentence. ".repeat(14).trim(), "critic_42", likes = 3, rating = 7, review = true, at = "2024-11-02T10:00:00Z"),
                c(5, "Short and sweet", "A_user_whose_name_is_far_longer_than_anybody_should_pick_for_a_name", likes = 1),
            ),
        )
        val source = object : tv.roxy.tv.ui.CommentsSource {
            override suspend fun comments(itemId: String, sort: String, page: Int) = page.let { _ -> page0 }
            val page0 = page
            override suspend fun replies(commentId: Long) = tv.roxy.tv.api.CommentsPage(enabled = true, known = true, comments = listOf(c(11, "Agreed, that scene is perfect.", "Kim", likes = 2), c(12, "A reply that is a spoiler.", "Ana", spoiler = true)))
        }
        compose.setContent {
            tv.roxy.tv.ui.theme.RoxyTheme {
                androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth().background(tv.roxy.tv.ui.theme.RoxyColors.background).padding(vertical = 12.dp)) {
                    tv.roxy.tv.ui.phone.PhoneComments("e3", source, admin = false, open = true, onToggle = {})
                }
            }
        }
        compose.waitForIdle()
        compose.onNode(androidx.compose.ui.test.hasTestTag("comment-replies-1"), useUnmergedTree = true).performClick()
        compose.waitForIdle()
        shot("phone-comments")
    }

    // The cast of an anime with a dub: the switch beside the heading, as on "More details"
    // and under a film's player.
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun phoneCastLanguages() {
        fun people(vararg names: String) = names.mapIndexed { i, n -> tv.roxy.tv.api.CastMember(n, listOf("Sakuta Azusagawa", "Mai Sakurajima", "Tomoe Koga", "Rio Futaba", "Kaede Azusagawa")[i], tmdbId = i) }
        val d = tv.roxy.tv.api.ItemDetails(
            tv.roxy.tv.api.Item(id = "x", type = "series", title = "Bunny Girl Senpai"),
            casts = listOf(
                tv.roxy.tv.api.CastGroup("jpn", "Japanese", true, people("Kaito Ishikawa", "Asami Seto", "Nao Toyama", "Atsumi Tanezaki", "Yurika Kubo")),
                tv.roxy.tv.api.CastGroup("eng", "English", false, people("Stephen Fu", "Erica Mendez", "Lizzie Freeman", "Jennifer Losi", "Kayli Mills")),
                tv.roxy.tv.api.CastGroup("fra", "French", false, people("Un", "Deux", "Trois", "Quatre", "Cinq")),
                tv.roxy.tv.api.CastGroup("deu", "German", false, people("Eins", "Zwei", "Drei", "Vier", "Fünf")),
            ),
            castLanguage = "eng",
        )
        compose.setContent {
            tv.roxy.tv.ui.theme.RoxyTheme {
                androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth().background(tv.roxy.tv.ui.theme.RoxyColors.background).padding(vertical = 24.dp)) {
                    tv.roxy.tv.ui.phone.CastSection(d) { androidx.compose.material3.Text("Cast", fontSize = 16.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, color = Color.White, modifier = Modifier.padding(top = 22.dp, bottom = 8.dp)) }
                }
            }
        }
        shot("phone-cast-languages")
    }

    // Discover while a series' films are being looked for: the Request button holds a
    // turning circle and no words, then says what it brings.
    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun phoneDiscoverFilmsPending() {
        compose.setContent {
            androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth().background(Color.Black).padding(16.dp).padding(top = 40.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                tv.roxy.tv.ui.phone.PlayButton("Request", modifier = Modifier.fillMaxWidth(), height = 44.dp, pill = true, container = tv.roxy.tv.ui.theme.RoxyColors.accent, content = tv.roxy.tv.ui.phone.OnBrand, loading = true, onClick = {})
                tv.roxy.tv.ui.phone.GreyButton("Request 2 seasons", loading = true, onClick = {})
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    androidx.compose.material3.Text("Seasons", color = Color.White, fontSize = 17.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold)
                    tv.roxy.tv.ui.components.LoadingCircle(14.dp)
                    androidx.compose.material3.Text("Looking for films", color = tv.roxy.tv.ui.theme.RoxyColors.muted, fontSize = 12.sp)
                }
                tv.roxy.tv.ui.phone.PlayButton("Request + 2 films", modifier = Modifier.fillMaxWidth(), height = 44.dp, pill = true, container = tv.roxy.tv.ui.theme.RoxyColors.accent, content = tv.roxy.tv.ui.phone.OnBrand, onClick = {})
                tv.roxy.tv.ui.phone.GreyButton("Request 2 seasons + 2 films", onClick = {})
            }
        }
        shot("phone-discover-films-pending")
    }

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun tvLoadingRows() {
        compose.setContent {
            androidx.compose.foundation.layout.Column(Modifier.fillMaxSize().background(Color(0xFF101014)).padding(40.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                tv.roxy.tv.ui.tv.TvListRow(null, onClick = {}, modifier = Modifier.width(360.dp), loading = true)
                tv.roxy.tv.ui.tv.TvListRow("Request + 2 films", onClick = {}, modifier = Modifier.width(360.dp))
                tv.roxy.tv.ui.tv.TvListRow(null, onClick = {}, modifier = Modifier.width(360.dp), icon = androidx.compose.material.icons.Icons.Filled.PlayArrow)
                tv.roxy.tv.ui.tv.TvListRow("Start watching S01E01", onClick = {}, modifier = Modifier.width(360.dp), icon = androidx.compose.material.icons.Icons.Filled.PlayArrow)
            }
        }
        shot("tv-loading-rows")
    }

    @Test @Config(qualifiers = "w412dp-h915dp-xxhdpi")
    fun phoneContinueWatching() {
        val items = listOf(
            Item(id = "e2", type = "episode", title = "An Explosion for This Chunchunmaru!", seriesTitle = "KonoSuba – God's Blessing on This Wonderful World!", indexAired = 2, seasonAired = 1, runtimeMs = 1_440_000, userData = UserData(positionMs = 60_000)),
            Item(id = "m1", type = "movie", title = "Rascal Does Not Dream of a Dreaming Girl", year = 2019, runtimeMs = 5_400_000, userData = UserData(positionMs = 2_000_000)),
        )
        compose.setContent {
            Box(Modifier.fillMaxSize().background(Color.Black).padding(top = 40.dp)) {
                ContinueRow("Continue Watching", items, app.api, onClick = {})
            }
        }
        shot("phone-continue-watching")
    }

    private val continueItems = listOf(
        Item(id = "e2", type = "episode", title = "An Explosion for This Chunchunmaru!", seriesTitle = "KonoSuba – God's Blessing on This Wonderful World!", indexAired = 2, seasonAired = 1, runtimeMs = 1_440_000, userData = UserData(positionMs = 60_000)),
        Item(id = "e7", type = "episode", title = "Dress", seriesTitle = "My Dress-Up Darling", indexAired = 7, seasonAired = 2, runtimeMs = 1_440_000, userData = UserData(positionMs = 0)),
        Item(id = "m1", type = "movie", title = "Rascal Does Not Dream of a Dreaming Girl", year = 2019, runtimeMs = 5_400_000, userData = UserData(positionMs = 2_000_000)),
    )

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun tvContinueWatching() {
        compose.setContent {
            val first = remember { FocusRequester() }
            Box(Modifier.fillMaxSize().background(Color(0xFF101014)).padding(start = 40.dp, top = 60.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(0.dp)) {
                    continueItems.forEachIndexed { i, it ->
                        ContinueCard(it, app.api, width = TvDims.ContinueCardWidth, onClick = {}, modifier = if (i == 0) Modifier.focusRequester(first) else Modifier)
                    }
                }
            }
            LaunchedEffect(Unit) { first.requestFocus() }
        }
        compose.waitForIdle()
        shot("tv-continue-watching")
    }

    private val noActions = object : PlayerActions {
        override fun togglePause() {}
        override fun seekTo(seconds: Double) {}
        override fun seekBy(seconds: Int) {}
        override fun selectSubtitle(id: Int) {}
        override fun selectAudio(id: Int) {}
        override fun setSpeed(speed: Double) {}
        override fun toggleMute() {}
        override fun toggleCaptions() {}
        override fun toggleAutoSkip() {}
        override fun toggleFill() {}
        override fun enterPip() {}
        override fun toggleFullscreen() {}
        override fun next() {}
        override fun back() {}
    }

    private fun tvPlayer(name: String, sheet: Sheet, with: (PlayerUiState) -> PlayerUiState = { it }) {
        val state = with(PlayerUiState(title = "The End of the World", subtitle = "Sword Art Online  S01E14", durationSec = 1421.0, paused = true, hasNext = true, fullscreen = null))
        compose.setContent {
            Box(Modifier.fillMaxSize().background(Color(0xFF6A5A4A))) {
                PlayerControls(state = state, position = { PlayerPosition(1160.0, 1250.0) }, visible = true, sheet = sheet, onSheet = {}, onInteraction = {}, actions = noActions)
            }
        }
        compose.waitForIdle()
        shot(name)
    }

    // The page in place of the app when it and the server do not match.
    @Test @Config(qualifiers = "w412dp-h915dp-port-xxhdpi")
    fun phoneCompatUpdate() = compat("phone-compat-update", false, tv.roxy.tv.data.Compat.Verdict.AppTooOld, tv.roxy.tv.data.UpdateState.Available(tv.roxy.tv.data.AppUpdate(versionCode = 200, versionName = "0.7.0")))
    @Test @Config(qualifiers = "w412dp-h915dp-port-xxhdpi")
    fun phoneCompatDownloading() = compat("phone-compat-downloading", false, tv.roxy.tv.data.Compat.Verdict.AppTooOld, tv.roxy.tv.data.UpdateState.Downloading(tv.roxy.tv.data.AppUpdate(versionCode = 200, versionName = "0.7.0"), 0.42f))
    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun tvCompatUpdate() = compat("tv-compat-update", true, tv.roxy.tv.data.Compat.Verdict.AppTooOld, tv.roxy.tv.data.UpdateState.Available(tv.roxy.tv.data.AppUpdate(versionCode = 200, versionName = "0.7.0")))
    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun tvCompatServer() = compat("tv-compat-server", true, tv.roxy.tv.data.Compat.Verdict.ServerTooOld, tv.roxy.tv.data.UpdateState.None)
    private fun compat(name: String, onTv: Boolean, verdict: tv.roxy.tv.data.Compat.Verdict, update: tv.roxy.tv.data.UpdateState) {
        val words = tv.roxy.tv.ui.compatWords(verdict, update, null, "0.6.47")!!
        compose.setContent { tv.roxy.tv.ui.theme.RoxyTheme { Box(Modifier.fillMaxSize().background(tv.roxy.tv.ui.theme.RoxyColors.background)) { tv.roxy.tv.ui.CompatPage(tv = onTv, words = words, onAction = {}, onSignOut = {}) } } }
        compose.waitForIdle()
        shot(name)
    }

    // The Skip button in its corner, and over the bar's end while the controls are there.
    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun tvSkipShown() = tvSkip("tv-skip-controls", true)
    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun tvSkipHidden() = tvSkip("tv-skip-hidden", false)
    private fun tvSkip(name: String, visible: Boolean) {
        val state = PlayerUiState(title = "The End of the World", subtitle = "Sword Art Online  S01E14", durationSec = 1421.0, paused = false, hasNext = true, fullscreen = null,
            segments = listOf(tv.roxy.tv.api.MediaSegment("intro", 90_000, 180_000)))
        compose.setContent {
            Box(Modifier.fillMaxSize().background(Color(0xFF6A5A4A))) {
                PlayerControls(state = state, position = { PlayerPosition(95.0) }, visible = visible, sheet = Sheet.None, onSheet = {}, onInteraction = {}, actions = noActions)
            }
        }
        compose.waitForIdle()
        shot(name)
    }

    // The next episode's card on the TV: counting, waiting on "Watch credits", paused, and beside an open list.
    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun tvNextCounting() = tvNext("tv-next-counting", NextCard("S01E15  The Hunting Grounds and What Was Buried Under Them", null, 6))
    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun tvNextCredits() = tvNext("tv-next-credits", NextCard("S01E15  Raw Fish", null, null), credits = true, paused = true)
    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun tvNextBesideAList() = tvNext("tv-next-list", NextCard("S01E15  Raw Fish", null, 12, note = "S1 E14 isn't here"), sheet = Sheet.Audio)
    private fun tvNext(name: String, card: NextCard, credits: Boolean = false, paused: Boolean = false, sheet: Sheet = Sheet.None) {
        val state = PlayerUiState(title = "The End of the World", subtitle = "Sword Art Online  S01E14", durationSec = 1421.0, paused = paused, hasNext = true, fullscreen = null, nextCardShown = true)
        compose.setContent {
            Box(Modifier.fillMaxSize().background(Color(0xFF6A5A4A))) {
                PlayerControls(state = state, position = { PlayerPosition(1340.0) }, visible = true, sheet = sheet, onSheet = {}, onInteraction = {}, actions = noActions)
                TvNextEpisode(card, onPlayNow = {}, onDismiss = {}, sheetOpen = sheet != Sheet.None)
            }
        }
        compose.waitForIdle()
        if (credits) { compose.onNodeWithText("Watch credits", useUnmergedTree = true).onParent().requestFocus(); compose.waitForIdle() }
        shot(name)
    }

    @Test @Config(qualifiers = "w412dp-h915dp-port-xxhdpi")
    fun phoneUprightSettings() {
        val state = PlayerUiState(title = "An Explosion for This Chunchunmaru!", subtitle = "KonoSuba  S01E02", durationSec = 1440.0, paused = true, hasNext = true, fullscreen = false)
        compose.setContent {
            // The episode page in miniature: the video, then the series and episode title.
            androidx.compose.foundation.layout.Column(Modifier.fillMaxSize().background(Color(0xFF101014))) {
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(Color(0xFF6A5A4A))) {
                    PlayerControls(state = state, position = { PlayerPosition(300.0) }, visible = true, sheet = Sheet.Settings, onSheet = {}, onInteraction = {}, actions = noActions)
                }
                androidx.compose.material3.Text("KonoSuba", color = Color(0xFF4FA8FF), modifier = Modifier.padding(start = 16.dp, top = 14.dp))
                androidx.compose.material3.Text("E2 - An Explosion for This Chunchunmaru!", color = Color.White,
                    modifier = Modifier.padding(start = 16.dp, top = 4.dp))
            }
        }
        compose.waitForIdle()
        val dir = File("build/shots").apply { mkdirs() }
        // Two windows: the episode page, and the settings page over it (a dialog).
        val act = compose.onAllNodes(androidx.compose.ui.test.isRoot())[0].captureToImage().asAndroidBitmap().copy(Bitmap.Config.ARGB_8888, true)
        val v = org.robolectric.shadows.ShadowDialog.getLatestDialog().window!!.decorView
        v.draw(android.graphics.Canvas(act))
        act.compress(Bitmap.CompressFormat.PNG, 100, File(dir, "phone-upright-settings.png").outputStream())
    }

    @Test @Config(qualifiers = "w915dp-h412dp-land-xxhdpi")
    fun phonePlayerSettings() {
        val state = PlayerUiState(title = "An Explosion for This Chunchunmaru!", subtitle = "KonoSuba  S01E02", durationSec = 1440.0, paused = true, hasNext = true, fullscreen = true, autoplay = false)
        compose.setContent {
            Box(Modifier.fillMaxSize().background(Color(0xFF6A5A4A))) {
                PlayerControls(state = state, position = { PlayerPosition(300.0) }, visible = true, sheet = Sheet.Settings, onSheet = {}, onInteraction = {}, actions = noActions)
            }
        }
        compose.waitForIdle()
        shot("phone-player-settings")
    }

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun tvPlayerControls() = tvPlayer("tv-player", Sheet.None)

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun tvPlayerSettings() = tvPlayer("tv-player-settings", Sheet.Settings)

    // The timing of the sound and of the subtitles (Kodi audit K7): reached from the Audio
    // and Subtitles lists.
    private val withTracks: (PlayerUiState) -> PlayerUiState = {
        it.copy(currentSid = 3, currentAid = 1, audioDelayMs = -75, subtitleDelayMs = 1_200,
            audioDelayFor = "Kept on this device for this sound output, for sound sent to it as Dolby Digital or DTS.",
            audioTracks = listOf(tv.roxy.tv.player.MpvPlayer.Track(1, "audio", "eng", "English 5.1", "ac3", true, false), tv.roxy.tv.player.MpvPlayer.Track(2, "audio", "jpn", "", "aac", false, false)),
            subtitleTracks = listOf(tv.roxy.tv.player.MpvPlayer.Track(3, "sub", "eng", "Full Dialogue", "ass", true, false), tv.roxy.tv.player.MpvPlayer.Track(4, "sub", "eng", "Signs & Songs", "ass", false, true)))
    }

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun tvPlayerAudio() = tvPlayer("tv-player-audio", Sheet.Audio, withTracks)

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun tvPlayerAudioSync() = tvPlayer("tv-player-audio-sync", Sheet.AudioSync, withTracks)

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun tvPlayerSubtitleSync() = tvPlayer("tv-player-subtitle-sync", Sheet.SubtitleSync, withTracks)

    @Test @Config(qualifiers = "w915dp-h412dp-land-xxhdpi")
    fun phonePlayerAudioSync() {
        val state = withTracks(PlayerUiState(title = "An Explosion for This Chunchunmaru!", subtitle = "KonoSuba  S01E02", durationSec = 1440.0, paused = true, hasNext = true, fullscreen = true))
        compose.setContent {
            Box(Modifier.fillMaxSize().background(Color(0xFF6A5A4A))) {
                PlayerControls(state = state, position = { PlayerPosition(300.0) }, visible = true, sheet = Sheet.AudioSync, onSheet = {}, onInteraction = {}, actions = noActions)
            }
        }
        compose.waitForIdle()
        shot("phone-player-audio-sync")
    }

    // The file's chapters: their gaps in the bar, the name after the time, the list.
    private val withChapters: (PlayerUiState) -> PlayerUiState = {
        it.copy(chapters = listOf(0.0 to "Prologue", 62.0 to "Opening", 152.0 to "Part A: The Long Road to the Western Capital", 640.0 to "Part B", 1180.0 to "Ending", 1290.0 to "Epilogue", 1392.0 to "Preview")
            .map { (at, name) -> tv.roxy.tv.player.ChapterMark(at, name) })
    }

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun tvPlayerChapters() = tvPlayer("tv-player-chapters", Sheet.Chapters, withChapters)

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun tvPlayerChapterScrub() {
        compose.setContent {
            Box(Modifier.fillMaxSize().background(Color(0xFF6A5A4A))) {
                PlayerControls(state = withChapters(PlayerUiState(title = "The End of the World", subtitle = "Sword Art Online  S01E14", durationSec = 1421.0, hasNext = true, fullscreen = null)),
                    position = { PlayerPosition(300.0, 500.0, scrubSec = 640.0) }, visible = true, sheet = Sheet.None, onSheet = {}, onInteraction = {}, actions = noActions)
            }
        }
        compose.waitForIdle()
        shot("tv-player-chapter-scrub")
    }

    private fun phoneChapters(name: String, sheet: Sheet, fullscreen: Boolean) {
        val state = withChapters(PlayerUiState(title = "An Explosion for This Chunchunmaru!", subtitle = "KonoSuba  S01E02", durationSec = 1440.0, paused = true, hasNext = true, fullscreen = fullscreen))
        compose.setContent {
            Box(Modifier.fillMaxSize().background(Color(0xFF101014))) {
                Box((if (fullscreen) Modifier.fillMaxSize() else Modifier.fillMaxWidth().aspectRatio(16f / 9f)).background(Color(0xFF6A5A4A))) {
                    PlayerControls(state = state, position = { PlayerPosition(300.0, 420.0) }, visible = true, sheet = sheet, onSheet = {}, onInteraction = {}, actions = noActions)
                }
            }
        }
        compose.waitForIdle()
        shot(name)
    }
    @Test @Config(qualifiers = "w915dp-h412dp-land-xxhdpi") fun phonePlayerWithChapters() = phoneChapters("phone-player-chapters-bar", Sheet.None, true)
    @Test @Config(qualifiers = "w412dp-h915dp-port-xxhdpi") fun phoneUprightWithChapters() = phoneChapters("phone-player-chapters-upright", Sheet.None, false)
    @Test @Config(qualifiers = "w915dp-h412dp-land-xxhdpi") fun phonePlayerChapterList() = phoneChapters("phone-player-chapters-list", Sheet.Chapters, true)
    @Test @Config(qualifiers = "w915dp-h412dp-land-xxhdpi") fun phonePlayerSettingsWithChapters() = phoneChapters("phone-player-chapters-settings", Sheet.Settings, true)

    // ---- Offline: the server away, with and without a network or downloads. ----

    private fun <T> setFlow(owner: Any, field: String, value: T) {
        val f = owner.javaClass.getDeclaredField(field).apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") (f.get(owner) as kotlinx.coroutines.flow.MutableStateFlow<T>).value = value
    }
    private fun away(hasNetwork: Boolean) { setFlow(app.server, "_online", false); setFlow(app.server, "_hasNetwork", hasNetwork) }

    private fun dl(show: String, showTitle: String, n: Int, title: String, pos: Long = 0, played: Boolean = false, at: String? = null) = tv.roxy.tv.data.downloads.DownloadEntry(
        itemId = "$show-e$n", sourceId = "src", titleId = show, seasonNumber = 1, state = tv.roxy.tv.data.downloads.DownloadState.Done, bytesTotal = 310_000_000,
        item = Item(id = "$show-e$n", type = "episode", title = title, seriesId = show, seriesTitle = showTitle, seasonAired = 1, indexAired = n, runtimeMs = 1_440_000,
            userData = UserData(positionMs = pos, played = played, lastPlayedAt = at)),
    )
    private val offlineTitles: List<tv.roxy.tv.data.downloads.DownloadedTitle> get() {
        val kono = listOf(dl("kono", "KonoSuba", 1, "This Self-Proclaimed Goddess and Reincarnation in Another World!", played = true, at = "2026-11-09T20:00:00Z"),
            dl("kono", "KonoSuba", 2, "An Explosion for This Chunchunmaru!", pos = 600_000, at = "2026-11-10T20:00:00Z"), dl("kono", "KonoSuba", 3, "A Panty Treasure in This Right Hand!"))
        val dress = listOf(dl("dress", "My Dress-Up Darling", 1, "Someone Who Lives in the Exact Opposite World as Me", pos = 200_000, at = "2026-11-08T20:00:00Z"), dl("dress", "My Dress-Up Darling", 2, "Wanna Hurry Up, and Do It?"))
        val film = tv.roxy.tv.data.downloads.DownloadEntry(itemId = "girl", sourceId = "src", titleId = "girl", state = tv.roxy.tv.data.downloads.DownloadState.Done, bytesTotal = 1_900_000_000,
            item = Item(id = "girl", type = "movie", title = "Rascal Does Not Dream of a Dreaming Girl", year = 2019, runtimeMs = 5_400_000))
        return listOf(
            tv.roxy.tv.data.downloads.DownloadedTitle("kono", Item(id = "kono", type = "series", title = "KonoSuba"), kono),
            tv.roxy.tv.data.downloads.DownloadedTitle("dress", Item(id = "dress", type = "series", title = "My Dress-Up Darling"), dress),
            tv.roxy.tv.data.downloads.DownloadedTitle("girl", film.item, listOf(film)),
        )
    }
    private fun seedDownloads() {
        val t = offlineTitles
        setFlow(app.downloads, "_index", tv.roxy.tv.data.downloads.DownloadIndex(entries = t.flatMap { it.entries }.associateBy { it.itemId }, titles = t.associate { it.id to tv.roxy.tv.data.downloads.TitleSnapshot(it.title) }))
    }
    private val offlineNav = tv.roxy.tv.ui.phone.OfflineNav(downloads = {}, title = {})

    private fun phoneOffline(name: String, content: @androidx.compose.runtime.Composable () -> Unit) {
        compose.setContent {
            tv.roxy.tv.ui.theme.RoxyTheme {
                androidx.compose.runtime.CompositionLocalProvider(tv.roxy.tv.ui.phone.LocalOfflineNav provides offlineNav) {
                    androidx.compose.foundation.layout.Column(Modifier.fillMaxSize().background(tv.roxy.tv.ui.theme.RoxyColors.background)) {
                        Box(Modifier.fillMaxWidth().weight(1f)) { content() }
                        // Where the bottom bar sits.
                        Box(Modifier.fillMaxWidth().padding(0.dp).background(Color(0xFF121214)).padding(vertical = 28.dp))
                    }
                }
            }
        }
        compose.waitForIdle()
        shot(name)
    }

    // The server away and an update waiting, with no strip at the foot: the cloud in the head, the Account page's card,
    // the word in passing over the bars, and the dot on the Account tab of both sides' bars.
    @Test @Config(qualifiers = "w412dp-h915dp-port-xxhdpi")
    fun phoneNotices() {
        away(hasNetwork = true)
        val build = tv.roxy.tv.data.AppUpdate(versionCode = 300, versionName = "0.6.78", notes = "Music on the phone and the TV", size = 48_200_000)
        val toast = tv.roxy.tv.ui.phone.music.ToastHost().apply { show("Roxy TV 0.6.78 is available", tv.roxy.tv.ui.phone.music.ToastAction("Update") {}) }
        compose.mainClock.autoAdvance = false
        compose.setContent {
            tv.roxy.tv.ui.theme.RoxyTheme {
                Box(Modifier.fillMaxSize().background(tv.roxy.tv.ui.theme.RoxyColors.background)) {
                    androidx.compose.foundation.layout.Column(Modifier.fillMaxSize().padding(top = 30.dp)) {
                        tv.roxy.tv.ui.phone.TabHeader("Account", cast = false)
                        tv.roxy.tv.ui.phone.UpdateCard(tv.roxy.tv.data.UpdateState.Available(build), onInstall = {}, onDismiss = {}, modifier = Modifier.padding(horizontal = 16.dp))
                        Box(Modifier.weight(1f))
                        tv.roxy.tv.ui.phone.music.MusicColors { tv.roxy.tv.ui.phone.music.MusicBottomBar(tv.roxy.tv.ui.phone.Side.Music.tabs, tv.roxy.tv.ui.phone.Tab.MusicHome, profileName = "Drew", avatarUrl = null, updateDot = true, onSelect = {}) }
                        Box(Modifier.fillMaxWidth().padding(top = 12.dp))
                        tv.roxy.tv.ui.phone.BottomBar(current = tv.roxy.tv.ui.phone.Tab.Home, profileName = "Drew", avatarUrl = null, updateDot = true, onSelect = {})
                    }
                    tv.roxy.tv.ui.phone.music.MusicColors { tv.roxy.tv.ui.phone.music.ToastLayer(toast, bottomInset = 150.dp) }
                }
            }
        }
        compose.mainClock.advanceTimeBy(500)
        shot("phone-notices")
    }

    // The shows' bar in its own colours, then the music's bar and the shows' bar while a song plays (a warm cover):
    // both mark the tab the app is on with the same pill (BottomBarHighlightTest).
    @Test @Config(qualifiers = "w412dp-h915dp-port-xxhdpi")
    fun phoneBarsWithMusic() {
        val look = tv.roxy.tv.ui.phone.music.MusicLook(androidx.compose.ui.graphics.Color(0xFF9A4A32))
        compose.mainClock.autoAdvance = false
        compose.setContent {
            tv.roxy.tv.ui.theme.RoxyTheme {
                Box(Modifier.fillMaxSize().background(tv.roxy.tv.ui.theme.RoxyColors.background)) {
                    androidx.compose.foundation.layout.Column(Modifier.fillMaxSize().padding(top = 60.dp)) {
                        tv.roxy.tv.ui.phone.BottomBar(current = tv.roxy.tv.ui.phone.Tab.Discover, profileName = "Drew", avatarUrl = null, onSelect = {})
                        Box(Modifier.fillMaxWidth().padding(top = 24.dp))
                        androidx.compose.runtime.CompositionLocalProvider(tv.roxy.tv.ui.phone.music.LocalMusicLook provides look) {
                            tv.roxy.tv.ui.phone.music.MusicBottomBar(tv.roxy.tv.ui.phone.Side.Music.tabs, tv.roxy.tv.ui.phone.Tab.MusicLibrary, profileName = "Drew", avatarUrl = null, onSelect = {})
                        }
                        Box(Modifier.fillMaxWidth().padding(top = 24.dp))
                        tv.roxy.tv.ui.phone.BottomBar(current = tv.roxy.tv.ui.phone.Tab.Discover, profileName = "Drew", avatarUrl = null, look = look, onSelect = {})
                        Box(Modifier.fillMaxWidth().padding(top = 24.dp))
                        tv.roxy.tv.ui.phone.BottomBar(current = tv.roxy.tv.ui.phone.Tab.Account, profileName = "Drew", avatarUrl = null, look = look, onSelect = {})
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(500)
        shot("phone-bars-with-music")
    }

    @Test @Config(qualifiers = "w412dp-h915dp-port-xxhdpi")
    fun phoneOfflinePage() { away(hasNetwork = false); seedDownloads(); phoneOffline("phone-offline-page") { tv.roxy.tv.ui.phone.OfflinePage(onRetry = {}) } }

    @Test @Config(qualifiers = "w412dp-h915dp-port-xxhdpi")
    fun phoneServerAwayPage() { away(hasNetwork = true); phoneOffline("phone-server-away-page") { tv.roxy.tv.ui.phone.OfflinePage(onRetry = {}) } }

    @Test @Config(qualifiers = "w412dp-h915dp-port-xxhdpi")
    fun phoneOfflineHome() {
        away(hasNetwork = false); seedDownloads()
        phoneOffline("phone-offline-home") { tv.roxy.tv.ui.phone.OfflineState(titles = offlineTitles, bottomInset = 0.dp, onRetry = {}, onDownloads = {}, onOpenTitle = {}) }
    }

    @Test @Config(qualifiers = "w412dp-h915dp-port-xxhdpi")
    fun phoneOfflineHomeEmpty() {
        away(hasNetwork = true)
        phoneOffline("phone-offline-home-empty") { tv.roxy.tv.ui.phone.OfflineState(titles = emptyList(), bottomInset = 0.dp, onRetry = {}, onDownloads = {}, onOpenTitle = {}) }
    }

    @Test @Config(qualifiers = "w412dp-h915dp-port-xxhdpi")
    fun phoneOfflineTitle() {
        away(hasNetwork = false); seedDownloads()
        phoneOffline("phone-offline-title") { tv.roxy.tv.ui.phone.PhoneDownloadedTitle(titleId = "kono", onBack = {}, offlineNote = true) }
    }

    private fun tvOffline(name: String, hasNetwork: Boolean) {
        away(hasNetwork)
        // Signed in, so the pill at the top shows.
        setFlow(app.prefs, "_session", app.prefs.session.value.copy(token = "t", serverUrl = "http://192.168.1.50:8097"))
        compose.setContent {
            tv.roxy.tv.ui.theme.RoxyTheme {
                Box(Modifier.fillMaxSize().background(tv.roxy.tv.ui.theme.RoxyColors.background)) {
                    tv.roxy.tv.ui.components.TvOfflinePage(onRetry = {})
                    tv.roxy.tv.ui.components.ServerBanner(tv = true)
                }
            }
        }
        compose.waitForIdle()
        shot(name)
    }

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun tvOfflinePage() = tvOffline("tv-offline-page", hasNetwork = false)

    @Test @Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
    fun tvServerAwayPage() = tvOffline("tv-server-away-page", hasNetwork = true)
}
