package tv.roxy.tv.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Wiring inside MpvPlayer that needs a real libmpv to run, so it is checked in the source
 * (as MpvInitOrderTest does): the pieces it wires (PassthroughWatch, FrameRateGate,
 * loadTrackOptions) are tested on their own.
 */
class MpvWiringTest {
    private val src = File("src/main/kotlin/tv/roxy/tv/player/MpvPlayer.kt").readText()

    /** The body of `fun name(` (or of the `when` branch starting at [name]), by brace counting. */
    private fun body(name: String): String {
        val at = src.indexOf(name)
        assertTrue("$name found", at >= 0)
        val open = src.indexOf('{', at)
        var depth = 0
        for (i in open until src.length) {
            when (src[i]) { '{' -> depth++; '}' -> if (--depth == 0) return src.substring(open, i + 1) }
        }
        error("unbalanced $name")
    }

    @Test fun aNewFileStopsTheOldFilesPassthroughWatch() {
        assertTrue("loadPending cancels the passthrough watch", "stopPassthroughWatch()" in body("private fun loadPending()"))
    }

    // The watch can only catch a start that never ends if it is told of the start and of
    // what is read ahead; told "held" for every start, it was blind (0.5.0 to 0.6.66).
    @Test fun thePassthroughWatchIsToldOfTheStartAndOfWhatIsRead() {
        val b = body("private fun watchPassthrough()")
        assertTrue("the start", "starting = seekingFlag" in b)
        assertTrue("the viewer's pause", "paused = pausedFlag" in b)
        assertTrue("mpv waiting for the network", "buffering = cacheFlag" in b)
        assertTrue("seconds read ahead", "readAhead = dbl(\"demuxer-cache-duration\")" in b)
        assertTrue("the reader is done", "readDone = bool(\"demuxer-cache-idle\") == true" in b)
    }

    // Raw frames are for a device that takes nothing else: asked for only when the session
    // found it so, and never without a codec to pass through.
    @Test fun rawFramesAreAskedForOnlyWhenTheDeviceWasFoundToNeedThem() {
        assertTrue("if (spdif.isNotEmpty() && output.raw) opt(\"audiotrack-raw-passthrough\", \"yes\")" in src)
        val session = File("src/main/kotlin/tv/roxy/tv/player/PlayerSession.kt").readText()
        assertTrue("the player is told what the output takes", "sound = passthrough.output()," in session)
        assertTrue("the failure memory is kept apart for each way of sending",
            "key = if (formats.isEmpty()) \"\" else key + outputKeyEnd(raw)" in File("src/main/kotlin/tv/roxy/tv/player/AudioPassthrough.kt").readText())
    }

    // The way a track's sound goes out is set before its file is loaded (changed after, the
    // sound output is opened twice), looked at again once the file is open and whenever the
    // viewer changes the audio track, and the passthrough watch covers the encoder's sound too.
    @Test fun theSoundsWayFollowsTheTrackThatPlays() {
        val load = body("private fun loadPending()")
        val set = load.indexOf("expected != null -> setSound(expected, \"before the load\")")
        assertTrue("set before the file is loaded", set in 0 until load.indexOf("\"loadfile\""))
        val opened = body("private fun onFileLoaded()")
        assertTrue("looked at again once the file is open, before the watch is armed",
            opened.indexOf("refreshSound(") in 0 until opened.indexOf("watchPassthrough()"))
        assertTrue("and when the viewer changes the audio track", "refreshSound(" in body("fun setAudioTrack("))
        val watch = body("private fun watchPassthrough()")
        assertTrue("a track's own frames, the whole or the core, are watched", "SoundWay.Untouched, SoundWay.Core -> str(\"current-tracks/audio/codec\")" in watch)
        assertTrue("the encoder's sound is watched as the Dolby Digital it is", "SoundWay.AsDolbyDigital -> \"ac3\"" in watch)
        assertTrue("decoded sound is not", "SoundWay.Decoded -> null" in watch)
        assertTrue("a failure chooses the way again, without the codec that failed",
            "setSound(soundTrack, " in body("private fun passthroughFailed("))
        assertTrue("the filter is in mpv's chain for that way only",
            "ENCODE_FILTER.takeIf { way == SoundWay.AsDolbyDigital }" in File("src/main/kotlin/tv/roxy/tv/player/SoundWay.kt").readText())
        assertTrue("mpv's chain is the one Sound.filtersFor gives the track and its way",
            "val af = Sound.filtersFor(track, way, out, Libmpv.HAS_LIMITER, benchAf)" in body("private fun setSound("))
        val setSound = body("private fun setSound(")
        assertTrue("mpv's passthrough list follows the way (a track decoded although the output takes its codec)",
            "mpv.setPropertyString(\"audio-spdif\", codecs.joinToString(\",\"))" in setSound)
        val session = File("src/main/kotlin/tv/roxy/tv/player/PlayerSession.kt").readText()
        assertEquals("the session says which track each file opens on (a stream and a download)", 2,
            Regex("""audio = (if \(use && mt != null\) null else )?Sound\.expected\(""").findAll(session).count())
        assertEquals("and gives the file's tracks, for what mpv learns late (a profile)", 2,
            Regex("""audioTracks = (if \(use && mt != null\) null else )?(src\?\.)?streams\?\.let \{ Sound\.tracks\(it\) \}""").findAll(session).count())
    }

    // A review, 2026-12-07: the viewer changes to another audio track in the middle of a
    // file. Its passthrough can fail to start like any other, and the watch was only armed
    // when a file was opened: nothing would have caught it.
    @Test fun aChangeOfAudioTrackArmsAWatchOfItsOwn() {
        val change = body("fun setAudioTrack(")
        val looked = change.indexOf("refreshSound(\"audio track changed\", known = knownAudio())")
        val armed = change.indexOf("if (spdif.isNotEmpty()) watchPassthrough() else stopPassthroughWatch()")
        assertTrue("the way is chosen for the new track, then its watch is armed", looked in 0 until armed)
        assertTrue("the old track's watch ends there", "stopPassthroughWatch()" in body("private fun watchPassthrough()").substringBefore("val codec"))
    }

    // The same review: a file whose audio track is not known beforehand (a transcode, a
    // play without the server's list) was loaded with the last file's filter still in mpv's
    // chain. An encoder left there meets whatever the new file holds, a passthrough stream
    // among it. Now only the file that was playing keeps its way; any other starts clean.
    @Test fun aFileWhoseTrackIsNotKnownStartsWithNothingOfTheLastFiles() {
        val load = body("private fun loadPending()")
        assertTrue("the last file's address is kept to compare with", load.indexOf("val previousUrl = lastUrl") in 0 until load.indexOf("lastUrl = url"))
        assertTrue("the same file again: as it was", "same -> setSound(soundTrack, \"the same file again\")" in load)
        assertTrue("another file, track not known: nothing left in the chain",
            "else -> setSound(null, \"before the load: its track is not known yet\")" in load)
        assertTrue("its tracks are forgotten with it", "run { if (!same) fileAudioTracks = emptyList() }" in load)
        assertTrue("all of this before the file is loaded", load.indexOf("else -> setSound(null") in 0 until load.indexOf("\"loadfile\""))
    }

    // The same review: what the sound output takes was looked at once, when the player was
    // made. A soundbar switched off, headphones or another output chosen left the player
    // sending what the old output took.
    @Test fun aChangeOfSoundOutputIsSeenAndTheFileOpenedAgain() {
        val changed = body("fun soundOutputChanged(")
        assertTrue("nothing changed: nothing is done", "if (now == output) return false" in changed)
        for (property in listOf("audiotrack-raw-passthrough", "audio-channels", "audiotrack-pcm-float"))
            assertTrue("mpv's $property follows", "mpv.setPropertyString(\"$property\"" in changed)
        assertTrue("what failed is remembered for the new output, not the old", "passthroughMemory = PassthroughMemory.of(context, now.key)" in changed)
        assertTrue("the way is chosen again", "setSound(soundTrack, " in changed)
        val session = File("src/main/kotlin/tv/roxy/tv/player/PlayerSession.kt").readText()
        val declared = session.indexOf("private val soundDevices = object : android.media.AudioDeviceCallback()")
        val registered = session.indexOf("registerAudioDeviceCallback(soundDevices, main)")
        // Declared after the init block it is still null there, and the registration fails unseen.
        assertTrue("the watch exists before the init block registers it", declared in 0 until session.indexOf("\n    init {"))
        assertTrue(registered > declared)
        assertTrue("and is taken off when the session ends", "unregisterAudioDeviceCallback(soundDevices)" in session)
        assertEquals("outputs plugged and unplugged are reported to the watch, not acted on there and then", 2,
            Regex("""= soundWatch\.reported\(SystemClock\.elapsedRealtime\(\)\)""").findAll(session).count())
    }

    // A second review, 2026-12-07. A change of route between outputs that both stay plugged
    // in is reported to nobody, so the session looks at the route while it plays; outputs
    // change in bursts and a player may be paused, so when to act is SoundOutputWatch's.
    @Test fun theSessionFollowsTheSoundOutputWhileItPlays() {
        val session = File("src/main/kotlin/tv/roxy/tv/player/PlayerSession.kt").readText()
        assertTrue("twice a second, with everything else the session watches", "runCatching { followSoundOutput(tick.toLong()) }" in session)
        val follow = session.substring(session.indexOf("private fun followSoundOutput(")).substringBefore("\n    }\n")
        assertTrue("the route is looked at", "val route = AudioPassthrough.route(context)" in follow)
        assertTrue("its first reading is not a change", "if (soundRoute != null) soundWatch.reported(now)" in follow)
        assertTrue("the outputs are looked at once they are quiet, and the player told",
            "if (soundWatch.lookDue(now) && player.soundOutputChanged(AudioPassthrough.forSetting(context, settings.passthrough).output())) soundWatch.changed()" in follow)
        assertTrue("a paused player is left alone, a file that cannot be reopened is waited for",
            "if (soundWatch.reloadNow(paused = player.isPaused(), canReload = life.canReloadForSound))" in follow)
        assertTrue("the playing file is opened again where it is, as a reload",
            "if (life.audioOutputReload()) {" in follow && "reopenSameItem(at) } else soundWatch.changed()" in follow)
    }

    // Decoded surround at a rate the unmixed output does not take is resampled by mpv to
    // one it takes: the rate goes with the track, like the passthrough list.
    @Test fun theSampleRateFollowsTheTrack() {
        val setSound = body("private fun setSound(")
        assertTrue("val rate = Sound.rateFor(track, way, out)" in setSound)
        assertTrue("mpv.setPropertyString(\"audio-samplerate\", rate.toString())" in setSound)
    }

    // The sound's lines in the stats overlay: what was read with adb before. What mpv has open
    // is asked of mpv itself (it is not among what mpv reports), by a thread that may wait
    // for it, never the main one; the lines are put together on the main thread from that.
    @Test fun theStatsOverlayShowsTheSound() {
        val session = File("src/main/kotlin/tv/roxy/tv/player/PlayerSession.kt").readText()
        val stats = session.substring(session.indexOf("private fun readStats() {")).substringBefore("\n    }\n")
        assertTrue("asked off the main thread", "withContext(Dispatchers.IO) { runCatching { player.readStats() }.getOrNull() }" in stats)
        assertTrue("read.picture.lines(cpu.sample(), cores) + runCatching { player.soundReport(read.sound) }.getOrDefault(emptyList())" in stats)
        assertTrue("one asking at a time", "if (statsJob?.isActive == true) return" in stats)
        val all = src.substring(src.indexOf("fun soundReport(read: SoundRead): List<String> = SoundReport.lines(")).substringBefore("\n    )\n")
        for (said in listOf("way = Sound.describe(soundTrack, soundWay)", "output = output.about", "failed = output.passthrough - spdif.toSet()",
            "ao = read.ao", "format = read.format", "filters = read.filters", "events = soundEvents.toList()"))
            assertTrue(said, said in all)
        val read = body("fun readStats(): StatsRead?")
        for (asked in listOf("ao = now.string(\"current-ao\")", "format = now.string(\"audio-out-params/format\")", "filters = now.string(\"af\").orEmpty()"))
            assertTrue(asked, asked in read)
        assertTrue("mpv is not destroyed under it", read.contains("if (destroyed) return null") && "synchronized(subAddLock)" in src.substring(src.indexOf("fun readStats(): StatsRead?")).substringBefore("{\n"))
        assertTrue("what the output is found to be is also in the setting's hint",
            "Now: \${passthroughFound.about}." in File("src/main/kotlin/tv/roxy/tv/ui/tv/TvSettings.kt").readText())
    }

    // Decoded surround to an output that takes it unmixed goes in the layouts and the
    // format that output takes.
    @Test fun decodedSurroundIsOpenedAsTheOutputTakesIt() {
        assertTrue("opt(\"audio-channels\", Sound.channelsFor(output))" in src)
        assertTrue("if (!output.pcmFloat) opt(\"audiotrack-pcm-float\", \"no\")" in src)
    }

    @Test fun aPassthroughFailureIsRememberedForTheSoundOutput() {
        assertTrue("passthroughMemory.remember(codec)" in body("private fun passthroughFailed("))
        assertTrue("the codecs tried are those that have not failed on this output",
            "out.passthrough.filter { !passthroughMemory.failed(it) }" in src)
    }

    @Test fun thePassthroughReloadGoesThroughTheListener() {
        val b = body("private fun passthroughFailed(")
        val asked = b.indexOf("onPassthroughFailed")
        val played = b.indexOf("play(")
        assertTrue("the listener is asked first, the player reopens only if it declines", asked >= 0 && (played < 0 || asked < played))
    }

    // mpv keeps aid/sid for later files: a load that left either unset opened on the last
    // file's numbers. Both go in on every load (see loadTrackOptions).
    @Test fun everyLoadSetsBothTracks() {
        val b = body("private fun loadPending()")
        assertTrue("loadPending sets aid and sid from loadTrackOptions", Regex("""\n\s*for \(\(name, value\) in MpvTracks\.loadTrackOptions\(""").containsMatchIn(b))
        assertTrue("before the loadfile", b.indexOf("loadTrackOptions(") < b.indexOf("\"loadfile\""))
    }

    @Test fun theFrameRateGateIsResetOnStartFile() {
        assertTrue("START_FILE resets the gate", "frameRateGate.fileStarted()" in body("MPVLib.MpvEvent.MPV_EVENT_START_FILE ->"))
        val b = body("private fun loadPending()")
        assertTrue("the load is told to the gate only after the pending-URL check", b.indexOf("pendingUrl ?: return") in 0 until b.indexOf("frameRateGate.loadRequested()"))
    }

    // A file opened with its fonts apart (Fonts.kt) is opened on the apart address and given
    // its fonts folder before the load; any other file sets the option back to none (the
    // app's bundled fonts stay with fontconfig, opened when a subtitle asks: never this
    // option, 0.6.42). A retry of the load (a token in the address) opens the same way.
    @Test fun eachLoadSetsTheFilesOwnFontsOrNone() {
        val load = body("private fun loadPending()")
        assertTrue("the address is the server's view for players when that was asked for", "val url = apartAddress(pendingUrl ?: return, pendingApart, pendingTranscode)" in load)
        assertTrue("which a folder of fonts asks for by itself", "apart: Boolean = fontsDir != null" in src)
        val set = load.indexOf("mpv.setPropertyString(\"sub-fonts-dir\", fontsDir ?: \"\")")
        assertTrue("set at every load, before it", set in 0 until load.indexOf("\"loadfile\""))
        assertTrue("a retry keeps the folder", "pendingFontsDir = lastFontsDir" in src)
        assertTrue("never the bundled fonts' folder at start", "opt(\"sub-fonts-dir\"" !in src)
    }

    // Kodi audit K3: the speed takes part in the way (see SoundWayTest); a change of speed
    // across 1 chooses the way again, decoded before the speed-up and passed through again
    // after the return to 1, and the watch follows the way.
    @Test fun aChangeOfSpeedChoosesTheWayAgain() {
        assertTrue("the way is chosen at the speed playing", "Sound.wayFor(track, out, speedNow)" in body("private fun setSound("))
        val speed = body("fun setSpeed(")
        val set = "mpv.setPropertyDouble(\"speed\", speed)"
        val faster = speed.indexOf("refreshSound(\"played at \${speed}x\"")
        assertTrue("decoded first, then sped up", faster >= 0 && speed.indexOf(set, faster) > faster)
        val back = speed.indexOf("refreshSound(\"back to its own speed\"")
        assertTrue("at its own speed before it is passed through again", back > 0 && speed.lastIndexOf(set, back) > speed.indexOf("} else {"))
        assertTrue("the passthrough watch follows the way", "if (soundWay != SoundWay.Decoded && !loading) watchPassthrough() else stopPassthroughWatch()" in speed)
    }

    // Kodi audit K12: Smooth Motion's sync follows the way the sound goes; the native HDR
    // output keeps its own, and leaving it takes the way's again.
    @Test fun smoothMotionsSyncFollowsTheWay() {
        assertTrue("a new way sets it", "followVideoSync()" in body("private fun setSound("))
        val follow = body("private fun followVideoSync()")
        assertTrue("not over native HDR", "if (!options.smoothMotion || hdrActive) { followSyncDelay(); return }" in follow)
        assertTrue("from the rule", "Sound.videoSyncFor(soundWay, smooth = true, wholeMultiple = !options.tv && wholeMultiple(displayFpsNow, filmFps * speedNow))" in follow)
        assertTrue("leaving native HDR", "followVideoSync()" in body("private fun leaveNativeHdr()"))
    }

    // Kodi audit K5: what the sound output has open is looked at once a file is open, when
    // the way changes to a stream, and at once when mpv says it gave the format up; one
    // reload of the output, then the file is decoded (and only this file: nothing is
    // remembered), and a new file starts its own count.
    @Test fun aRefusedPassthroughIsSeenAndTriedOnceMore() {
        assertTrue("once open", "if (soundWay != SoundWay.Decoded) scheduleOutputCheck()" in body("private fun onFileLoaded()"))
        assertTrue("a new way that sends a stream", "if (way != SoundWay.Decoded) scheduleOutputCheck()" in body("private fun setSound("))
        assertTrue("mpv's own line", "if (line.contains(OutputCheck.REFUSED_LINE)) post { outputCheck.refusedSeen(); scheduleOutputCheck(200) }" in body("override fun logMessage("))
        val check = body("private fun checkOutput()")
        assertTrue("what the output has open", "val format = str(\"audio-out-params/format\")" in check && "outputCheck.look(soundWay, format, paused = pausedFlag)" in check)
        assertTrue("looked at again later", "OutputCheck.Act.Later -> scheduleOutputCheck()" in check)
        assertTrue("one reload", "cmd(\"ao-reload\")" in check)
        assertTrue("then decoded for this file", "refusedHere = refusedHere + codec" in check && "setSound(soundTrack, " in check)
        assertTrue("nothing remembered", "passthroughMemory" !in check)
        assertTrue("what was refused counts in the way", "output.copy(passthrough = spdif - refusedHere)" in src)
        val load = body("private fun loadPending()")
        assertTrue("a new file starts clean", "if (!same) { refusedHere = emptySet(); outputCheck.newFile() }" in load)
    }

    // Kodi #31292 (its report's item 4): a refusal can leave no output open, and then an
    // ao-reload does nothing: an exact seek where it stands opens the decoded output. At a
    // file's open mpv is "seeking" for good in that state, so the check does not wait it out.
    @Test fun aRefusalIsKickedByAnExactSeek() {
        val check = body("private fun checkOutput()")
        val kick = check.substring(check.indexOf("OutputCheck.Act.Kick ->")).substringBefore("OutputCheck.Act.Reload ->")
        assertTrue("an exact seek in place", "cmd(\"seek\", \"0\", \"relative+exact\")" in kick)
        assertTrue("and a look afterwards", "scheduleOutputCheck()" in kick)
        assertTrue("not ao-reload", "ao-reload" !in kick)
        assertTrue("a start held by the refusal is not waited out",
            "if (cacheFlag || (seekingFlag && !outputCheck.heldByRefusal(format))) { scheduleOutputCheck(); return }" in check)
        assertTrue("the output is read before that", check.indexOf("val format = str(\"audio-out-params/format\")") < check.indexOf("seekingFlag"))
    }

    // Kodi audit K5: one stall keeps the codec for the run only (PassthroughMemoryTest), and
    // the panel says which.
    @Test fun aStallSaysHowLongItIsDecoded() {
        val failed = body("private fun passthroughFailed(")
        assertTrue("val kept = passthroughMemory.remember(codec)" in failed)
        assertTrue("until the app is started again" in failed)
    }
}
