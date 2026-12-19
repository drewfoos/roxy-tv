package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.zip.ZipFile

/**
 * The libmpv the app ships carries Roxy's patches (tools/libmpv-patches), and the app uses
 * what they add as they expect. Checked in the built library and in the source, because a
 * rebuild that leaves a patch out looks the same to every other test: the player needs a
 * real device to run.
 */
class LibmpvPatchTest {
    private val aar: File = Regex("""implementation\(files\("(libs/libmpv-roxy-[^"]+\.aar)"\)\)""")
        .find(File("build.gradle.kts").readText())!!.groupValues[1].let(::File)
    private val abis = listOf("arm64-v8a", "armeabi-v7a")
    private val player = File("src/main/kotlin/tv/roxy/tv/player")

    private fun bytes(entry: String): ByteArray = ZipFile(aar).use { zip -> zip.getInputStream(zip.getEntry(entry)).readBytes() }

    private fun ByteArray.has(words: String): Boolean {
        val want = words.toByteArray(Charsets.US_ASCII)
        return (0..size - want.size).any { i -> want.indices.all { j -> this[i + j] == want[j] } }
    }

    // ffmpeg/0001: the decoder told mpv to send more after the last packet when the TV's HEVC
    // decoder reported a format change with the last frame of an HDR film. mpv has nothing
    // more to send and waited for ever: the picture never ended, the film never closed, and
    // a seek into its last seconds spun for good (0.6.55, the film's last 16 s).
    @Test fun theDecoderEndsItsStreamOnBothProcessorTypes() {
        val patched = abis.filter { bytes("jni/$it/libavcodec.so").has("The codec did not end its stream within") }
        assertEquals("libavcodec.so with the end-of-stream patch", abis, patched)
    }

    // mpv/0001 and wrapper.patch: mpv draws its own subtitles on a second surface while the
    // decoder fills the video's (native HDR). Without them a native-HDR picture has none.
    @Test fun mpvDrawsItsSubtitlesOnASecondSurface() {
        assertEquals("libmpv.so with the option", abis, abis.filter { bytes("jni/$it/libmpv.so").has("android-osd-wid") })
        assertEquals("libplayer.so hands the surface over", abis, abis.filter { bytes("jni/$it/libplayer.so").has("nativeAttachOsdSurface") })
        val jar = File.createTempFile("classes", ".jar").apply { deleteOnExit(); writeBytes(bytes("classes.jar")) }
        val lib = ZipFile(jar).use { it.getInputStream(it.getEntry("dev/jdtech/mpv/MPVLib.class")).readBytes() }
        assertTrue("MPVLib.attachOsdSurface", lib.has("attachOsdSurface"))
        assertTrue("MPVLib.detachOsdSurface", lib.has("detachOsdSurface"))
    }

    // recipe.patch, FFmpeg's options: the build this one starts from turns every muxer off,
    // and mpv wraps AC3 and DTS for a soundbar with FFmpeg's S/PDIF muxer. Without it
    // passthrough fails before a sound output is opened and says nothing: no sound, and a
    // start that never ends (every library up to p4; found on 2026-12-07).
    @Test fun ffmpegCanWrapSoundForASoundbar() {
        val muxer = "IEC 61937 (used on S/PDIF - IEC958)"
        assertEquals("libavformat.so with the S/PDIF muxer", abis, abis.filter { bytes("jni/$it/libavformat.so").has(muxer) })
        assertTrue("the recipe asks for it", File("../tools/libmpv-patches/recipe.patch").readText().contains("+\t--enable-muxer=spdif"))
    }

    // recipe.patch, FFmpeg's options: the AC-3 encoder, for surround in a format a soundbar
    // on HDMI ARC does not take. Decoded, it arrives there as stereo; mpv's lavcac3enc
    // filter encodes it to Dolby Digital with this encoder. Without it the filter cannot be
    // made and such a file plays with no sound until the watch gives the way up.
    @Test fun ffmpegCanEncodeDolbyDigital() {
        assertEquals("libavcodec.so with the AC-3 encoder", abis, abis.filter { bytes("jni/$it/libavcodec.so").has("AC-3 Encoder") })
        assertEquals("libmpv.so with the filter that uses it", abis, abis.filter { bytes("jni/$it/libmpv.so").has("lavcac3enc") })
        assertTrue("the recipe asks for it", File("../tools/libmpv-patches/recipe.patch").readText().contains("+\t--enable-encoder=ac3"))
        assertTrue("the app's filter names it", File(player, "SoundWay.kt").readText().contains("\"lavcac3enc=tospdif=yes:bitrate=640:minch=3\""))
    }

    // recipe.patch, FFmpeg's options: a 7.1 track folded to 5.1 (for the Dolby Digital
    // encoder, or an output that takes six channels) went over full scale (+3.6 dBFS from a
    // -1 dBFS tone in phase on the back and side channels); the app holds the fold under
    // -1 dBFS with FFmpeg's limiter (Sound.foldFilter), which libavfilter feeds through its
    // resampler (the limiter takes doubles only). Whether the app uses them is
    // Libmpv.HAS_LIMITER, held to the AAR by LibmpvFeaturesTest.
    @Test fun ffmpegCanHoldAFoldUnderFullScale() {
        assertEquals("libavfilter.so with the limiter", abis, abis.filter { bytes("jni/$it/libavfilter.so").has("Audio lookahead limiter.") })
        assertEquals("libavfilter.so with the resampler", abis, abis.filter { bytes("jni/$it/libavfilter.so").has("Resample audio data.") })
        assertTrue("the recipe asks for them", File("../tools/libmpv-patches/recipe.patch").readText().contains("+\t--enable-filter=alimiter,aresample"))
    }

    // mpv/0002: a television whose audio system has no output for IEC 61937 (the only form
    // mpv's Android sound output knew) but has them for Dolby Digital and DTS frames as they
    // are. The output takes the frames out of their bursts again and writes them to a track
    // of the format's own encoding. Without it nothing reaches such a television's soundbar
    // untouched.
    @Test fun theSoundOutputCanSendFramesAsTheyAre() {
        assertEquals("libmpv.so with the option", abis, abis.filter { bytes("jni/$it/libmpv.so").has("raw-passthrough") })
        val mpv = File(player, "MpvPlayer.kt").readText()
        assertTrue("the player asks for it by the option's name", mpv.contains("opt(\"audiotrack-raw-passthrough\", \"yes\")"))
    }

    // mpv/0003: after a seek, an intro skip or a chapter jump, surround encoded to Dolby
    // Digital began with 5.3 ms of the old place at full level, a pop on the soundbar (the
    // encoder kept the end of the last frame for the overlap of its next transform; Kodi
    // 33e6815920 opens a new one at every flush for the same pop). The filter's reset now
    // makes the next frame open a new encoder. What the sound is after a seek is checked
    // by tools/libmpv-check/run.sh encoder (a desktop mpv with the patches).
    @Test fun theDolbyDigitalEncoderStartsAfreshAfterASeek() {
        assertEquals("libmpv.so with the reset", abis, abis.filter { bytes("jni/$it/libmpv.so").has("the next frame opens a new encoder") })
        val patch = File("../tools/libmpv-patches/mpv/0003-lavcac3enc-fresh-encoder.patch").readText()
        assertTrue("the reset forgets the format the encoder was opened for", patch.contains("+    mp_aframe_reset(s->cur_format);"))
    }

    // mpv/0004: the Android sound output could not pause, so mpv paused it by a reset:
    // pause() then flush() threw away what was queued (up to 0.4 s of Dolby or DTS) and the
    // soundbar lost the stream at every pause. AudioTrack.pause() keeps it and play() goes
    // on with it (its documented contract; mpv's AAudio output and Kodi pause so). What it
    // keeps across a pause, and what a seek still throws away, is checked by
    // tools/libmpv-check/run.sh audiotrack against a stand-in AudioTrack.
    @Test fun aPauseKeepsTheSoundThatWasQueued() {
        assertEquals("libmpv.so pauses its AudioTrack", abis, abis.filter { bytes("jni/$it/libmpv.so").has("AudioTrack does not exist to pause!") })
        val patch = File("../tools/libmpv-patches/mpv/0004-audiotrack-pause-keeps-the-queue.patch").readText()
        assertTrue("the output has set_pause", patch.contains("+    .set_pause = set_pause,"))
        assertTrue("a pause keeps by default", patch.contains("+enum { PAUSE_KEEP, PAUSE_FLUSH };"))
        val mpv = File(player, "MpvPlayer.kt").readText()
        assertTrue("the bench switch back to a flush", mpv.contains("sysprop(\"debug.roxy.aopause\")?.let { opt(\"audiotrack-pause\", it) }"))
    }

    // mpv/0005: a passed through stream's delay was what was written ahead of the playback
    // head, which moves when the audio system takes a frame, not when it is heard: the
    // latency below the track (HAL, HDMI, ARC) was never counted and the sound came late by
    // it. Counted by getLatency() less the track's own buffer (Kodi 9d16291f15) or by
    // getTimestamp(), behind a bench switch (debug.roxy.ptdelay) until it is measured on the
    // TV; today's way stays the default.
    @Test fun theLatencyBelowAPassthroughTrackCanBeCounted() {
        assertEquals("libmpv.so with the option", abis, abis.filter { bytes("jni/$it/libmpv.so").has("passthrough-delay") })
        val patch = File("../tools/libmpv-patches/mpv/0005-audiotrack-passthrough-delay.patch").readText()
        assertTrue("today's way is the default", patch.contains("+enum { PT_DELAY_HEAD, PT_DELAY_LATENCY, PT_DELAY_TIMESTAMP };"))
        val mpv = File(player, "MpvPlayer.kt").readText()
        assertTrue("the bench switch", mpv.contains("sysprop(\"debug.roxy.ptdelay\")?.let { opt(\"audiotrack-passthrough-delay\", it) }"))
    }

    // mpv/0006: a sound track that died (ERROR_DEAD_OBJECT: the soundbar switched off and
    // on under a film, or the audio server restarted) was made again but never started, so
    // the sound stayed off until a pause or a seek (Kodi #31292, also in mpv upstream). It
    // plays on by itself when the player was playing. What it does is checked against a
    // stand-in AudioTrack by tools/libmpv-check/run.sh audiotrack dead.
    @Test fun aSoundTrackThatDiedPlaysOnByItself() {
        assertEquals("libmpv.so starts the track it made again", abis,
            abis.filter { bytes("jni/$it/libmpv.so").has("The AudioTrack was made again and plays on.") })
        val patch = File("../tools/libmpv-patches/mpv/0006-audiotrack-dead-track-plays-on.patch").readText()
        assertTrue("only when the old one was playing",
            patch.contains("+    bool playing = MP_JNI_CALL_INT(p->audiotrack, AudioTrack.getPlayState) == AudioTrack.PLAYSTATE_PLAYING;"))
    }

    // mpv/0007: a frame whose subtitles need a texture over the GPU's limit shows none of
    // them (Kodi #31201). After one, mpv laid every later frame out as wide and drew none of
    // those either; a frame over what an image may be went with no word, also on the
    // native-HDR subtitle surface. Each frame is laid out from its own size, and a frame not
    // drawn is said, with the size and the limit; the GL limit is logged at verbose level
    // (the stats overlay), so the TV's can be read. Checked by run.sh subtitles.
    @Test fun subtitlesTooLargeForTheGpuAreSaidAndTakeNoLaterOnesWithThem() {
        for (words in listOf("Subtitles of a frame not drawn: they need a", "Subtitles of a frame not drawn: their images need a",
            "Subtitles of a frame not drawn on the subtitle surface", "(GL_MAX_TEXTURE_SIZE)")) {
            assertEquals("libmpv.so says \"$words\"", abis, abis.filter { bytes("jni/$it/libmpv.so").has(words) })
        }
        val patch = File("../tools/libmpv-patches/mpv/0007-sub-atlas-shrinks-and-says-what-it-drops.patch").readText()
        assertTrue("each frame is laid out from its own size", patch.contains("+    p->packer->w = p->packer->h = 0;"))
    }

    // The surface is the page's: mpv must have let go of it before it is destroyed, also
    // when the player goes first (its teardown runs on another thread).
    @Test fun theSubtitleSurfaceIsLetGoBeforeItIsDestroyed() {
        val mpv = File(player, "MpvPlayer.kt").readText()
        val destroy = mpv.substring(mpv.indexOf("    fun destroy() {"))
        val detach = destroy.indexOf("mpv.detachOsdSurface()")
        assertTrue("destroy() lets the surface go before it marks the player destroyed", detach in 0 until destroy.indexOf("destroyed = true"))
        assertTrue("the surface's own end lets it go",
            mpv.contains("override fun surfaceDestroyed(holder: SurfaceHolder) {\n            if (!destroyed) mpv.detachOsdSurface()"))
        assertTrue("the page gives mpv the surface it lays over a native-HDR picture",
            File(player, "PlayerSurface.kt").readText().contains("holder.addCallback(player.subtitleSurface)"))
    }

    // One player: the subtitles of a native-HDR picture were a second mpv's until 0.6.56.
    @Test fun thePlayerIsTheOnlyMpv() {
        val made = File("src/main/kotlin").walkTopDown().filter { it.extension == "kt" }
            .flatMap { f -> Regex("""MPVLib\.create\(""").findAll(f.readText()).map { f.name } }.toList()
        assertEquals(listOf("MpvPlayer.kt"), made)
    }

    @Test fun everyPatchInTheToolsFolderIsNamedHere() {
        val patches = File("../tools/libmpv-patches").walkTopDown().filter { it.extension == "patch" }.map { it.name }.toSet()
        // A new patch gets a check of its own above, then its name here.
        assertEquals(setOf("recipe.patch", "wrapper.patch", "0001-mediacodec-end-of-stream.patch", "0001-mediacodec-embed-subtitle-surface.patch",
            "0002-audiotrack-raw-passthrough.patch", "0003-lavcac3enc-fresh-encoder.patch", "0004-audiotrack-pause-keeps-the-queue.patch",
            "0005-audiotrack-passthrough-delay.patch", "0006-audiotrack-dead-track-plays-on.patch",
            "0007-sub-atlas-shrinks-and-says-what-it-drops.patch"), patches)
    }
}
