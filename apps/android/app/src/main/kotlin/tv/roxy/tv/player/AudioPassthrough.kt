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

    // Only what mpv's audiotrack output can pass through: it wraps every format as IEC 61937
    // on a stereo channel mask at the output's native rate (ao_audiotrack.c in mpv 0.41).
    // E-AC3 needs a 192 kHz carrier and TrueHD / DTS-HD MA an 8-channel HBR link, which it
    // does not set up; they are decoded here.
    internal val candidates = listOf(
        Format("ac3", "Dolby Digital", AudioFormat.ENCODING_AC3, AudioFormat.CHANNEL_OUT_5POINT1),
        Format("dts", "DTS", AudioFormat.ENCODING_DTS, AudioFormat.CHANNEL_OUT_5POINT1),
    )

    /**
     * What the sound outputs were found to be. [soundbar]: an HDMI sound output is there;
     * [carrier]: the device takes an IEC 61937 stream on it; [formats]: what is passed through.
     */
    data class Found(val soundbar: Boolean, val carrier: Boolean, val formats: List<Format>)

    /**
     * The formats to pass through. [advertised]: the encodings the HDMI outputs list (what
     * the soundbar's EDID says; empty = not reported). [carrier]: the device takes an
     * IEC 61937 stream, which is the only form the player sends. [direct] asks the audio
     * system about one format, for when nothing is advertised.
     *
     * Without [carrier] nothing can be passed through, whatever the soundbar takes: a
     * television whose audio system has outputs for raw Dolby Digital and DTS only (they
     * are what its own apps use) refuses the player's stream when it is opened.
     */
    internal fun passable(advertised: Set<Int>, carrier: Boolean, direct: (Format) -> Boolean): List<Format> = when {
        !carrier -> emptyList()
        advertised.isNotEmpty() -> candidates.filter { it.encoding in advertised }
        else -> candidates.filter(direct)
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
        val found = passable(advertised, carrier) { direct(it.encoding, it.channelMask) }
        Timber.i("audio passthrough: hdmi=%s advertised=%s iec61937=%s -> %s", hdmi.map { it.type }, advertised, carrier, found.map { it.mpv })
        return Found(soundbar = true, carrier = carrier, formats = found)
    }

    /**
     * Which sound output this is (the HDMI devices' names and advertised encodings): a
     * passthrough failure is remembered per output, so a new soundbar starts clean.
     */
    fun outputKey(context: Context): String {
        val am = context.getSystemService(AudioManager::class.java) ?: return ""
        return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.type in hdmiTypes }
            .joinToString(";") { d -> "${d.type}:${d.productName}:${d.encodings.sorted().joinToString(",")}" }
    }

    /** The formats to pass through for a [setting] ("auto" | "off"). */
    fun forSetting(context: Context, setting: String): List<Format> = if (setting == "off") emptyList() else detect(context)

    /** The setting's "Auto" choice, with what it comes to on this device. */
    fun autoLabel(found: Found): String = when {
        !found.soundbar -> "Auto (no soundbar found)"
        !found.carrier -> "Auto (not possible on this device)"
        found.formats.isEmpty() -> "Auto (nothing the soundbar takes)"
        else -> "Auto (" + found.formats.joinToString(", ") { it.label } + ")"
    }
}
