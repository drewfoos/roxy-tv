package tv.roxy.tv.shots

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Roxy's one-colour mark (the car's media card, the music's notification), large and at its own size, on dark and light. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h300dp-port-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class MarkShot {
    @get:Rule val compose = createComposeRule()
    @Before fun only() = assumeTrue("set ROXY_SHOTS=1 to draw screens", System.getenv("ROXY_SHOTS") == "1")

    @Test fun roxyMark() {
        compose.setContent {
            Row(Modifier.background(Color(0xFF202124)).padding(16.dp)) {
                Image(painterResource(tv.roxy.tv.R.drawable.ic_roxy_mark), null, Modifier.size(120.dp))
                Box(Modifier.padding(16.dp)) { Image(painterResource(tv.roxy.tv.R.drawable.ic_roxy_mark), null, Modifier.size(24.dp)) }
                Box(Modifier.background(Color.White).padding(16.dp)) { Image(painterResource(tv.roxy.tv.R.drawable.ic_roxy_mark), null, Modifier.size(48.dp), colorFilter = ColorFilter.tint(Color(0xFF3EA6FF))) }
            }
        }
        compose.waitForIdle()
        val dir = File(System.getProperty("user.dir"), "build/shots").apply { mkdirs() }
        File(dir, "roxy-mark.png").outputStream().use { compose.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}
