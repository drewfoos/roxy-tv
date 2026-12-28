package tv.roxy.tv.ui.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import kotlinx.coroutines.launch
import tv.roxy.tv.BuildConfig
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.data.Languages
import tv.roxy.tv.data.PlayerSettings
import tv.roxy.tv.data.UpdateState
import tv.roxy.tv.diagnostics.DeviceReport
import tv.roxy.tv.player.AudioPassthrough
import tv.roxy.tv.player.QualityOption
import tv.roxy.tv.ui.theme.RoxyColors
import android.os.Build

/*
 * Settings, as Crunchyroll's TV app lays them out: a dark left panel with the settings in groups as
 * single lines with the current value at the right; the chosen setting's title, its
 * explanation and its options at the right, the current option ticked. Picking an option
 * saves it at once. Under the options, what this build and this TV are.
 */

internal val PanelWidth = 295.dp
internal val PanelStart = TvDims.RailWidth
private val RowStart = 40.dp
private val RowHeight = 50.dp

/** One setting: its label, the choices (value to label) and the current value. */
private class Setting(val key: String, val label: String, val options: List<Pair<String, String>>, val value: String, val hint: String? = null, val apply: (String) -> Unit)

@Composable
fun TvSettings(onSwitchProfile: () -> Unit, onLoggedOut: () -> Unit) {
    val context = LocalContext.current
    val app = RoxyApp.get(context)
    val settings by app.prefs.settings.collectAsStateWithLifecycle()
    val session by app.prefs.session.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val memory = rememberFocusMemory()
    fun save(s: PlayerSettings) = scope.launch { app.prefs.saveSettings(s) }

    val langs = remember { Languages.all.take(16) }
    val langOptions = remember(langs) { langs.map { it.iso3 to it.name } }
    val passthroughFound = remember { AudioPassthrough.look(context) }
    val quality = remember { QualityOption.Settings.map { it.key to it.settingLabel } }

    val preferences = listOf(
        Setting("audio", "Audio Language", langOptions, settings.audioLangs.firstOrNull() ?: "eng", hint = "Picked first when an episode has it; the other language is a press away in the player.") { save(settings.copy(audioLangs = listOf(it))) },
        Setting("sub", "Subtitle/CC Language", langOptions, settings.subLang) { save(settings.copy(subLang = it)) },
        Setting("submode", "Subtitles", PlayerSettings.subModeChoices.map { it to PlayerSettings.subModeLabel(it) }, settings.subMode, hint = PlayerSettings.subModeHint(settings.subMode)) { save(settings.copy(subMode = it)) },
        Setting("quality", "Video Quality", quality, settings.qualityWifi, hint = "Auto follows your connection while you watch: at home it plays the file as it is. Best does so everywhere, and goes down only when the connection cannot keep up. The others ask the server to convert a file that takes more than they do.") { save(settings.copy(qualityWifi = it)) },
        Setting("autoskip", "Auto-skip Intro & Outro", listOf("on" to "On", "off" to "Off"), if (settings.autoSkip) "on" else "off", hint = "Jumps past openings and endings the server has marked, without asking.") { save(settings.copy(autoSkip = it == "on")) },
        Setting("skipwindow", "Skip Button Stays For", PlayerSettings.skipWindowChoices.map { it.toString() to PlayerSettings.skipWindowLabel(it) }, settings.skipWindowSec.toString(), hint = "How long the Skip intro button stays by itself. It comes back with the controls for as long as there is something to skip.") { save(settings.copy(skipWindowSec = it.toInt())) },
        Setting("nextcard", "Next-episode Countdown", listOf("on" to "On", "off" to "Off"), if (settings.nextCard) "on" else "off", hint = "Counts down to the next episode over the credits.") { save(settings.copy(nextCard = it == "on")) },
    )
    val advanced = listOf(
        Setting("passthrough", "Soundbar Passthrough", listOf("auto" to AudioPassthrough.autoLabel(passthroughFound, tv.roxy.tv.player.PassthroughMemory.failedOn(context, passthroughFound.output().key, passthroughFound.formats.map { it.mpv })), "off" to "Off (decode on the TV)"), settings.passthrough, hint = "Sends Dolby Digital and DTS to the soundbar untouched. Surround in other formats is sent as Dolby Digital where the soundbar would otherwise get it as stereo; stereo is never re-encoded. Picking an option here tries again what did not work before. Now: ${passthroughFound.about}. The Stats Overlay shows the sound of what is playing.") { tv.roxy.tv.player.MpvPlayer.resetPassthroughMemory(context); save(settings.copy(passthrough = it)) },
        Setting("hwdec", "Hardware Decoding", PlayerSettings.hwdecChoices.map { it to PlayerSettings.hwdecLabel(it) }, settings.hwdec, hint = "Auto keeps frames on the graphics chip and falls back to copying them. Try \"Hardware, copy\" only if video freezes or shows wrong colours.") { save(settings.copy(hwdec = it)) },
        Setting("smooth", "Smooth Motion", listOf("off" to "Off", "on" to "On"), if (settings.smoothMotion) "on" else "off", hint = "Blends frames so 24 fps films pan smoothly on a 60 Hz screen. Uses more of the graphics chip; turn it off if video stutters.") { save(settings.copy(smoothMotion = it == "on")) },
        Setting("hdr", "HDR Video", listOf("native" to "Native HDR", "tonemap" to "Tone-map"), if (settings.hdrNative) "native" else "tonemap", hint = "Native sends HDR files to the TV as HDR, in their full size. Tone-map turns them into ordinary video on the graphics chip, which stutters with large files.") { save(settings.copy(hdrNative = it == "native")) },
        Setting("stats", "Stats Overlay", listOf("on" to "On", "off" to "Off"), if (settings.showStats) "on" else "off", hint = "Shows the decoder, frame drops and bitrate over the picture. Also toggled in the player with Up or Menu.") { save(settings.copy(showStats = it == "on")) },
    )
    val all = preferences + advanced
    var selected by rememberSaveable { mutableStateOf(all.first().key) }
    RegisterPageEntry { memory.restore("set/$selected") }
    val current = all.firstOrNull { it.key == selected }
    val updateNote by app.updates.checkNote.collectAsStateWithLifecycle()
    val updateState by app.updates.state.collectAsStateWithLifecycle()
    val who = session.profileName.ifEmpty { session.userName }

    Row(modifier = Modifier.fillMaxSize()) {
        Spacer(Modifier.width(PanelStart))
        LazyColumn(modifier = Modifier.width(PanelWidth).fillMaxHeight().background(RoxyColors.surface), contentPadding = PaddingValues(bottom = 24.dp)) {
            item(key = "top") { Spacer(Modifier.height(36.dp)) }
            item(key = "h1") { GroupHeading("${who.uppercase()}'S PREFERENCES") }
            items(preferences, key = { it.key }) { s -> SettingRow(s, selected == s.key, memory) { selected = s.key } }
            item(key = "h2") { GroupHeading("ADVANCED") }
            items(advanced, key = { it.key }) { s -> SettingRow(s, selected == s.key, memory) { selected = s.key } }
            item(key = "h3") { GroupHeading("APP") }
            item(key = "update") {
                val value = when (val u = updateState) {
                    is UpdateState.Available -> "${u.update.versionName} ready"
                    is UpdateState.Downloading -> "${(u.fraction * 100).toInt()}%"
                    is UpdateState.Ready -> if (u.installing) "Installing…" else "Install"
                    is UpdateState.Failed -> "Failed"
                    UpdateState.None -> updateNote?.substringBefore("  ·  ") ?: BuildConfig.VERSION_NAME
                }
                PanelRow(
                    label = "Check for updates", value = value.takeIf { updateState !is UpdateState.None }, selected = selected == "update", memory = memory, key = "update", right = "opt/update/btn",
                    onFocused = { selected = "update" },
                    onClick = { if (updateState is UpdateState.None) app.updates.checkNow() else app.updates.install() },
                )
            }
            item(key = "about") {
                PanelRow(label = "About", value = null, selected = selected == "about", memory = memory, key = "about", onFocused = { selected = "about" }, onClick = { selected = "about" })
            }
            item(key = "h4") { GroupHeading("ACCOUNT") }
            item(key = "logout") {
                PanelRow(
                    label = "Log Out", value = null, selected = false, memory = memory, key = "logout",
                    onFocused = { selected = "logout" },
                    onClick = {
                        // The log out itself on the app's scope (it may wait for the listens to be sent first, and must
                        // not end with this page); the page's own step after it on the page's.
                        val out = app.scope.launch { app.logOut() }
                        scope.launch { out.join(); onLoggedOut() }
                    },
                )
            }
        }
        // The chosen setting's options, then what this build is.
        Column(modifier = Modifier.weight(1f).fillMaxHeight().padding(start = 60.dp, top = 52.dp, end = 60.dp)) {
            when {
                current != null -> {
                    Text(current.label, color = RoxyColors.onBackground, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                    Text(current.hint ?: "", color = RoxyColors.muted, fontSize = 14.sp, lineHeight = 19.sp, minLines = 2, maxLines = 3, modifier = Modifier.padding(top = 6.dp).widthIn(max = 560.dp))
                    Spacer(Modifier.height(22.dp))
                    // A plain column, not a lazy one: every option exists, so Right from the
                    // panel can land on the ticked one wherever it is in the list.
                    Column(modifier = Modifier.weight(1f).width(440.dp).verticalScroll(rememberScrollState()).padding(bottom = 16.dp)) {
                        current.options.forEach { (value, label) ->
                            OptionRow(
                                label, chosen = value == current.value, onClick = { current.apply(value) },
                                modifier = Modifier.focusKey(memory, "opt/${current.key}/$value").focusProperties { left = memory.requester("set/${current.key}") },
                            )
                        }
                    }
                }
                selected == "update" -> {
                    UpdatePane(updateState, updateNote, onInstall = { app.updates.install() }, onCheck = { app.updates.checkNow() }, memory = memory)
                    Spacer(Modifier.weight(1f))
                }
                selected == "about" -> {
                    AboutPane(session.userName, session.serverUrl, context)
                    Spacer(Modifier.weight(1f))
                }
                else -> {
                    Text("Log Out", color = RoxyColors.onBackground, fontSize = 26.sp, fontWeight = FontWeight.Bold)
                    Text("Signs this TV out of ${session.serverUrl}. Downloads and settings on the TV are kept.", color = RoxyColors.muted, fontSize = 14.sp, lineHeight = 19.sp, modifier = Modifier.padding(top = 6.dp).widthIn(max = 560.dp))
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

/** The update row's page at the right: the state, release notes, and Update / Install / Retry. */
@Composable
internal fun UpdatePane(state: UpdateState, note: String?, onInstall: () -> Unit, onCheck: () -> Unit, memory: FocusMemory) {
    val update = when (state) {
        is UpdateState.Available -> state.update
        is UpdateState.Downloading -> state.update
        is UpdateState.Ready -> state.update
        is UpdateState.Failed -> state.update
        UpdateState.None -> null
    }
    Text("Check for updates", color = RoxyColors.onBackground, fontSize = 26.sp, fontWeight = FontWeight.Bold)
    val line = when (state) {
        is UpdateState.Available -> "Roxy TV ${update!!.versionName} is available. You have ${BuildConfig.VERSION_NAME}."
        is UpdateState.Downloading -> "Downloading Roxy TV ${update!!.versionName}  ·  ${(state.fraction * 100).toInt()}%"
        is UpdateState.Ready -> if (state.installing) "Installing Roxy TV ${update!!.versionName}: Android asks to confirm in a moment." else "Roxy TV ${update!!.versionName} is downloaded. Install asks Android to install it; the first time, it asks to allow installs from Roxy TV."
        is UpdateState.Failed -> "The update failed: ${state.message}"
        UpdateState.None -> note ?: "Builds published on your server install from here. You have ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})."
    }
    // Room for two lines whatever it says: a check changes it ("Up to date" is one line where the words before it were
    // two), and the button under it moved up under the focus (Drew 2026-12-20: "clicking it causes a redraw").
    Text(line, color = RoxyColors.muted, fontSize = 14.sp, lineHeight = 19.sp, minLines = 2, modifier = Modifier.padding(top = 6.dp).widthIn(max = 560.dp).testTag("update-line"))
    if (update != null && update.notes.isNotBlank()) {
        Text("WHAT'S NEW", color = RoxyColors.muted, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp, modifier = Modifier.padding(top = 22.dp, bottom = 4.dp))
        Text(update.notes, color = RoxyColors.onBackground, fontSize = 15.sp, lineHeight = 21.sp, maxLines = 8, overflow = TextOverflow.Ellipsis, modifier = Modifier.widthIn(max = 560.dp))
    }
    Spacer(Modifier.height(22.dp))
    Row {
        when (state) {
            UpdateState.None -> OptionRow("Check now", chosen = false, icon = Icons.Outlined.SystemUpdate, onClick = onCheck, modifier = Modifier.width(300.dp).focusKey(memory, "opt/update/btn").focusProperties { left = memory.requester("update") })
            is UpdateState.Downloading -> OptionRow("Downloading…", chosen = false, icon = Icons.Outlined.SystemUpdate, onClick = {}, modifier = Modifier.width(300.dp).focusKey(memory, "opt/update/btn").focusProperties { left = memory.requester("update") })
            is UpdateState.Ready -> OptionRow(if (state.installing) "Installing…" else "Install", chosen = false, icon = Icons.Outlined.SystemUpdate, onClick = onInstall, modifier = Modifier.width(300.dp).focusKey(memory, "opt/update/btn").focusProperties { left = memory.requester("update") })
            is UpdateState.Failed -> OptionRow("Retry", chosen = false, icon = Icons.Outlined.SystemUpdate, onClick = onInstall, modifier = Modifier.width(300.dp).focusKey(memory, "opt/update/btn").focusProperties { left = memory.requester("update") })
            is UpdateState.Available -> OptionRow("Update to ${update!!.versionName}", chosen = false, icon = Icons.Outlined.SystemUpdate, onClick = onInstall, modifier = Modifier.width(300.dp).focusKey(memory, "opt/update/btn").focusProperties { left = memory.requester("update") })
        }
    }
}

/** Settings > About: this build, the server it is signed in to, and the TV it runs on. */
@Composable
private fun AboutPane(user: String, server: String, context: android.content.Context) {
    val display = remember { DeviceReport.display(context) }
    val resolution = display.removePrefix("display: ").substringBefore(" modes=")
    val hdr = display.substringAfter("hdr=[", "").substringBefore("]").replace(",", ", ").ifEmpty { "None" }
    Text("About", color = RoxyColors.onBackground, fontSize = 26.sp, fontWeight = FontWeight.Bold)
    Spacer(Modifier.height(22.dp))
    AboutLine("Version", "Roxy TV ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})")
    AboutLine("Signed in as", user)
    AboutLine("Server", server.removePrefix("http://").removePrefix("https://"))
    AboutLine("TV", "${Build.MANUFACTURER} ${Build.MODEL}")
    AboutLine("Android", "${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
    if (Build.VERSION.SDK_INT >= 31) AboutLine("Chip", "${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL}")
    AboutLine("Screen", resolution)
    AboutLine("HDR", hdr)
}

@Composable
private fun AboutLine(label: String, value: String) {
    Row(modifier = Modifier.width(560.dp).padding(vertical = 7.dp)) {
        Text(label, color = RoxyColors.muted, fontSize = 16.sp, modifier = Modifier.width(160.dp))
        Text(value, color = RoxyColors.onBackground, fontSize = 16.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun GroupHeading(text: String) {
    Text(text, color = RoxyColors.onBackground, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp, modifier = Modifier.padding(start = RowStart, top = 26.dp, bottom = 4.dp))
}

/**
 * A setting in the panel: just its name. Focus shows its options at the right with the
 * current one ticked, so the value is not repeated here (it squeezed the names: "Subtitle/CC Langu...").
 */
@Composable
private fun SettingRow(s: Setting, selected: Boolean, memory: FocusMemory, onSelect: () -> Unit) {
    val chosen = s.options.firstOrNull { it.first == s.value }?.first ?: s.options.first().first
    PanelRow(label = s.label, value = null, selected = selected, memory = memory, key = "set/${s.key}", right = "opt/${s.key}/$chosen", onFocused = onSelect, onClick = onSelect)
}

/** One line of the panel: the label at the left, the value (muted, or dark on the accent) at the right. */
@Composable
private fun PanelRow(label: String, value: String?, selected: Boolean, memory: FocusMemory, key: String, onFocused: () -> Unit, onClick: () -> Unit, right: String? = null) {
    // Right is explicit: the 2D search lost focus between the panel and the options.
    val mod = Modifier.fillMaxWidth().focusKey(memory, key).focusProperties { this.right = if (right != null) memory.requester(right) else FocusRequester.Cancel }
    TvFocusable(onClick = onClick, modifier = mod, focusedBackground = RoxyColors.accent, onFocused = onFocused) { focused ->
        Row(modifier = Modifier.fillMaxWidth().height(RowHeight).padding(start = RowStart, end = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, color = if (focused) OnAccent else if (selected) RoxyColors.onBackground else RoxyColors.muted, fontSize = 18.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (value != null) Text(value, color = if (focused) OnAccent.copy(alpha = 0.85f) else RoxyColors.muted, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 12.dp).widthIn(max = 110.dp))
        }
    }
}

/** One option at the right: the chosen one reads white with an accent tick. */
@Composable
private fun OptionRow(label: String, chosen: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, icon: androidx.compose.ui.graphics.vector.ImageVector? = null) {
    TvFocusable(onClick = onClick, modifier = modifier.fillMaxWidth(), focusedBackground = RoxyColors.accent) { focused ->
        Row(modifier = Modifier.fillMaxWidth().height(48.dp).padding(start = 16.dp, end = 14.dp), verticalAlignment = Alignment.CenterVertically) {
            if (icon != null) { Icon(icon, contentDescription = null, tint = if (focused) OnAccent else RoxyColors.onBackground, modifier = Modifier.width(22.dp)); Spacer(Modifier.width(12.dp)) }
            Text(label, color = if (focused) OnAccent else if (chosen) RoxyColors.onBackground else RoxyColors.muted, fontSize = 18.sp, fontWeight = if (chosen) FontWeight.SemiBold else FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            if (chosen) Icon(Icons.Filled.Check, contentDescription = "Selected", tint = if (focused) OnAccent else RoxyColors.accent, modifier = Modifier.width(22.dp))
        }
    }
}
