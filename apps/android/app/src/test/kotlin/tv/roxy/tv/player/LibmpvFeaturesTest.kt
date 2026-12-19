package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/**
 * The flags of [Libmpv] say what the shipped library holds: read in the AAR itself (as
 * LibmpvPatchTest reads it), both ways. A flag turned on for a library without the thing
 * would leave tracks without sound; a library that has it under a flag still off is a
 * reminder to turn its use on.
 */
class LibmpvFeaturesTest {
    private val aar: File = Regex("""implementation\(files\("(libs/libmpv-roxy-[^"]+\.aar)"\)\)""")
        .find(File("build.gradle.kts").readText())!!.groupValues[1].let(::File)
    private val abis = listOf("arm64-v8a", "armeabi-v7a")

    private fun bytes(entry: String): ByteArray = ZipFile(aar).use { zip -> zip.getInputStream(zip.getEntry(entry)).readBytes() }

    private fun ByteArray.has(words: String): Boolean {
        val want = words.toByteArray(Charsets.US_ASCII)
        return (0..size - want.size).any { i -> want.indices.all { j -> this[i + j] == want[j] } }
    }

    // FFmpeg names each filter it was built with by a line of its own: the limiter's, and
    // the resampler's that libavfilter puts before it (the limiter takes doubles only).
    @Test fun theLimiterFlagSaysWhatTheLibraryHolds() {
        val held = abis.all { abi -> bytes("jni/$abi/libavfilter.so").let { it.has("Audio lookahead limiter.") && it.has("Resample audio data.") } }
        assertEquals("Libmpv.HAS_LIMITER against the AAR's libavfilter.so", held, Libmpv.HAS_LIMITER)
    }
}
