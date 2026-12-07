package tv.roxy.tv.player

import tv.roxy.tv.api.MediaStream
import tv.roxy.tv.data.Languages

/**
 * How one audio track reaches the speakers. The first that the sound output can do is
 * taken, so nothing is encoded again that could have arrived as it is:
 *
 *  - [Untouched]: the track's own frames go to the soundbar or receiver (passthrough);
 *  - [Decoded]: decoded here and sent as PCM: all stereo, and surround wherever the output
 *    takes PCM with that many channels (or has no soundbar at all);
 *  - [AsDolbyDigital]: surround in a format the soundbar does not take, on an output that
 *    carries PCM as stereo only (HDMI ARC). Decoded, it would arrive as stereo; so it is
 *    encoded once, to Dolby Digital at its highest bitrate, and sent like [Untouched].
 */
enum class SoundWay { Untouched, Decoded, AsDolbyDigital }

object Sound {
    /**
     * mpv's filter that encodes to AC-3 and wraps it as a passthrough stream. It must not
     * be in the chain for a track that is not encoded: its converter stands before its own
     * "fewer channels than minch" way past, and would resample a passthrough stream.
     */
    const val ENCODE_FILTER = "lavcac3enc=tospdif=yes:bitrate=640:minch=3"

    /** The audio track a file is about to play, or plays: its codec (mpv's name) and channels. */
    data class Track(val codec: String, val channels: Int)

    /**
     * [passthrough]: the codecs sent untouched on this output (mpv's `audio-spdif` list,
     * without those that failed). [encodeSurround]: the output takes Dolby Digital and
     * carries PCM as stereo only (see [AudioPassthrough.Found.encodeSurround]).
     */
    fun wayFor(track: Track?, passthrough: List<String>, encodeSurround: Boolean): SoundWay = when {
        track == null -> SoundWay.Decoded
        track.codec.lowercase() in passthrough -> SoundWay.Untouched
        encodeSurround && "ac3" in passthrough && track.channels >= 3 -> SoundWay.AsDolbyDigital
        else -> SoundWay.Decoded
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
        return Track(stream.codec.lowercase(), stream.channels)
    }

    /** "eng" and "en" are one language, as are "jpn" and "ja". */
    private fun sameLanguage(tag: String?, want: String): Boolean =
        !tag.isNullOrEmpty() && want.isNotEmpty() && Languages.canonical(tag) == Languages.canonical(want)
}
