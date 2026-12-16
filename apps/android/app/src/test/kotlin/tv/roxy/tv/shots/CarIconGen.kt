package tv.roxy.tv.shots

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.core.content.ContextCompat
import androidx.test.core.app.ApplicationProvider
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Draws the app's own icon (the adaptive launcher icon: its dark field and the coloured hat) as the plain pictures a
 * car's screen shows for the app, at each density, into res/mipmap-*dpi/ic_car_launcher.png. Android Auto showed the
 * one-colour mark white where the other apps' coloured icons stand (YouTube Music's is a picture like these).
 * ROXY_GEN_CAR_ICON=1 ./gradlew :app:testDebugUnitTest --tests '*CarIconGen*' after a change of the launcher icon.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CarIconGen {
    @Test fun carLauncherIcons() {
        assumeTrue("set ROXY_GEN_CAR_ICON=1 to draw the car's icons", System.getenv("ROXY_GEN_CAR_ICON") == "1")
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val icon = ContextCompat.getDrawable(context, tv.roxy.tv.R.mipmap.ic_launcher)!!
        val res = File(System.getProperty("user.dir"), "src/main/res")
        for ((dpi, px) in listOf("mdpi" to 48, "hdpi" to 72, "xhdpi" to 96, "xxhdpi" to 144, "xxxhdpi" to 192)) {
            val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
            icon.setBounds(0, 0, px, px)
            icon.draw(Canvas(bmp))
            val dir = File(res, "mipmap-$dpi").apply { mkdirs() }
            File(dir, "ic_car_launcher.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
    }
}
