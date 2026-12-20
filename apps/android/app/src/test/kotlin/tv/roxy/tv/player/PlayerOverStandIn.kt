package tv.roxy.tv.player

import android.content.Context
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.os.Looper
import android.view.Surface
import android.view.SurfaceHolder
import androidx.test.core.app.ApplicationProvider
import dev.jdtech.mpv.MPVLib
import org.robolectric.Shadows.shadowOf
import java.io.File

/**
 * A player over the tests' stand-in for libmpv (dev.jdtech.mpv.MPVLib among the tests), for
 * tests of what the player asks of mpv, in which order and from which thread. Robolectric
 * tests only (the player posts to the main thread).
 */
internal class PlayerOverStandIn(options: MpvPlayer.Options = MpvPlayer.Options()) {
    val context: Context = ApplicationProvider.getApplicationContext()
    val player = MpvPlayer(context, options, File(context.cacheDir, "fonts"), 60f)
    val lib: MPVLib = MPVLib.newest()
    val holder: SurfaceHolder = FakeHolder()

    /** Waits until everything asked of mpv has been made, its events heard, and what they posted to the main thread done. */
    fun settle() {
        repeat(3) {
            check(player.settled()) { "the calls into mpv did not finish" }
            if (lib.initialised && !lib.destroyed) lib.settle()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    /** A surface, a file on it, playing. */
    fun playing(url: String = "http://127.0.0.1:9/v1/stream/one?mt=t"): PlayerOverStandIn {
        player.surfaceCreated(holder)
        player.play(url)
        settle()
        return this
    }
}

/** A surface holder with a frame and a surface (Robolectric's own has neither). */
internal class FakeHolder(private val width: Int = 1920, private val height: Int = 1080) : SurfaceHolder {
    private val made by lazy { Surface(SurfaceTexture(1)) }
    override fun getSurface(): Surface = made
    override fun getSurfaceFrame(): Rect = Rect(0, 0, width, height)
    override fun addCallback(callback: SurfaceHolder.Callback?) {}
    override fun removeCallback(callback: SurfaceHolder.Callback?) {}
    override fun isCreating(): Boolean = false
    @Deprecated("Deprecated in Java") override fun setType(type: Int) {}
    override fun setFixedSize(width: Int, height: Int) {}
    override fun setSizeFromLayout() {}
    override fun setFormat(format: Int) {}
    override fun setKeepScreenOn(screenOn: Boolean) {}
    override fun lockCanvas(): android.graphics.Canvas? = null
    override fun lockCanvas(dirty: Rect?): android.graphics.Canvas? = null
    override fun unlockCanvasAndPost(canvas: android.graphics.Canvas?) {}
}
