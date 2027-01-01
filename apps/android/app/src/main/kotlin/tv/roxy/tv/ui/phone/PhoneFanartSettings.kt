package tv.roxy.tv.ui.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import timber.log.Timber
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.api.TmdbSettings
import tv.roxy.tv.ui.components.RoxyTextField
import tv.roxy.tv.ui.theme.RoxyColors
import tv.roxy.tv.ui.theme.ShowsColors

/**
 * Admin: TMDB, fanart.tv & Trakt, the keys of outside services (the web app's page of the
 * same name). TMDB is where titles, posters and Discover come from; fanart.tv adds logos
 * and backgrounds to the art picker; Trakt, what people wrote about an episode (off
 * without a key). Keys are never shown back.
 */
@Composable
fun PhoneFanartSettings(onBack: () -> Unit) {
    val app = RoxyApp.get(LocalContext.current)
    val scope = rememberCoroutineScope()
    var tmdb by remember { mutableStateOf<TmdbSettings?>(null) }
    var tmdbKey by remember { mutableStateOf("") }
    var tmdbError by remember { mutableStateOf<String?>(null) }
    var tmdbSaved by remember { mutableStateOf(false) }
    var fanartKey by remember { mutableStateOf("") }
    var fanartOn by remember { mutableStateOf<Boolean?>(null) }
    var fanartError by remember { mutableStateOf<String?>(null) }
    var fanartSaved by remember { mutableStateOf(false) }
    var traktKey by remember { mutableStateOf("") }
    var traktOn by remember { mutableStateOf<Boolean?>(null) }
    var traktError by remember { mutableStateOf<String?>(null) }
    var traktSaved by remember { mutableStateOf(false) }
    var traktSaving by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        runCatching { app.api.traktSettings() }.onSuccess { traktOn = it.enabled }.onFailure { t -> Timber.w(t, "trakt settings"); traktError = tv.roxy.tv.data.adminError(t) }
    }
    LaunchedEffect(Unit) {
        runCatching { app.api.tmdbSettings() }.onSuccess { tmdb = it }.onFailure { t -> Timber.w(t, "tmdb settings"); tmdbError = tv.roxy.tv.data.adminError(t) }
        runCatching { app.api.fanartSettings() }.onSuccess { fanartOn = it.enabled }.onFailure { t -> Timber.w(t, "fanart settings"); fanartError = tv.roxy.tv.data.adminError(t) }
    }
    Column(modifier = Modifier.fillMaxSize().statusBarsPadding()) {
        Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp + besideColumn(), vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            BackCircle(onBack)
            Text("TMDB, fanart.tv & Trakt", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground, modifier = Modifier.padding(start = 12.dp))
        }
        Column(
            modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).imePadding().navigationBarsPadding().padding(horizontal = ColumnPad, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Keys are stored on the server and never shown again.", fontSize = 13.sp, lineHeight = 18.sp, color = RoxyColors.muted)

            Text("TMDB", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground, modifier = Modifier.padding(top = 8.dp))
            val t = tmdb
            Text(
                when {
                    t == null -> "…"
                    t.set -> "A TMDB key is saved" + (if (t.source == "server") " on the server" else "") + ". Paste a new one to replace it."
                    else -> "No TMDB key yet. Discover and metadata lookups need one."
                },
                fontSize = 13.sp, lineHeight = 18.sp, color = if (t?.set == true) ShowsColors.accent else RoxyColors.muted,
            )
            RoxyTextField(tmdbKey, { tmdbKey = it; tmdbSaved = false }, label = "TMDB API key", password = true, imeAction = ImeAction.Done)
            Text("Free at themoviedb.org: Settings → API → Create. Checked with TMDB when you save.", fontSize = 12.sp, lineHeight = 16.sp, color = RoxyColors.muted)
            tmdbError?.let { Text(it, fontSize = 13.sp, color = RoxyColors.error) }
            PlayButton(if (tmdbSaved) "Saved" else "Save TMDB key", icon = Icons.Filled.Check, pill = true, container = ShowsColors.accent, content = ShowsColors.onAccent, modifier = Modifier.fillMaxWidth(), onClick = {
                val k = tmdbKey.trim()
                if (k.isEmpty()) return@PlayButton
                scope.launch {
                    runCatching { app.api.saveTmdbKey(k) }
                        .onSuccess { tmdb = it; tmdbKey = ""; tmdbSaved = true; tmdbError = null }
                        .onFailure { e -> tmdbError = tv.roxy.tv.data.adminError(e) }
                }
            })

            Text("fanart.tv", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground, modifier = Modifier.padding(top = 16.dp))
            Text(
                when (fanartOn) {
                    null -> "…"
                    true -> "fanart.tv is on: logos and backgrounds come from it when TMDB has none."
                    false -> "Off. Add a project key to get logos and backgrounds for the art picker."
                },
                fontSize = 13.sp, lineHeight = 18.sp, color = if (fanartOn == true) ShowsColors.accent else RoxyColors.muted,
            )
            RoxyTextField(fanartKey, { fanartKey = it; fanartSaved = false }, label = "Project API key", password = true, imeAction = ImeAction.Done)
            Text("Free at fanart.tv under your account's API page. An empty key turns fanart.tv off; picks already made stay.", fontSize = 12.sp, lineHeight = 16.sp, color = RoxyColors.muted)
            fanartError?.let { Text(it, fontSize = 13.sp, color = RoxyColors.error) }
            PlayButton(
                if (fanartSaved) "Saved" else if (fanartKey.isBlank()) "Turn fanart.tv off" else "Save fanart.tv key",
                icon = Icons.Filled.Check, pill = true, container = ShowsColors.accent, content = ShowsColors.onAccent, modifier = Modifier.fillMaxWidth(),
                onClick = {
                    scope.launch {
                        runCatching { app.api.saveFanartSettings(fanartKey.trim()) }
                            .onSuccess { fanartOn = it.enabled; fanartKey = ""; fanartSaved = true; fanartError = null }
                            .onFailure { e -> fanartError = tv.roxy.tv.data.adminError(e) }
                    }
                },
            )

            // Trakt: episode comments. Off until a key is entered; with one, the server asks
            // Trakt for an episode's comments when somebody opens them.
            Text("Trakt (episode comments)", fontSize = 17.sp, fontWeight = FontWeight.Bold, color = RoxyColors.onBackground, modifier = Modifier.padding(top = 16.dp))
            Text(
                TraktWords.state(traktOn),
                fontSize = 13.sp, lineHeight = 18.sp, color = if (traktOn == true) ShowsColors.accent else RoxyColors.muted, modifier = Modifier.testTag("trakt-state"),
            )
            RoxyTextField(traktKey, { traktKey = it; traktSaved = false }, label = "Trakt Client ID", password = true, imeAction = ImeAction.Done, modifier = Modifier.testTag("trakt-key"))
            Text(TraktWords.HINT, fontSize = 12.sp, lineHeight = 16.sp, color = RoxyColors.muted)
            traktError?.let { Text(it, fontSize = 13.sp, color = RoxyColors.error, modifier = Modifier.testTag("trakt-error")) }
            // With nothing typed there is one thing to do, and only when comments are on: turn them off.
            val action = TraktWords.action(traktKey, traktOn == true)
            PlayButton(
                if (traktSaved) "Saved" else action.label,
                icon = Icons.Filled.Check, pill = true, loading = traktSaving,
                container = if (action.enabled) ShowsColors.accent else ButtonGrey, content = if (action.enabled) ShowsColors.onAccent else RoxyColors.muted,
                modifier = Modifier.fillMaxWidth().testTag("trakt-save"),
                onClick = {
                    if (!action.enabled || traktSaving) return@PlayButton
                    traktSaving = true
                    scope.launch {
                        runCatching { app.api.saveTraktSettings(traktKey.trim()) }
                            .onSuccess {
                                // This phone has (or loses) its Comments row from now, not from its next
                                // start; and it has it by the time the page says "Saved" (the page said
                                // so first, and for a moment the login did not know yet).
                                app.prefs.setComments(it.enabled)
                                traktOn = it.enabled; traktKey = ""; traktSaved = true; traktError = null
                            }
                            .onFailure { e -> traktError = tv.roxy.tv.data.adminError(e) }
                        traktSaving = false
                    }
                },
            )
            Text(TraktWords.NOTICE, fontSize = 12.sp, lineHeight = 16.sp, color = RoxyColors.muted, modifier = Modifier.padding(bottom = 12.dp))
        }
    }
}

/** The words of the Trakt key's section, and what its button does. */
internal object TraktWords {
    fun state(on: Boolean?): String = when (on) {
        null -> "…"
        true -> "Comments are on: an episode's page shows what people wrote about it at Trakt."
        false -> "Comments are off. With a key, an episode's page shows what people wrote about it at Trakt."
    }

    const val HINT = "Free at trakt.tv: Settings, Your API apps, New application (it needs a verified GitHub account). When someone opens an episode's comments, this server asks Trakt for them: Trakt sees the server's address and which episode it is, not who asked. Trakt deletes an app that goes 30 days unused. An empty key turns comments off."

    /** Trakt's API Use Policy asks for this on a settings page. */
    const val NOTICE = "Roxy uses Trakt but is not endorsed or certified by Trakt."

    data class Action(val label: String, val enabled: Boolean)

    /** A typed key is saved; with nothing typed, comments that are on can be turned off; else there is nothing to do. */
    fun action(typed: String, on: Boolean): Action = when {
        typed.isNotBlank() -> Action("Save Trakt key", true)
        on -> Action("Turn comments off", true)
        else -> Action("Save Trakt key", false)
    }
}
