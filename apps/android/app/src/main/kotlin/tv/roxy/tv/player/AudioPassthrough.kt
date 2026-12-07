package tv.roxy.tv.player

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import timber.log.Timber

/**
 * Which compressed audio formats the HDMI output (a soundbar or receiver on ARC/eARC, or
 * the TV behind a streaming box) takes as-is. Those are sent through untouched (mpv
 * `audio-spdif`) instead of being decoded here, so the soundbar does the surround. With
 * no HDMI audio output (a phone, a TV on its own speakers) the list is empty and every
 * format is decoded on the device as before.
 */
object AudioPassthrough {
    /** [mpv] is the name `audio-spdif` takes. */
    data class Format(val mpv: String, val label: String, val encoding: Int, val channelMask: Int)

    // Only what mpv's audiotrack output can pass through. As an IEC 61937 stream it wraps
    // every format on a stereo channel mask at the output's native rate (ao_audiotrack.c in
    // mpv 0.41): E-AC3 needs a 192 kHz carrier and TrueHD / DTS-HD MA an 8-channel HBR link,
    // which it does not set up. As the format's own frames (Roxy's patch to it, for devices
    // with no IEC 61937 output) it knows these two. Everything else is decoded here.
    internal val candidates = listOf(
        Format("ac3", "Dolby Digital", AudioFormat.ENCODING_AC3, AudioFormat.CHANNEL_OUT_5POINT1),
        Format("dts", "DTS", AudioFormat.ENCODING_DTS, AudioFormat.CHANNEL_OUT_5POINT1),
    )

    /**
     * What the sound outputs were found to be. [soundbar]: an HDMI sound output is there;
     * [carrier]: the device takes an IEC 61937 stream on it; [formats]: what is passed through.
     */
    /**
     * [pcmChannels]: the most channels of PCM that reach the output unmixed (see
     * [pcmChannels]; 0: no more than stereo is known to), as [pcmFloat] or 16-bit.
     */
    data class Found(val soundbar: Boolean, val carrier: Boolean, val formats: List<Format>, val pcmChannels: Int = 0, val pcmFloat: Boolean = true) {
        /**
         * Surround in a format the soundbar does not take is encoded to Dolby Digital
         * (see [SoundWay.AsDolbyDigital]): the soundbar takes Dolby Digital, and PCM with
         * six channels does not reach it unmixed. An output it does reach (a receiver)
         * gets the decoded sound itself and nothing is encoded.
         */
        val encodeSurround: Boolean get() = output("").encodeSurround

        /** This output as the player takes it; [key]: which output it is (see [outputKey]). */
        fun output(key: String): SoundOutput =
            SoundOutput(passthrough = formats.map { it.mpv }, raw = raw, pcmChannels = pcmChannels, pcmFloat = pcmFloat, key = key)

        /**
         * The formats go out as their own frames, not as an IEC 61937 stream: the device
         * has no output for one. A television whose audio system has outputs for raw Dolby
         * Digital and DTS only (they are what its own apps use) refuses the stream when it
         * is opened (AudioFlinger -38).
         */
        val raw: Boolean get() = !carrier && formats.isNotEmpty()
    }

    /**
     * The formats to pass through. [advertised]: the encodings the HDMI outputs list (what
     * the soundbar's EDID says; empty = not reported). [carrier]: the device takes an
     * IEC 61937 stream. [direct]: the audio system says a track of the format's own frames
     * can be opened.
     *
     * A format is passed through when the soundbar takes it (it is advertised; with
     * nothing advertised, the audio system's word stands in) and there is a way to send
     * it: the IEC 61937 stream, or else its own frames.
     */
    internal fun passable(advertised: Set<Int>, carrier: Boolean, direct: (Format) -> Boolean): List<Format> =
        candidates.filter { f ->
            val taken = if (advertised.isNotEmpty()) f.encoding in advertised else direct(f)
            taken && (carrier || direct(f))
        }

    private val hdmiTypes: Set<Int> = buildSet {
        add(AudioDeviceInfo.TYPE_HDMI)
        add(AudioDeviceInfo.TYPE_HDMI_ARC)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(AudioDeviceInfo.TYPE_HDMI_EARC)
    }

    /** The formats the connected HDMI audio output accepts from the player; empty without one. */
    fun detect(context: Context): List<Format> = look(context).formats

    /** What the sound outputs are, and what can be passed through to them. */
    fun look(context: Context): Found {
        val none = Found(soundbar = false, carrier = false, formats = emptyList())
        val am = context.getSystemService(AudioManager::class.java) ?: return none
        val hdmi = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.type in hdmiTypes }
        if (hdmi.isEmpty()) return none
        // A device's encoding list is what the soundbar's EDID advertises, and when it gives
        // one it is what the soundbar takes. Only an empty list ("not reported") falls back
        // to asking the audio system about each format.
        val advertised = hdmi.flatMap { it.encodings.toList() }.toSet()
        val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build()
        fun direct(encoding: Int, channelMask: Int): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && runCatching {
                AudioTrack.isDirectPlaybackSupported(
                    AudioFormat.Builder().setEncoding(encoding).setSampleRate(48_000).setChannelMask(channelMask).build(),
                    attrs,
                )
            }.getOrDefault(false)
        // The stream the player opens: IEC 61937, stereo mask, 48 kHz.
        val carrier = AudioFormat.ENCODING_IEC61937 in advertised || direct(AudioFormat.ENCODING_IEC61937, AudioFormat.CHANNEL_OUT_STEREO)
        // A track of the format's own frames: asked with the 5.1 mask and the stereo one,
        // as the player's sound output tries them.
        val raw = candidates.filter { direct(it.encoding, it.channelMask) || direct(it.encoding, AudioFormat.CHANNEL_OUT_STEREO) }
        // Decoded surround: the channels the sink's own PCM profiles list, and of those what
        // the audio system has an output for that is not mixed (see pcmChannels).
        val listed = hdmi.flatMap { pcmChannelCounts(profilesOf(it)) }.toSet()
        fun pcmDirect(encoding: Int, channels: Int) =
            direct(encoding, if (channels >= 8) AudioFormat.CHANNEL_OUT_7POINT1_SURROUND else AudioFormat.CHANNEL_OUT_5POINT1)
        val asFloat = pcmChannels(listed) { pcmDirect(AudioFormat.ENCODING_PCM_FLOAT, it) }
        val as16 = pcmChannels(listed) { pcmDirect(AudioFormat.ENCODING_PCM_16BIT, it) }
        val found = Found(soundbar = true, carrier = carrier, formats = passable(advertised, carrier) { it in raw },
            pcmChannels = maxOf(asFloat, as16), pcmFloat = asFloat >= as16)
        Timber.i("audio passthrough: hdmi=%s advertised=%s iec61937=%s raw=%s pcm=%s listed, %d unmixed -> %s%s%s", hdmi.map { it.type }, advertised, carrier,
            raw.map { it.mpv }, listed.sorted(), found.pcmChannels, found.formats.map { it.mpv }, if (found.raw) " as raw frames" else "",
            if (found.encodeSurround) ", other surround as Dolby Digital" else "")
        return found
    }

    /**
     * Which sound output this is (the HDMI devices' names and advertised encodings) and
     * how it is sent to ([raw]): a passthrough failure is remembered per output and per
     * way of sending, so a new soundbar starts clean, and so does the other way.
     */
    fun outputKey(context: Context, raw: Boolean): String {
        val am = context.getSystemService(AudioManager::class.java) ?: return ""
        return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.type in hdmiTypes }
            .joinToString(";") { d -> "${d.type}:${d.productName}:${d.encodings.sorted().joinToString(",")}" } + outputKeyEnd(raw)
    }

    internal fun outputKeyEnd(raw: Boolean): String = if (raw) "|raw" else ""

    /** What to pass through, and how, for a [setting] ("auto" | "off"). */
    fun forSetting(context: Context, setting: String): Found =
        if (setting == "off") Found(soundbar = false, carrier = false, formats = emptyList()) else look(context)

    /** One profile of a sound output: an encoding and the channel counts it lists for it. */
    internal data class Profile(val encoding: Int, val channels: Set<Int>)

    private val pcmEncodings = setOf(AudioFormat.ENCODING_PCM_16BIT, AudioFormat.ENCODING_PCM_FLOAT,
        AudioFormat.ENCODING_PCM_24BIT_PACKED, AudioFormat.ENCODING_PCM_32BIT)

    /**
     * The channel counts a sink lists for PCM itself. A soundbar on HDMI ARC lists six
     * channels for Dolby Digital and two for PCM: its six are not PCM's.
     */
    internal fun pcmChannelCounts(profiles: List<Profile>): Set<Int> =
        profiles.filter { it.encoding in pcmEncodings }.flatMap { it.channels }.toSet()

    /**
     * The most channels of PCM that reach the output as they are sent: [listed] is what
     * the sink says it takes as PCM, and [direct] whether the audio system has an output
     * for PCM with that many channels that is not mixed. Both are needed: a sink's list
     * says nothing of the way there, and a track that goes through the device's mixer
     * comes out with the mixer's channels (two, on a television) whatever the sink takes.
     * What a device does behind such an output cannot be asked of it.
     */
    internal fun pcmChannels(listed: Set<Int>, direct: (Int) -> Boolean): Int =
        listOf(8, 6).firstOrNull { n -> listed.any { it >= n } && direct(n) } ?: 0

    /** A device's profiles: one by one from Android 12; before, only as one list of encodings and one of channel counts. */
    private fun profilesOf(device: AudioDeviceInfo): List<Profile> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            device.audioProfiles.map { p ->
                Profile(p.format, (p.channelMasks.map { Integer.bitCount(it) } + p.channelIndexMasks.map { Integer.bitCount(it) }).toSet())
            }
        } else {
            // Which counts belong to which encoding is not told: all of them to each.
            device.encodings.map { Profile(it, device.channelCounts.toSet()) }
        }

    /** The setting's "Auto" choice, with what it comes to on this device. */
    fun autoLabel(found: Found): String = when {
        !found.soundbar -> "Auto (no soundbar found)"
        found.formats.isEmpty() && !found.carrier -> "Auto (not possible on this device)"
        found.formats.isEmpty() -> "Auto (nothing the soundbar takes)"
        else -> "Auto (" + found.formats.joinToString(", ") { it.label } + (if (found.encodeSurround) "; other surround as Dolby Digital" else "") + ")"
    }
}
