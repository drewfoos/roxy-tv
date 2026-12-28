package tv.roxy.tv.player

import android.view.KeyEvent
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type

/** What a key event means to a focused button (see [okPress]). */
internal enum class OkPress { Act, Swallow, Pass }

/**
 * OK / Enter on a focused button. A held key repeats its KeyDown many times a second, and
 * acting on each one flipped a switch back and forth, opened a list and picked its first
 * row, or skipped two episodes. Only the first press acts ([repeatCount] 0); the repeats
 * are still taken, so nothing behind the button gets them. Anything else passes.
 */
internal fun okPress(down: Boolean, okKey: Boolean, repeatCount: Int): OkPress = when {
    !down || !okKey -> OkPress.Pass
    repeatCount == 0 -> OkPress.Act
    else -> OkPress.Swallow
}

/** [onClick] on OK / Enter, once per press however long the key is held (see [okPress]). */
internal fun Modifier.onOkPress(onClick: () -> Unit): Modifier = onKeyEvent { ev ->
    when (okPress(ev.type == KeyEventType.KeyDown, ev.key == Key.DirectionCenter || ev.key == Key.Enter, ev.nativeKeyEvent.repeatCount)) {
        OkPress.Act -> { onClick(); true }
        OkPress.Swallow -> true
        OkPress.Pass -> false
    }
}

/**
 * The remote's keys the player acts on once per press: held, their repeats are dropped
 * (Next skipped an episode per repeat, Play/Pause flickered, Back left the player after
 * closing the controls). Rewind, fast-forward and the D-pad are not here: holding them
 * scrubs faster, and the D-pad walks the buttons.
 */
internal fun actsOncePerPress(keyCode: Int): Boolean = when (keyCode) {
    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
    KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PREVIOUS,
    KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_PAGE_DOWN,
    KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_I, KeyEvent.KEYCODE_CAPTIONS,
    KeyEvent.KEYCODE_MEDIA_AUDIO_TRACK, KeyEvent.KEYCODE_A, KeyEvent.KEYCODE_BACK -> true
    else -> false
}

/** True when the activity should drop this key-down: a repeat of a key that acts once per press. */
internal fun dropsRepeat(keyCode: Int, repeatCount: Int): Boolean = repeatCount > 0 && actsOncePerPress(keyCode)

/**
 * Whether the remote's key still means something over a refused video ([RefusedPanel]): play
 * asks again, stop and the next episode go, and the stats overlay is for exactly this. There
 * is nothing to rewind, no list to open and no chapter: those moved a video that was not
 * there (a conversion was asked for again behind the panel, and "Try again" had nothing
 * left to try) or opened a list nobody saw. The D-pad, OK and Back are the panel's.
 */
internal fun actsOverRefusal(keyCode: Int): Boolean = when (keyCode) {
    KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_SPACE, KeyEvent.KEYCODE_MEDIA_PLAY,
    KeyEvent.KEYCODE_MEDIA_STOP, KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_I -> true
    else -> false
}

/** What Back does in the player (see [backStep]). */
internal enum class BackStep { SheetUp, CloseSheet, CancelScrub, PutCardAway, HideControls, PutSkipAway, Leave }

/**
 * Back goes up one level: a list (Audio, Subtitles...) back to Settings, Settings closed,
 * then a scrub given up (the video goes on from where it stood), then the next episode's card
 * or the controls away (never both on the screen), then a Skip button that stands there by
 * itself, and only then out of the player: "no, thanks" to the card or to Skip closed the
 * video. The Back key and the system's
 * back callback both ask this, so they cannot disagree. Over a video that was [refused] the
 * controls are not drawn, whatever is counted as up: the first Back leaves.
 */
internal fun backStep(sheet: Sheet, controlsVisible: Boolean, refused: Boolean = false, scrubbing: Boolean = false, cardUp: Boolean = false, skipUp: Boolean = false): BackStep = when {
    refused -> BackStep.Leave
    sheet == Sheet.Settings -> BackStep.CloseSheet
    sheet != Sheet.None -> BackStep.SheetUp
    scrubbing -> BackStep.CancelScrub
    cardUp -> BackStep.PutCardAway
    controlsVisible -> BackStep.HideControls
    skipUp -> BackStep.PutSkipAway
    else -> BackStep.Leave
}
