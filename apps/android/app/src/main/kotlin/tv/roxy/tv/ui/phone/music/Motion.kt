package tv.roxy.tv.ui.phone.music

import android.animation.ValueAnimator
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CoroutineScope

/*
 * What the music's pages may move, and when: the decorations (themes, backgrounds,
 * visualisers) stand still with the phone's animations off or Battery Saver on, and what a
 * page looks at again and again stops while the app is not on screen (six-area audit L1, L8).
 */

/** A theme's field is stepped and drawn at most this often (ms): it moves slowly (at 0.4 of real time), and the screen's own rate was 52 frames a second here. */
const val THEME_FRAME_MS = 33L

/** Whether a frame at [now] (ns) is the next to step after one at [last] (0: none yet): about [THEME_FRAME_MS] on, whatever the screen's rate. */
internal fun frameDue(last: Long, now: Long): Boolean = last == 0L || now - last >= THEME_FRAME_MS * 1_000_000 - 4_000_000

/**
 * Whether decorative motion is to stand still: the phone's animations are off (Settings →
 * Accessibility → Remove animations), or Battery Saver is on. Followed while it is on
 * screen: a change made with a page open is seen there (before, the setting was read once
 * a page, and Battery Saver not at all: the themes drew 40 frames a second under it).
 */
@Composable
internal fun rememberAnimationsOff(): Boolean {
    val context = LocalContext.current
    var animationsOff by remember { mutableStateOf(animatorsOff(context)) }
    var saving by remember { mutableStateOf(powerSaving(context)) }
    DisposableEffect(context) {
        val told = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) { saving = powerSaving(context) }
        }
        ContextCompat.registerReceiver(context, told, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        // The animation scale is told as it changes from Android 13; before, it is read again whenever the app comes back.
        val scale = if (Build.VERSION.SDK_INT >= 33) ValueAnimator.DurationScaleChangeListener { animationsOff = it == 0f }.also { ValueAnimator.registerDurationScaleChangeListener(it) } else null
        onDispose {
            context.unregisterReceiver(told)
            if (Build.VERSION.SDK_INT >= 33 && scale != null) ValueAnimator.unregisterDurationScaleChangeListener(scale)
        }
    }
    LifecycleResumeEffect(Unit) {
        animationsOff = animatorsOff(context)
        saving = powerSaving(context)
        onPauseOrDispose { }
    }
    return animationsOff || saving
}

private fun animatorsOff(context: Context): Boolean = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f

private fun powerSaving(context: Context): Boolean = context.applicationContext.getSystemService(PowerManager::class.java)?.isPowerSaveMode == true

/**
 * Runs [block] while the page is started (on screen, or under another app's window), and
 * from its start again each time it is: what a page looks at again and again (where the
 * song is, the music's level) with a delay between. The frame clock stops when the app is
 * in the background and a delay does not: those went on four to ten times a second with
 * the app away (28 wake-ups a second with the open player left behind the launcher).
 */
@Composable
internal fun LaunchedWhileStarted(vararg keys: Any?, block: suspend CoroutineScope.() -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(lifecycle, *keys) { lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED, block) }
}
