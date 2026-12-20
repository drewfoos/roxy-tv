package tv.roxy.tv.player

import tv.roxy.tv.api.MediaStream
import tv.roxy.tv.data.Languages

/**
 * How one audio track reaches the speakers. The way that brings most of the track's sound
 * to the output is taken, and nothing is encoded again that could have arrived as it is:
 *
 *  - [Untouched]: the track's own frames go to the soundbar or receiver (passthrough);
 *  - [Core]: the same, for a track of which the output takes only a part: DTS-HD's lossy
 *    DTS core, when the whole of it (decoded) would arrive as less still;
 *  - [Decoded]: decoded here and sent as PCM: all stereo, and surround wherever PCM with
 *    that many channels reaches the output unmixed (or there is no soundbar at all);
 *  - [AsDolbyDigital]: surround in a format the soundbar does not take, on an output that
 *    carries PCM as stereo only (HDMI ARC). Decoded, it would arrive as stereo; so it is
 *    encoded once, to Dolby Digital at its highest bitrate, and sent like [Untouched].
 */
enum class SoundWay { Untouched, Core, Decoded, AsDolbyDigital }

/**
 * What the sound output takes (see [AudioPassthrough.Found.output]).
 * [passthrough]: the codecs sent as they are, by mpv's `audio-spdif` names; [raw]: as their
 * own frames, not as an IEC 61937 stream. [pcmChannels]: the most channels of PCM that
 * reach the output unmixed (0: no more than stereo is known to), in [pcmFloat] or 16-bit,
 * at the sample rates [pcmRates]. [key]: which output this is, for what is remembered of
 * it; [about]: the same for people (the diagnostics panel). [device]: which output sound
 * goes to, whatever it takes (also a phone's speaker, headphones, Bluetooth; "" where the
 * device does not tell), for the viewer's sound offset kept for it (see [Offsets]); it
 * plays no part in how a track is sent.
 */
data class SoundOutput(
    val passthrough: List<String> = emptyList(),
    val raw: Boolean = false,
    val pcmChannels: Int = 0,
    val pcmFloat: Boolean = true,
    val pcmRates: Set<Int> = emptySet(),
    val key: String = "",
    val about: String = "",
    val device: String = "",
) {
    /** Surround the output takes neither as it is nor decoded is encoded to Dolby Digital. */
    val encodeSurround: Boolean get() = pcmChannels < 6 && "ac3" in passthrough
}

object Sound {
    /**
     * mpv's filter that encodes to AC-3 and wraps it as a passthrough stream. It must not
     * be in the chain for a track that is not encoded: its converter stands before its own
     * "fewer channels than minch" way past, and would resample a passthrough stream.
     */
    const val ENCODE_FILTER = "lavcac3enc=tospdif=yes:bitrate=640:minch=3"

    /**
     * The audio track a file is about to play, or plays: its codec (mpv's name), channels
     * (0: not known), profile ("DTS-HD MA"; null: not known) and sample rate (0: not known).
     */
    data class Track(val codec: String, val channels: Int, val profile: String? = null, val rate: Int = 0) {
        /**
         * DTS with an extension beside its core (DTS-HD MA, DTS-HD HRA): passed through
         * as DTS, only the lossy core arrives.
         */
        val coreOnly: Boolean get() = codec.equals("dts", ignoreCase = true) && profile.orEmpty().startsWith("DTS-HD", ignoreCase = true)
        /** DTS Express has no core that could be sent as DTS. */
        val noCore: Boolean get() = codec.equals("dts", ignoreCase = true) && profile.orEmpty().contains("Express", ignoreCase = true)
    }

    /**
     * The way [track] goes out to [out] at playback [speed]. At another speed than its own
     * (see [normalSpeed]) every track is decoded: a passthrough or encoded stream cannot be
     * stretched.
     */
    fun wayFor(track: Track?, out: SoundOutput, speed: Double = 1.0): SoundWay = when {
        track == null -> SoundWay.Decoded
        !normalSpeed(speed) -> SoundWay.Decoded
        track.codec.lowercase() in out.passthrough && !track.noCore -> when {
            !track.coreOnly -> SoundWay.Untouched
            // Decoded, all of it arrives: PCM carries two channels anywhere, and more
            // where the output takes them. That is more of the track than its lossy core.
            track.channels in 1..2 || out.pcmChannels >= 6 -> SoundWay.Decoded
            else -> SoundWay.Core
        }
        out.encodeSurround && track.channels >= 3 -> SoundWay.AsDolbyDigital
        else -> SoundWay.Decoded
    }

    /**
     * The speed playback runs at is its own (1): a Dolby Digital or DTS stream cannot be
     * stretched, so at another speed mpv drops whole frames (1.5x: a third of them) or
     * repeats them, and the soundbar's sound is chopped. Kodi never passes through at
     * another speed. A track played faster or slower is decoded, and stretched as decoded
     * sound is, and goes back to its way at 1.
     */
    fun normalSpeed(speed: Double): Boolean = kotlin.math.abs(speed - 1.0) < 1e-6

    /**
     * mpv's `video-sync` for [way] with Smooth Motion on ([smooth]): frames blended to the
     * display's rate by resampling the sound, which mpv cannot do to a passthrough stream
     * (it turns display sync off for one, and the blending with it): for those, frames are
     * dropped or repeated against the display instead, and the blending stays. Off: the
     * sound is the clock, as always.
     *
     * [wholeMultiple]: a phone's panel runs at a whole multiple of the frames' rate (the
     * film's vote made it 24 or 120 for 23.976): there is nothing to blend, every frame gets
     * the same number of refreshes, and the sound stays the clock. With display-resample the
     * phone's render rate, changing under the video (120 on a touch, 24 when left, 60 in the
     * floating window), lost 1-4 frames and put the picture up to 330 ms behind at each change
     * to 24, and held a frame 8-9 refreshes at each change back (six-area audit T8).
     */
    fun videoSyncFor(way: SoundWay, smooth: Boolean, wholeMultiple: Boolean = false): String = when {
        !smooth || wholeMultiple -> "audio"
        way == SoundWay.Decoded -> "display-resample"
        else -> "display-vdrop"
    }

    /**
     * The server's stereo downmix limiter, the same numbers: peaks held at -1 dBFS, the
     * level otherwise as it was (level=false), its delay taken back (latency=true).
     */
    const val LIMITER = "alimiter=limit=0.891251:level=false:latency=true"

    /**
     * Surround decoded for an output that takes no more than two channels of PCM (a phone's
     * speaker, Bluetooth, a TV's own speakers, PCM over HDMI ARC) is folded to stereo here.
     * Handed over as it is, Android folds it, summing the channels as they are (nothing is
     * divided by what was added, and the LFE goes in at half): in ten minutes of each of the
     * library's 69 surround titles, 23 came out over full scale, by up to +6.0 dBFS, and were
     * cut off there (Kodi audit, 2026-12-19; AAC 10 of 12 titles, Opus 9 of 30). Folded by
     * mpv and held at -1 dBFS by the server's limiter ([LIMITER]) the loudness is the same
     * within 0.4 dB. Kodi folds itself and limits every sample. The ways that send a stream
     * (untouched, the core, encoded to Dolby Digital) and an output that takes the surround
     * unmixed are as they were.
     */
    fun foldsToStereo(track: Track?, way: SoundWay, out: SoundOutput): Boolean =
        track != null && way == SoundWay.Decoded && out.pcmChannels < 6 && track.channels >= 3

    /**
     * mpv's filters that fold a track under full scale, or null: surround to stereo for an
     * output that takes no more (see [foldsToStereo]), and a track of more than six channels
     * to 5.1: mpv folds 7.1 to 5.1 itself for the Dolby Digital encoder (5.1 at most) and for
     * an output that takes six channels unmixed but not eight, summing the back and side
     * channels (+3.6 dBFS from a -1 dBFS tone in both), which the encoder and the output
     * clip. Folded first and then limited, as the server's downmix is. [limiter]: the
     * player's library has the filters (see [Libmpv.HAS_LIMITER]).
     */
    fun foldFilter(track: Track?, way: SoundWay, out: SoundOutput, limiter: Boolean): String? {
        if (!limiter || track == null) return null
        if (foldsToStereo(track, way, out)) return "format=channels=stereo,lavfi=[$LIMITER]"
        if (track.channels <= 6) return null
        val folded = when (way) {
            SoundWay.AsDolbyDigital -> true
            SoundWay.Decoded -> out.pcmChannels in 6..7
            else -> false
        }
        return if (folded) "format=channels=5.1,lavfi=[$LIMITER]" else null
    }

    /** mpv's `af` for [track] going [way]: a bench chain, the fold (see [foldFilter]), the encoder for [SoundWay.AsDolbyDigital]. */
    fun filtersFor(track: Track?, way: SoundWay, out: SoundOutput, limiter: Boolean, bench: String? = null): String =
        listOfNotNull(bench, foldFilter(track, way, out, limiter), ENCODE_FILTER.takeIf { way == SoundWay.AsDolbyDigital }).joinToString(",")

    /**
     * Whether what mpv's sound output has open ([aoFormat]: `audio-out-params/format`) is
     * what [way] sends: a passthrough stream (mpv's spdif-* formats, the raw frames of
     * Roxy's patch too) for the ways that send one, anything else for decoded sound. Null
     * while nothing is open.
     */
    fun outputMatches(way: SoundWay, aoFormat: String?): Boolean? {
        if (aoFormat.isNullOrEmpty()) return null
        return aoFormat.startsWith("spdif") == (way != SoundWay.Decoded)
    }

    /**
     * mpv's `audio-spdif` for a track that goes [way]: the output's codecs, without the
     * track's own when it is decoded although the output takes its codec (mpv would pass
     * it through otherwise).
     */
    fun passthroughFor(track: Track?, way: SoundWay, out: SoundOutput): List<String> =
        if (track != null && (way == SoundWay.Decoded || way == SoundWay.AsDolbyDigital)) out.passthrough - track.codec.lowercase()
        else out.passthrough

    /**
     * mpv's `audio-channels` for decoded sound: the layouts the output takes unmixed, so
     * a track with more channels is mixed down to the largest of them by mpv (7.1 to 5.1)
     * and not handed to the device with more than it takes, which mixes it to stereo.
     * Without such an output: stereo for a surround [track] that is decoded (it is folded
     * here, see [foldsToStereo]; a mono or stereo track is left to the device, which plays
     * mono at its own level on both speakers), else mpv's own choice, as before.
     */
    fun channelsFor(out: SoundOutput, track: Track? = null, way: SoundWay = SoundWay.Decoded): String = when {
        out.pcmChannels >= 8 -> "7.1,5.1,stereo"
        out.pcmChannels >= 6 -> "5.1,stereo"
        foldsToStereo(track, way, out) -> "stereo"
        else -> "auto-safe"
    }

    /** What mpv's AC-3 decoder is told so that a track's dialogue comes out where a Dolby decoder puts it (see [decoderOptionsFor]). */
    const val SOUNDBAR_LEVEL = "target_level=-31"

    /**
     * mpv's `ad-lavc-o` (its decoder's own options) for [track] going [way]: an AC-3 track
     * decoded here on an output that takes AC-3 as it is ([takesAc3]) is brought to the level
     * the soundbar's own decoder gives it. A Dolby decoder turns a track down by what its
     * dialogue level ("dialnorm") says; mpv's does not. The same episode was up to 7 dB
     * louder the moment it was decoded here (played at another speed, or after a refused
     * passthrough) and dropped back when it was passed through again: 70 of the library's
     * 128 AC-3 tracks say another level than "none" (Kodi audit, 2026-12-19). Nothing else
     * is given it: an E-AC-3, AAC or Opus track never reaches this soundbar's decoder, and
     * on an output that decodes nothing every track is as it was recorded.
     */
    fun decoderOptionsFor(track: Track?, way: SoundWay, takesAc3: Boolean): String =
        if (track != null && way == SoundWay.Decoded && takesAc3 && track.codec.equals("ac3", ignoreCase = true)) SOUNDBAR_LEVEL else ""

    /**
     * mpv's `audio-samplerate` for a track that goes [way]: 0 (its own rate) except for
     * decoded surround to an output it reaches unmixed, when that output does not take the
     * track's rate. An output found for 48 kHz says nothing of 44.1 or 96: at a rate it
     * does not take, the track would go through the device's mixer after all. Then it is
     * resampled to a rate that is known to arrive (48 kHz where the output takes it).
     */
    fun rateFor(track: Track?, way: SoundWay, out: SoundOutput): Int {
        if (track == null || way != SoundWay.Decoded || out.pcmChannels < 6 || track.channels in 1..2) return 0
        if (track.rate in out.pcmRates) return 0
        return if (48_000 in out.pcmRates) 48_000 else out.pcmRates.maxOrNull() ?: 0
    }

    /** For the log: "dts DTS-HD MA, 6 channels: its DTS core, untouched (...)". */
    fun describe(track: Track?, way: SoundWay): String {
        if (track == null) return "no audio track"
        val what = listOfNotNull(track.codec, track.profile?.takeIf { it.isNotEmpty() }).joinToString(" ") + ", ${track.channels} channels"
        return what + ": " + when (way) {
            SoundWay.Untouched -> "untouched"
            SoundWay.Core -> "its DTS core, untouched (the rest of it does not fit the output)"
            SoundWay.Decoded -> "decoded"
            SoundWay.AsDolbyDigital -> "decoded, then encoded to Dolby Digital"
        }
    }

    /**
     * The audio track mpv will open the file on, from the server's list of its streams:
     * the one asked for ([aid], mpv's number: audio streams in the server's order, from 1),
     * else mpv's own choice by language ([langs], its `alang`), then the default track,
     * then the first. A guess for mpv's choice when [aid] is null; the player looks again
     * once the file is open.
     */
    fun expected(streams: List<MediaStream>, aid: Int?, langs: List<String>): Track? {
        val audio = streams.filter { it.type == "audio" }
        val stream = if (aid != null) audio.getOrNull(aid - 1) ?: return null else {
            val own = audio.filter { !it.isExternal }
            langs.firstNotNullOfOrNull { want -> own.firstOrNull { sameLanguage(it.language, want) } }
                ?: own.firstOrNull { it.isDefault }
                ?: own.firstOrNull()
                ?: return null
        }
        return Track(stream.codec.lowercase(), stream.channels, stream.profile, stream.sampleRate)
    }

    /** A file's audio tracks as mpv numbers them: the server's audio streams, in its order. */
    fun tracks(streams: List<MediaStream>): List<Track> =
        streams.filter { it.type == "audio" }.map { Track(it.codec.lowercase(), it.channels, it.profile, it.sampleRate) }

    /**
     * [url] is the file [last] was (a reconnect, a reload, the same transcode from another
     * place): its audio track is the one that was playing. Addresses are compared without
     * what follows a "?" (a token, a place to start at).
     */
    fun sameFile(url: String, last: String?): Boolean = last != null && url.substringBefore('?') == last.substringBefore('?')

    /** "eng" and "en" are one language, as are "jpn" and "ja". */
    private fun sameLanguage(tag: String?, want: String): Boolean =
        !tag.isNullOrEmpty() && want.isNotEmpty() && Languages.canonical(tag) == Languages.canonical(want)
}
