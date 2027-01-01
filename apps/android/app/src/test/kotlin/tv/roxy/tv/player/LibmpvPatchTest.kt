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

    // ffmpeg/0002 (decoding audit H1, H2, 2026-12-20): a codec that took no input and gave no
    // output kept mpv's core in FFmpeg's feed loop for good (the call never came back, the
    // player was never destroyed); it is given up after 5 s, so mpv's next way of decoding
    // takes over. And before a codec's first frame the loop waits for input room instead of
    // asking both ports again at once (a core pinned from every start and seek).
    @Test fun aCodecThatStopsIsGivenUpOn() {
        val patched = abis.filter { bytes("jni/$it/libavcodec.so").has("The codec took no input and gave no output for") }
        assertEquals("libavcodec.so with the feed loop's deadline", abis, patched)
        val patch = File("../tools/libmpv-patches/ffmpeg/0002-mediacodec-feed-loop-deadline.patch").readText()
        assertTrue("5 s", patch.contains("+#define STALL_GIVE_UP_US 5000000"))
        assertTrue("until a flush", patch.contains("+    s->stalled = 0;\n     ff_mediacodec_dec_flush(avctx, s->ctx);"))
        assertTrue("the wait for input room before the first frame", patch.contains("+                    input_wait = s->ctx->output_buffer_count ? 0 : INPUT_ROOM_WAIT_US;"))
    }

    // mpv/0012 (timing audit T1, T3, 2026-12-20): an AudioTrack's timestamps are compared on
    // their own clock (CLOCK_MONOTONIC; mpv's is MONOTONIC_RAW), and until a PCM track gives
    // one, its buffer is counted once. Measured on the TV before it: after every seek the
    // first picture came 140-155 ms late and a frame was held 6 refreshes 0.4 s on.
    @Test fun theSoundsDelayIsCountedOnTheTimestampsClockAndTheBufferOnce() {
        assertEquals("libmpv.so with the fallback", abis, abis.filter { bytes("jni/$it/libmpv.so").has("Until a timestamp:") })
        assertEquals("libmpv.so with the clocks apart", abis, abis.filter { bytes("jni/$it/libmpv.so").has("Timestamps: their clock is") })
        val patch = File("../tools/libmpv-patches/mpv/0012-audiotrack-timestamps-on-their-own-clock-and-no-buffer-twice.patch").readText()
        assertTrue("the buffer taken off getLatency()", patch.contains("+        double below = latency / 1000.0 - frames / (double)p->samplerate;"))
        assertTrue("and used until a timestamp", patch.contains("+        delay += pcm_below(ao);"))
        assertTrue("the head read on the timestamps' clock", patch.contains("+    int64_t now = stamp_now_ns();"))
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

    // libass/0001 and mpv/0008: libass lays every event of a frame out again each time it is
    // asked, also when nothing of it can have changed, and mpv asked it for every picture,
    // on the thread that shows the picture (with frames blended to the display's rate: at
    // every refresh). A sign of 5,234 still pieces took the TV's processor 125 ms a frame:
    // 46 holds of 7 or 8 refreshes in 40 s of My Dress-Up Darling S01E02, none with the
    // patches. libass now says for which times the frame it rendered holds (every event's
    // start and end, and every value it read off the time, narrows them), and mpv hands that
    // frame out again inside them. Checked by tools/libmpv-check/run.sh subtime; the range
    // itself against every frame of ten of the library's heaviest tracks (270,000 frames,
    // none differed).
    @Test fun aFrameOfSubtitlesThatStandsIsRenderedOnce() {
        assertEquals("libmpv.so's libass says how long a frame holds", abis,
            abis.filter { bytes("jni/$it/libmpv.so").has("ass_frame_static_range") })
        assertEquals("libmpv.so keeps a frame that stands", abis,
            abis.filter { bytes("jni/$it/libmpv.so").has("the others stood as the one before them") })
        assertEquals("libmpv.so with the switch", abis, abis.filter { bytes("jni/$it/libmpv.so").has("sub-ass-hold-frames") })
        val libass = File("../tools/libmpv-patches/libass/0003-frame-static-range-per-event.patch").readText()
        // Every place libass reads the frame's time: a new one would have to narrow the range too.
        for (site in listOf("ass_event_ramp(state, t, (long long) t1 + 1, t2);", "ass_event_ramp(state, t, t1, t2);",
            "ass_event_ramp(state, tm_current, tm_start, tm_end);", "// (the frame's static range) as interpolate_alpha() goes")) {
            assertTrue("libass narrows the range at: $site", libass.contains(site))
        }
        assertTrue("a banner moves with the time",
            libass.contains("+        ass_event_moves(state);\n         state->evt_type |= EVENT_HSCROLL;"))
        assertTrue("so does a scroll up or down", libass.contains("+        ass_event_moves(state);\n         if (v[0] < v[1]) {"))
        // Events are rendered on several threads at once (libass/0002): each keeps its own range
        // in its render context, and the frame's is narrowed by every event's once they are done.
        assertTrue("an event's range is its own", libass.contains("+    ass_range_narrow(&state->static_from, &state->static_until, from, until);"))
        assertTrue("and the frame's is narrowed by each",
            libass.contains("+    for (int i = 0; i < cnt; i++)\n+        ass_frame_holds(priv, priv->eimg[i].static_from, priv->eimg[i].static_until);"))
        val mpv = File(player, "MpvPlayer.kt").readText()
        assertTrue("the bench switch back to a render for every frame",
            mpv.contains("sysprop(\"debug.roxy.subhold\")?.let { opt(\"sub-ass-hold-frames\", it) }"))
    }

    // mpv/0009: a frame of styled subtitles can take longer than a picture is on show (the
    // TV: half a second for the first frame of that sign and for each frame it moved in,
    // more for karaoke), and it was rendered by the thread that shows the picture, under a
    // lock the player's core takes for every picture: the picture stood and the sound ran
    // dry. A thread of the decoder's own now renders the frames, ahead where it can (the
    // next picture's, and the next change of the lines up to five seconds before it is
    // due); a picture that is playing waits 6 ms for a frame that is not ready and then
    // shows the newest one from before its time while none of its lines has ended, or none;
    // a picture that stands (paused, a screenshot) waits as before. Checked by
    // tools/libmpv-check/run.sh subtime, where every picture also has to be the same as
    // the old way.
    @Test fun thePictureDoesNotWaitForItsSubtitles() {
        assertEquals("libmpv.so renders subtitle frames apart", abis,
            abis.filter { bytes("jni/$it/libmpv.so").has("Subtitle frames are rendered apart from the picture.") })
        assertEquals("libmpv.so with the switch", abis, abis.filter { bytes("jni/$it/libmpv.so").has("sub-render-ahead") })
        val patch = File("../tools/libmpv-patches/mpv/0009-sub-frames-rendered-apart-from-the-picture.patch").readText()
        assertTrue("only a picture that is playing does not wait", patch.contains("+        if (!frame->still)\n+            osd_flags |= OSD_DRAW_SUB_LATE;"))
        assertTrue("how long it waits", patch.contains("+#define LATE_WAIT_NS MP_TIME_MS_TO_NS(6)"))
        assertTrue("late subtitles never show a line that is over", patch.contains("+                o->time <= time && time < o->range.first_end &&"))
        assertTrue("the core reads its packets when the lock is free", patch.contains("+        if (mp_mutex_trylock(&sub->lock)) {"))
        val mpv = File(player, "MpvPlayer.kt").readText()
        assertTrue("the bench switch back to the picture's thread",
            mpv.contains("sysprop(\"debug.roxy.subahead\")?.let { opt(\"sub-render-ahead\", it) }"))
    }

    // mpv/0010: a VO draws libass's images one by one at every refresh. A sign traced as
    // 1,515 drawings (You and I Are Polar Opposites S01E02, 9:47) was 40 million pixels of
    // them, in an 8192 x 8192 atlas uploaded and blended by the thread that shows the
    // picture: the TV drew ten pictures a second while it was up, and the app grew by 130 MB.
    // A frame whose images are together more than 2.5 times the picture's size (ten times
    // for one that moves) is drawn into one picture by the subtitles' own thread, summed
    // with 16 bits a channel so that faint layers are kept as the GPU keeps them, and the VO
    // draws that. Checked by tools/libmpv-check/run.sh subflat (also that it looks the same).
    @Test fun aFrameOfSubtitlesManyTimesThePicturesSizeIsDrawnIntoOnePicture() {
        assertEquals("libmpv.so draws such frames into one picture", abis,
            abis.filter { bytes("jni/$it/libmpv.so").has("such frames are drawn into one picture") })
        assertEquals("libmpv.so with the switch", abis, abis.filter { bytes("jni/$it/libmpv.so").has("sub-ass-flatten") })
        val patch = File("../tools/libmpv-patches/mpv/0010-sub-ass-large-frames-drawn-into-one-picture.patch").readText()
        assertTrue("from 2.5 times the picture's size", patch.contains("+        .sub_ass_flatten = 2.5,"))
        assertTrue("a frame that moves from four times that", patch.contains("+#define FLATTEN_MOVING 4"))
        assertTrue("summed with 16 bits a channel", patch.contains("+        dst[3] = div65535(65535u * aa + dst[3] * rest + 32767);"))
        assertTrue("the colours go by the video's matrix as the images' own do",
            patch.contains("+    if (priv->recolor)\n+        mangle_colors(sd, parts);"))
        val mpv = File(player, "MpvPlayer.kt").readText()
        assertTrue("the bench switch back to the images one by one",
            mpv.contains("sysprop(\"debug.roxy.subflat\")?.let { opt(\"sub-ass-flatten\", it) }"))
    }

    // mpv/0011: the GPU's texture for subtitles only grew, so after one large frame it stayed
    // that large for as long as the player lived: 64 MB through every later episode of a
    // sitting (Kodi audit 2026-12-19, stability 3). One over 1 MiB is let go at a seek and
    // at a new file. Checked by tools/libmpv-check/run.sh subflat.
    @Test fun theGpusSubtitleTextureIsLetGoAtANewFile() {
        assertEquals("libmpv.so frees it", abis, abis.filter { bytes("jni/$it/libmpv.so").has("freed at a reset.") })
        val patch = File("../tools/libmpv-patches/mpv/0011-osd-texture-freed-at-a-reset.patch").readText()
        assertTrue("at the VO's reset", patch.contains("+    if (p->osd)\n+        mpgl_osd_reset(p->osd);"))
        assertTrue("only a large one", patch.contains("+        if (bytes <= (1 << 20))\n+            continue;"))
    }

    // libass/0001-0002 and mpv/0015 (libass audit S2, S3, S7, 2026-12-20): libass is upstream's
    // since 0.17.5 (a drawing coordinate that overflowed int32 math, two double frees; the
    // cache's buckets a power of two, so no 64-bit division for every lookup on the TV's 32-bit
    // processor) with the threads of libass PR #793 and the rest of the libass the web already
    // runs (jassub's; tags' numbers read without strtoll()), built with its threads;
    // mpv asks for one a core, at most four. A heavy frame 2 to 3 times as fast on four, every
    // image the same (tools/libmpv-check/run.sh subhash, and 70 of the library's tracks whole).
    @Test fun libassRendersAFramesEventsOnThreads() {
        val upstream = File("../tools/libmpv-patches/libass/0001-upstream-master-since-0.17.5.patch").readText()
        assertTrue("the double free when HarfBuzz cannot make a blob", upstream.contains("+  // HarfBuzz frees buf itself if the blob cannot be created"))
        assertTrue("the buckets a power of two", upstream.contains("+#define CACHE_BUCKETS 0x10000"))
        val threads = File("../tools/libmpv-patches/libass/0002-threads-as-the-webs-libass.patch").readText()
        assertTrue("ass_set_threads", threads.contains("+unsigned ass_set_threads(ASS_Renderer *priv, unsigned threads);"))
        assertTrue("numbers without strtoll()", threads.contains("-    long long temp_res = strtoll(*p, p, base);"))
        val recipe = File("../tools/libmpv-patches/recipe.patch").readText()
        assertTrue("libass built with its threads", recipe.contains("+\t--enable-libunibreak --enable-fontconfig --enable-pthreads"))
        // libass/0004: a glyph from a fallback face added under the font's lock, whose HarfBuzz
        // font reads its tables through a callback that locks the font again (HarfBuzz 15):
        // with a plain mutex the subtitles' thread waited for itself for good (on the TV, the
        // first test build froze at the first seek into a frame that needed a fallback glyph).
        val lock = File("../tools/libmpv-patches/libass/0004-font-lock-taken-again.patch").readText()
        assertTrue("the font's lock is recursive", lock.contains("+    int recursive = pthread_mutexattr_settype(&attr, PTHREAD_MUTEX_RECURSIVE);"))
        assertEquals("libmpv.so's libass has threads", abis, abis.filter { bytes("jni/$it/libmpv.so").has("Thread startup failure") })
        assertEquals("libmpv.so asks for them", abis,
            abis.filter { bytes("jni/$it/libmpv.so").has("libass renders a frame's events on %u threads.") })
        val mpv = File("../tools/libmpv-patches/mpv/0015-sub-ass-threads.patch").readText()
        assertTrue("one a core, at most four", mpv.contains("+            threads = MPCLAMP(av_cpu_count(), 1, 4);"))
        assertTrue("the OSD on one", mpv.contains("+    ass_set_threads(ass->render, 1);"))
        val player = File(player, "MpvPlayer.kt").readText()
        assertTrue("the bench switch", player.contains("sysprop(\"debug.roxy.subthreads\")?.let { opt(\"sub-ass-threads\", it) }"))
    }

    // mpv/0013 (libass audit S1, 2026-12-20): after a frame that moves (karaoke, \move, \t, a
    // fade), the frame at the next change of the lines was rendered one picture ahead at most;
    // when it was late, every frame kept from before held the line that ended there, so the late
    // rule showed nothing at all: the lines that went on across the change were taken off the
    // screen until it was rendered (on the TV ~100 ms, 116 times in one karaoke opening). The
    // change's frame is rendered ahead for the change's own time, also before a frame the VO
    // asked for and would show late anyway. Checked by tools/libmpv-check/run.sh subtime (7).
    @Test fun aChangeOfLinesAfterAFrameThatMovesIsRenderedAhead() {
        assertEquals("libmpv.so counts them", abis,
            abis.filter { bytes("jni/$it/libmpv.so").has("of them at a change of lines after a frame that moves") })
        val patch = File("../tools/libmpv-patches/mpv/0013-sub-change-rendered-ahead-after-a-moving-frame.patch").readText()
        assertTrue("a moving frame is followed to its next change", patch.contains("+        if (time != f->range.next_change)\n+            return change_ahead(sub, f, pts);"))
        assertTrue("before a frame the VO would show late", patch.contains("+        if (sub->done_seq < sub->want_seq && sub->want_late &&"))
    }

    // mpv/0017 (Drew 2026-12-21: "I had subtitles flicker on my dress up darling"): a sign that
    // moves is often written as new lines for every picture, each one picture long. Every line
    // of a frame of it is over at the next picture, so where a frame took longer than a picture
    // to render the late rule had nothing it could show: the whole of the subtitles, the dialogue
    // under the sign included, was gone while the sign was up, or went on and off. The newest
    // frame now stands in while other lines go on or follow without a gap, and nothing does
    // when the last line is over. Checked by tools/libmpv-check/run.sh subtime (9).
    @Test fun aFrameStandsInForALateOneWhileLinesFollow() {
        assertEquals("libmpv.so counts them", abis,
            abis.filter { bytes("jni/$it/libmpv.so").has("frame whose lines were over stood in, others following them.") })
        val patch = File("../tools/libmpv-patches/mpv/0017-sub-a-frame-stands-in-for-a-late-one-while-lines-follow.patch").readText()
        assertTrue("while lines follow", patch.contains("+                (time < o->range.first_end || time < o->range.lines_until) &&"))
        assertTrue("without a gap", patch.contains("+            if (ev->Start <= until && ev->Start + ev->Duration > until) {"))
        assertTrue("a line that comes in later follows too", patch.contains("+        if (start <= f->range.lines_until && end > f->range.lines_until)"))
    }

    // mpv/0018 (Drew 2026-12-22, the same show looked through sign by sign): the frames kept
    // from before the picture counted against what may be rendered ahead. After a sign as large
    // as the picture that moved, they filled it, nothing was rendered ahead any more, and the
    // sign after it was begun when it was due: an opening's title cards came 125 to 210 ms
    // late in every episode. A frame the picture has passed is let go, but for the one on show
    // and the one that would stand in. Checked by tools/libmpv-check/run.sh subtime (10).
    @Test fun framesThePictureHasPassedMakeRoomForTheNext() {
        assertEquals("libmpv.so counts them", abis,
            abis.filter { bytes("jni/$it/libmpv.so").has("the picture had passed made room for one ahead.") })
        val patch = File("../tools/libmpv-patches/mpv/0018-sub-frames-the-picture-has-passed-make-room.patch").readText()
        assertTrue("before what is kept is counted", patch.contains("+    drop_passed(sub);\n+    if (kept_bytes(sub) > AHEAD_BYTES)"))
        assertTrue("never the one on show, nor the one that would stand in",
            patch.contains("+        if (f->used && f->time <= sub->cur_time && f != shown && f != newest) {"))
    }

    // mpv/0019 (the same look through that show): a player started in the middle took 500 lines
    // at most that began before the place and are still on screen there. A magazine cover
    // typeset out of more pieces lost the rest of them, and the lines after them, after a skip
    // or a resume into it. Checked by tools/libmpv-check/run.sh subtime (11).
    @Test fun everyLineOnScreenIsThereAfterASeek() {
        assertEquals("libmpv.so says it when lines are left out", abis,
            abis.filter { bytes("jni/$it/libmpv.so").has("lines of subtitles began before the place sought to and are on screen there") })
        val patch = File("../tools/libmpv-patches/mpv/0019-mkv-every-line-on-screen-after-a-seek.patch").readText()
        assertTrue("20,000 of them", patch.contains("+#define NUM_SUB_PREROLL_PACKETS 20000"))
    }

    // mpv/0020 (Drew 2026-12-22, what was left after a skip): the first picture of a place came
    // by itself and its subtitles, the dialogue included, popped up a moment later. It waits
    // for them now, a quarter of a second at most: nothing moves yet, and mpv starts the sound
    // when it is visible. Checked by tools/libmpv-check/run.sh subtime (12).
    @Test fun theFirstPictureAfterASkipWaitsForItsSubtitles() {
        assertEquals("libmpv.so counts them", abis,
            abis.filter { bytes("jni/$it/libmpv.so").has("first pictures of a place waited for theirs") })
        val patch = File("../tools/libmpv-patches/mpv/0020-sub-the-first-picture-after-a-seek-waits-for-its-subtitles.patch").readText()
        assertTrue("a quarter of a second at most", patch.contains("+#define FIRST_WAIT_NS MP_TIME_MS_TO_NS(250)"))
        assertTrue("only the first", patch.contains("+        bool first = may_be_late && sub->first;") && patch.contains("+    sub->first = false;"))
        assertTrue("told with the picture itself (one from before the skip may still be drawn), and not in the middle of playing",
            patch.contains("+    if (mpctx->video_status < STATUS_READY) {") && patch.contains("+                sub_new_place(track->d_sub);"))
    }

    // mpv/0021 (2026-12-22): a file opened over a slow line is given its fonts while it plays
    // (FontStore.ForStart.rest), and mpv makes the subtitles anew from the lines it kept: every
    // line on screen that another had followed was gone until its end. Checked by
    // tools/libmpv-check/run.sh subtime (13).
    @Test fun linesOnScreenStayWhenTheFontsComeLater() {
        assertEquals("libmpv.so says how many it kept", abis,
            abis.filter { bytes("jni/$it/libmpv.so").has("Subtitles made anew from the %d lines kept") })
        val patch = File("../tools/libmpv-patches/mpv/0021-sub-lines-on-screen-outlive-an-option-that-makes-them-anew.patch").readText()
        assertTrue("a packet goes when its line is over, not when the next begins",
            patch.contains("-            TA_FREEP(&sub->cached_pkts[sub->cached_pkt_pos]);") && patch.contains("+               is_packet_over(sub->cached_pkts[sub->cached_pkts_kept], pts))"))
        assertTrue("and they are made of all that are kept", patch.contains("+    for (int n = sub->cached_pkts_kept; n < sub->num_cached_pkts; n++) {"))
    }

    // mpv/0022 (2026-12-26): another quality is opened beside the one that plays and gone over
    // to when it is here (ChangeOver). Checked by tools/libmpv-check/run.sh ahead.
    @Test fun aStreamCanBeOpenedBesideTheOneThatPlays() {
        for (words in listOf("Opening ahead: %s", "open-ahead-last", "open-ahead-next"))
            assertEquals("libmpv.so has \"$words\"", abis, abis.filter { bytes("jni/$it/libmpv.so").has(words) })
        val patch = File("../tools/libmpv-patches/mpv/0022-a-stream-opened-ahead-on-command.patch").readText()
        assertTrue("the file that plays leaves it the line", patch.contains("+#define OPEN_AHEAD_KEPT 3"))
    }

    // mpv/0023-0025 (2026-12-31): a change of the subtitle or the sound threw away all that was read
    // ahead and read the file again: the picture stood for a second, 5 to 8 on a line of twice the
    // file's rate. The packets of the tracks that are off are kept now, and a track goes on with
    // them where they are known to be all it needs. Checked by tools/libmpv-check/run.sh tracks:
    // every line against the file's own, the sound piece by piece, on lines of any speed.
    @Test fun aTrackThatIsTurnedOnGoesOnWithWhatWasKeptOfIt() {
        for (words in listOf("goes on with the %d packets kept of it", "is read again: a packet from before what is kept of it", "demuxer-keep-tracks"))
            assertEquals("libmpv.so has \"$words\"", abis, abis.filter { bytes("jni/$it/libmpv.so").has(words) })
        assertTrue("the app turns it on, with a bench switch back",
            File(player, "MpvPlayer.kt").readText().contains("opt(\"demuxer-keep-tracks\", sysprop(\"debug.roxy.keeptracks\") ?: \"yes\")"))
        val kept = File("../tools/libmpv-patches/mpv/0025-demux-tracks-that-are-off-are-kept.patch").readText()
        assertTrue("only where nothing from before what is kept matters", kept.contains("+    if (!(ds->kept_gap <= pts)) {"))
        // The file's index is asked what is missing. One that leaves later lines out looks whole from the lines read so
        // far (p25 took twenty for enough): only a count of the lines says that it has them all.
        assertEquals("libmpv.so looks for the count", abis, abis.filter { bytes("jni/$it/libmpv.so").has("NUMBER_OF_FRAMES") })
        assertTrue("an index is believed when it has as many lines", kept.contains("+    return lines > 0 && !*end && lines == track->num_lines &&\n+           !track->index_lacks_lines;"))
        assertTrue("and else the file is read again", kept.contains("+            !index_has_all_lines(track))\n+            gap += DEMUX_SUB_UNKNOWN_SECS;"))
        assertTrue("a seek leaves nothing of another place", kept.contains("+        drop_kept(ds);\n+        ds->kept_too_large = false;\n+        ds->run_gap = INFINITY;"))
        assertTrue("a quarter of what may be held ahead at most", kept.contains("+    while (in->kept_bytes > in->max_bytes / 4) {"))
        val paused = File("../tools/libmpv-patches/mpv/0023-sub-a-paused-player-asks-again-for-its-lines.patch").readText()
        assertTrue("a paused player asks again: the decoder was busy", paused.contains("+            *packets_read = !force;"))
        assertTrue("and: the reader had passed the track over", paused.contains("+        ds->eof = ds->passed_over = false;"))
        val skip = File("../tools/libmpv-patches/mpv/0024-demux-every-line-on-screen-after-a-skip-in-the-cache.patch").readText()
        assertTrue("a skip in what is loaded reads from the first line on screen", skip.contains("+            target = find_line_not_read(queue, pts, target);"))
        assertTrue("another place's packets, without the new track's, are let go", skip.contains("+                    clear_cached_range(in, in->ranges[n]);"))
    }

    // 2026-12-22: the build took the newest meson, whose link line for libmpv had an empty
    // -rpath: the linker swallowed the next word, -Bsymbolic, as the path. libmpv's calls to
    // its own functions then went through the table by which another library may replace them
    // (1,140 of them), and the library named a folder "-Bsymbolic" to look for libraries in.
    @Test fun libmpvIsBoundToItsOwnFunctions() {
        assertEquals("-Bsymbolic reached the linker as itself, not as a path", emptyList<String>(), abis.filter { bytes("jni/$it/libmpv.so").has("-Bsymbolic") })
    }

    // libass/0005 (2026-12-22): libass has fast blurs for x86 and 64-bit ARM only; the TV, whose
    // app is 32-bit, blurred in plain C, which was most of the time of a heavy sign's frame. Now
    // with NEON there, the same picture bit for bit. libass/0006: the lock of a font no face of
    // which opened was destroyed twice, for which Android ends a program. Both checked by
    // tools/libmpv-check/run.sh subhash.
    @Test fun libassBlursWithNeonOnTheTvsProcessor() {
        val words = "Blurring with NEON on 32-bit ARM"
        assertTrue("the 32-bit libmpv.so's libass", bytes("jni/armeabi-v7a/libmpv.so").has(words))
        assertTrue("the 64-bit one is as it was", !bytes("jni/arm64-v8a/libmpv.so").has(words))
        val font = File("../tools/libmpv-patches/libass/0006-font-lock-destroyed-once.patch").readText()
        assertTrue("the lock is destroyed with the font only", font.contains("-        pthread_mutex_destroy(&font->mutex);"))
    }

    // libass/0007 (2026-12-22): of the limit the app sets on the TV a third was for finished lines,
    // too little for a page of text that scrolls: each frame of it was drawn anew. Checked by
    // tools/libmpv-check/run.sh subhash (8); the limit itself by SubtitleCacheOptionsTest.
    @Test fun libassKeepsMoreFinishedLines() {
        assertEquals("libmpv.so says how much", abis,
            abis.filter { bytes("jni/$it/libmpv.so").has("MB of finished lines and") })
    }

    // libass/0008 and 0009 (2026-12-23, after mpvNova-libass's ideas): on the TV's 32-bit processor
    // letters and drawings are filled with NEON too, and a blur goes over the picture fewer times.
    // Not a pixel changes: tools/libmpv-check/run.sh subhash (6, 9 and 10).
    @Test fun libassFillsShapesAndBlursInFewerPassesOnTheTvsProcessor() {
        val tv = bytes("jni/armeabi-v7a/libmpv.so")
        assertTrue("letters filled with NEON (0008)", tv.has(", and filling shapes"))
        assertTrue("blurs in fewer passes (0009)", tv.has("Blurring with NEON on 32-bit ARM in fewer passes"))
    }

    // libass/0010 (2026-12-23): in a frame that changes, the lines that do not are not read, laid
    // out and drawn again: what they were made into is kept. With thousands of small pieces on
    // screen that was nearly all of a frame's time. Checked by run.sh subhash (9 and 11).
    @Test fun libassKeepsTheLinesThatStandStill() {
        assertEquals("libmpv.so says how many", abis,
            abis.filter { bytes("jni/$it/libmpv.so").has("stood still and were not rendered again") })
    }

    // libass/0011 (2026-12-23): what is transparent, off the screen or outside of its clip is not
    // made, and of a line much larger than the screen only the part that shows. Checked by
    // run.sh subhash (9 and 12).
    @Test fun libassMakesOnlyWhatShows() {
        assertEquals("libmpv.so says how often", abis,
            abis.filter { bytes("jni/$it/libmpv.so").has("times only what the screen shows of a large line was made") })
    }

    // libass/0012 (2026-12-28): libass's own twenty fixes since 0001. The one that shows: an
    // underline goes on in one piece under a letter another font stood in for. Checked by
    // run.sh subhash (14 to 16).
    @Test fun libassIsAsNewAsItsOwnFixes() {
        assertEquals("libmpv.so names the commit", abis,
            abis.filter { bytes("jni/$it/libmpv.so").has("With libass's own fixes up to 09cf8a21") })
    }

    // mpv hands libass's own "verbose" lines on as "trace" ones, which the app's log never has: a
    // patch's words meant for it are said as information (p18's about NEON could not be read there).
    @Test fun whatThePatchedLibassSaysReachesTheVerboseLog() {
        for (name in listOf("0005-blur-with-neon-on-32-bit-arm.patch", "0007-more-room-for-finished-lines.patch",
            "0010-events-that-stand-still-are-kept.patch", "0011-nothing-made-that-nobody-sees.patch",
            "0012-upstreams-fixes-up-to-09cf8a21.patch")) {
            val said = File("../tools/libmpv-patches/libass/$name").readLines().filter { it.startsWith("+") && "ass_msg(" in it }
            assertTrue(name, said.isNotEmpty() && said.all { "MSGL_INFO" in it })
        }
    }

    // mpv/0014 (the TV's seek hitch, 2026-12-20): after every seek the sound output read its
    // whole track (150 ms) of mpv's 200 ms queue at once, and the next read found too little
    // (an underrun at every seek); and until the track's first timestamp that moved, it took the
    // sound as begun at play(), where the TV's comes out 140-165 ms later: the pictures ran
    // ahead of their sound and one stood 6 refreshes (100 ms) when the timestamps came. It reads
    // a quarter of the track at a time and goes by the start its timestamps measured the last
    // time (put right over a second when that was off). On the TV: no underrun, no hold, the
    // pictures with their sound. Checked by tools/libmpv-check/run.sh audiotrack restart.
    @Test fun theSoundsStartAfterASeekIsTheOneItsTimestampsMeasured() {
        assertEquals("libmpv.so learns it", abis, abis.filter { bytes("jni/$it/libmpv.so").has("The sound began %.1f ms after play()") })
        assertEquals("libmpv.so with the switch", abis, abis.filter { bytes("jni/$it/libmpv.so").has("start-estimate") })
        val patch = File("../tools/libmpv-patches/mpv/0014-audiotrack-the-sounds-start-after-a-seek.patch").readText()
        assertTrue("a quarter of the track a read", patch.contains("+                    read_samples = MPMAX(read_samples / 4, 1);"))
        assertTrue("the frame heard before the sound began is below 0", patch.contains("+    *heard = (now - p->started_at - start) / 1e9 * p->samplerate;"))
        assertTrue("what it was off by put right over a second", patch.contains("+#define START_BLEND_NS MP_TIME_S_TO_NS(1)"))
        val player = File(player, "MpvPlayer.kt").readText()
        assertTrue("the bench switch", player.contains("sysprop(\"debug.roxy.aostart\")?.let { opt(\"audiotrack-start-estimate\", it) }"))
    }

    // ffmpeg/0003 and mpv/0016 (network audit N7, 2026-12-20): an HTTPS stream was not checked
    // at all (mpv turns tls-verify on only with libcurl or FFmpeg 63, and FFmpeg's mbedtls has
    // no store of its own): anyone on the way could read the media token in its header. FFmpeg
    // reads the system's trusted certificates (Conscrypt's copy, else /system's) once a process,
    // and mpv verifies by default on Android. Checked by tools/libmpv-check/run.sh tls (a
    // desktop build of the AAR's FFmpeg against servers of the check's own).
    @Test fun anHttpsStreamIsVerifiedAgainstTheSystemsCertificates() {
        assertEquals("libavformat.so reads them", abis,
            abis.filter { bytes("jni/$it/libavformat.so").has("/apex/com.android.conscrypt/cacerts") })
        val ffmpeg = File("../tools/libmpv-patches/ffmpeg/0003-tls-mbedtls-the-systems-certificates.patch").readText()
        assertTrue("used where no CA file is given", ffmpeg.contains("+        mbedtls_ssl_conf_ca_chain(&tls_ctx->ssl_config, &system_ca, NULL);"))
        assertTrue("read once", ffmpeg.contains("+        ff_thread_once(&system_ca_once, system_ca_load);"))
        val mpv = File("../tools/libmpv-patches/mpv/0016-tls-verify-on-android.patch").readText()
        assertTrue("mpv verifies by default on Android", mpv.contains("+#if HAVE_LIBCURL || LIBAVFORMAT_VERSION_MAJOR >= 63 || HAVE_ANDROID"))
        val player = File(player, "MpvPlayer.kt").readText()
        assertTrue("the bench switch", player.contains("sysprop(\"debug.roxy.tlsverify\")?.let { opt(\"tls-verify\", it) }"))
    }

    // wrapper.patch (stability X4, 2026-12-19): the event thread called the app seven times and
    // never looked for an exception: one thrown by a callback stayed pending, and every later
    // call of the thread was forbidden (CheckJNI aborts the app; without it the player heard
    // nothing more). It already crashed the TV once. Each call is followed by a look that logs
    // and clears it. Checked by tools/libmpv-check/run.sh wrapper (a stand-in JNIEnv).
    @Test fun theEventThreadGoesOnAfterACallbackThrew() {
        assertEquals("libplayer.so clears what a callback threw", abis,
            abis.filter { bytes("jni/$it/libplayer.so").has("A call into the app threw (%s)") })
        val patch = File("../tools/libmpv-patches/wrapper.patch").readText()
        for (cleared in listOf("+    clearJavaException(env, \"eventProperty\");", "+    clearJavaException(env, \"event\");",
            "+    clearJavaException(env, \"logMessage\");")) {
            assertTrue("after the call: $cleared", patch.contains(cleared))
        }
        assertTrue("and after a string made for one", patch.contains("+    if (clearJavaException(env, \"a log line's prefix\") || !jprefix)"))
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
            "0007-sub-atlas-shrinks-and-says-what-it-drops.patch", "0001-upstream-master-since-0.17.5.patch",
            "0002-threads-as-the-webs-libass.patch", "0003-frame-static-range-per-event.patch", "0004-font-lock-taken-again.patch",
            "0008-sub-ass-frames-that-stand-are-not-rendered-again.patch",
            "0009-sub-frames-rendered-apart-from-the-picture.patch",
            "0010-sub-ass-large-frames-drawn-into-one-picture.patch", "0011-osd-texture-freed-at-a-reset.patch",
            "0002-mediacodec-feed-loop-deadline.patch", "0012-audiotrack-timestamps-on-their-own-clock-and-no-buffer-twice.patch",
            "0013-sub-change-rendered-ahead-after-a-moving-frame.patch", "0014-audiotrack-the-sounds-start-after-a-seek.patch",
            "0015-sub-ass-threads.patch", "0017-sub-a-frame-stands-in-for-a-late-one-while-lines-follow.patch",
            "0018-sub-frames-the-picture-has-passed-make-room.patch", "0019-mkv-every-line-on-screen-after-a-seek.patch",
            "0020-sub-the-first-picture-after-a-seek-waits-for-its-subtitles.patch",
            "0021-sub-lines-on-screen-outlive-an-option-that-makes-them-anew.patch",
            "0022-a-stream-opened-ahead-on-command.patch",
            "0023-sub-a-paused-player-asks-again-for-its-lines.patch",
            "0024-demux-every-line-on-screen-after-a-skip-in-the-cache.patch",
            "0025-demux-tracks-that-are-off-are-kept.patch",
            "0005-blur-with-neon-on-32-bit-arm.patch", "0006-font-lock-destroyed-once.patch",
            "0007-more-room-for-finished-lines.patch", "0008-letters-drawn-with-neon-on-32-bit-arm.patch",
            "0009-blurs-in-fewer-passes-on-32-bit-arm.patch", "0010-events-that-stand-still-are-kept.patch",
            "0011-nothing-made-that-nobody-sees.patch", "0012-upstreams-fixes-up-to-09cf8a21.patch",
            "0016-tls-verify-on-android.patch", "0003-tls-mbedtls-the-systems-certificates.patch"), patches)
    }
}
