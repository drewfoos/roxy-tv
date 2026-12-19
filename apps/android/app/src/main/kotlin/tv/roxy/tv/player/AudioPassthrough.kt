package tv.roxy.tv.player

import android.content.Context
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Build
import timber.log.Timber

/**
 * What the sound output takes: which compressed formats go to it as they are (a soundbar or
 * receiver on HDMI: mpv `audio-spdif`), and how many channels of PCM reach it unmixed. It
 * is asked of the output sound goes to now, not of every output that is plugged in. With
 * no HDMI sound output in use (a phone, a television on its own speakers, headphones)
 * everything is decoded on the device as before.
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
     * What the sound output was found to be. [soundbar]: sound goes to an HDMI output;
     * [carrier]: the device takes an IEC 61937 stream on it; [formats]: what is passed
     * through. [pcmChannels]: the most channels of PCM that reach it unmixed (0: no more
     * than stereo is known to), as [pcmFloat] or 16-bit, at [pcmRates]. [key]: which output
     * it is, for what is remembered of it. [about]: the same for people, in one line.
     * [device]: where sound goes, whatever it takes (see [SoundOutput.device]).
     */
    data class Found(
        val soundbar: Boolean,
        val carrier: Boolean,
        val formats: List<Format>,
        val pcmChannels: Int = 0,
        val pcmFloat: Boolean = true,
        val pcmRates: Set<Int> = emptySet(),
        val key: String = "",
        val about: String = "",
        val device: String = "",
    ) {
        /**
         * Surround in a format the soundbar does not take is encoded to Dolby Digital
         * (see [SoundWay.AsDolbyDigital]): the soundbar takes Dolby Digital, and PCM with
         * six channels does not reach it unmixed. An output it does reach (a receiver)
         * gets the decoded sound itself and nothing is encoded.
         */
        val encodeSurround: Boolean get() = output().encodeSurround

        /**
         * The formats go out as their own frames, not as an IEC 61937 stream: the device
         * has no output for one. A television whose audio system has outputs for raw Dolby
         * Digital and DTS only (they are what its own apps use) refuses the stream when it
         * is opened (AudioFlinger -38).
         */
        val raw: Boolean get() = !carrier && formats.isNotEmpty()

        /**
         * This output as the player takes it. A passthrough failure is remembered per
         * output and per way of sending, so another soundbar starts clean, and so does the
         * other way.
         */
        fun output(): SoundOutput = SoundOutput(
            passthrough = formats.map { it.mpv }, raw = raw, pcmChannels = pcmChannels, pcmFloat = pcmFloat, pcmRates = pcmRates,
            key = if (formats.isEmpty()) "" else key + outputKeyEnd(raw), about = about, device = device,
        )
    }

    internal fun outputKeyEnd(raw: Boolean): String = if (raw) "|raw" else ""

    /**
     * The formats to pass through. [advertised]: the encodings the HDMI output lists (what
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

    /**
     * The HDMI outputs sound goes to: of the HDMI outputs that are there ([hdmi]), those
     * among the outputs sound is routed to now ([routed]). A soundbar that is plugged in
     * while the television plays on its own speakers is not where the sound goes. Before
     * Android 13 the device does not tell where it goes ([routed] null): all of them.
     */
    internal fun <T> routedSinks(hdmi: List<T>, routed: List<T>?): List<T> = if (routed == null) hdmi else hdmi.filter { it in routed }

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
     * The channels the sink says it takes as PCM, from the best source the Android version
     * has. [profiles]: its profiles one by one (Android 12 on). [plugMax]: the most PCM
     * channels the HDMI plug reported when it was connected (any version, where the device
     * reports it). [legacy]: before Android 12, without that report, a sink's encodings and
     * its channel counts come as two lists that cannot be told apart by format: they are
     * taken together only when nothing better is there.
     */
    internal fun listedPcmChannels(profiles: List<Profile>?, plugMax: Int?, legacy: List<Profile>): Set<Int> = when {
        profiles != null -> pcmChannelCounts(profiles)
        plugMax != null -> if (plugMax > 0) setOf(plugMax) else emptySet()
        else -> pcmChannelCounts(legacy)
    }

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

    /** The sample rates asked about: a track's own rate goes out as it is when it is one the unmixed output takes. */
    internal val pcmRateCandidates = listOf(44_100, 48_000, 88_200, 96_000, 176_400, 192_000)

    /** The rates at which PCM reaches the output unmixed: an output for 48 kHz says nothing of 44.1 or 96. */
    internal fun pcmRates(direct: (Int) -> Boolean): Set<Int> = pcmRateCandidates.filter(direct).toSet()

    private val hdmiTypes: Set<Int> = buildSet {
        add(AudioDeviceInfo.TYPE_HDMI)
        add(AudioDeviceInfo.TYPE_HDMI_ARC)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(AudioDeviceInfo.TYPE_HDMI_EARC)
    }

    // (Made when first asked for: the rules above are plain functions, tested without a device.)
    private val mediaAttributes: AudioAttributes by lazy {
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build()
    }

    /** Where a film's sound goes now; null where the device does not tell (before Android 13). */
    private fun routed(am: AudioManager): List<AudioDeviceInfo>? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) runCatching { am.getAudioDevicesForAttributes(mediaAttributes) }.getOrNull()?.takeIf { it.isNotEmpty() }
        else null

    /**
     * Where sound goes now, as one word to compare: the session looks at this while it
     * plays, because a change of route between outputs that both stay plugged in (the
     * television's speakers chosen over the soundbar) is told to nobody. Null where the
     * device does not tell.
     */
    fun route(context: Context): String? {
        val am = context.getSystemService(AudioManager::class.java) ?: return null
        return routed(am)?.joinToString(";") { "${it.type}:${it.id}:${it.encodings.sorted().joinToString(",")}" }
    }

    /** The formats the HDMI output in use accepts from the player; empty without one. */
    fun detect(context: Context): List<Format> = look(context).formats

    /** What the sound output is, and what it takes. */
    fun look(context: Context): Found {
        val none = Found(soundbar = false, carrier = false, formats = emptyList())
        val am = context.getSystemService(AudioManager::class.java) ?: return none.copy(about = "the sound outputs cannot be asked")
        val all = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).toList()
        val to = routed(am)
        val ids = routedSinks(all.filter { it.type in hdmiTypes }.map { it.id }, to?.map { it.id })
        val hdmi = all.filter { it.id in ids }
        if (hdmi.isEmpty()) {
            val names = (to ?: all).joinToString(", ") { nameOf(it) }.ifEmpty { "nothing" }
            return none.copy(about = "sound goes to $names: no soundbar or receiver in use, everything is decoded here", device = deviceKey(to.orEmpty()))
        }
        // A device's encoding list is what the soundbar's EDID advertises, and when it gives
        // one it is what the soundbar takes. Only an empty list ("not reported") falls back
        // to asking the audio system about each format.
        val advertised = hdmi.flatMap { it.encodings.toList() }.toSet()
        fun direct(encoding: Int, channelMask: Int, rate: Int = 48_000): Boolean =
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && runCatching {
                AudioTrack.isDirectPlaybackSupported(
                    AudioFormat.Builder().setEncoding(encoding).setSampleRate(rate).setChannelMask(channelMask).build(),
                    mediaAttributes,
                )
            }.getOrDefault(false)
        // The stream the player opens: IEC 61937, stereo mask, 48 kHz.
        val carrier = AudioFormat.ENCODING_IEC61937 in advertised || direct(AudioFormat.ENCODING_IEC61937, AudioFormat.CHANNEL_OUT_STEREO)
        // A track of the format's own frames: asked with the 5.1 mask and the stereo one,
        // as the player's sound output tries them.
        val raw = candidates.filter { direct(it.encoding, it.channelMask) || direct(it.encoding, AudioFormat.CHANNEL_OUT_STEREO) }
        // Decoded surround: the channels the sink itself lists for PCM, and of those what
        // the audio system has an output for that is not mixed (see pcmChannels), at which rates.
        val listed = hdmi.flatMap { listedPcmChannels(profilesOf(it), plugMaxChannels(context), legacyProfiles(it)) }.toSet()
        fun maskOf(channels: Int) = if (channels >= 8) AudioFormat.CHANNEL_OUT_7POINT1_SURROUND else AudioFormat.CHANNEL_OUT_5POINT1
        val asFloat = pcmChannels(listed) { direct(AudioFormat.ENCODING_PCM_FLOAT, maskOf(it)) }
        val as16 = pcmChannels(listed) { direct(AudioFormat.ENCODING_PCM_16BIT, maskOf(it)) }
        val pcm = maxOf(asFloat, as16)
        val float = asFloat >= as16
        val rates = if (pcm == 0) emptySet() else
            pcmRates { direct(if (float) AudioFormat.ENCODING_PCM_FLOAT else AudioFormat.ENCODING_PCM_16BIT, maskOf(pcm), it) }
        val formats = passable(advertised, carrier) { it in raw }
        // Dolby Digital Plus: asked and said, not used. mpv's stream to the soundbar carries
        // it at the output's own rate, which it needs four times of, and the raw frames of
        // Roxy's patch are Dolby Digital's and DTS's: E-AC-3 surround is decoded and encoded
        // to Dolby Digital. Whether the soundbar would take it as it is was never known.
        val eac3 = AudioFormat.ENCODING_E_AC3 in advertised ||
            direct(AudioFormat.ENCODING_E_AC3, AudioFormat.CHANNEL_OUT_5POINT1) || direct(AudioFormat.ENCODING_E_AC3, AudioFormat.CHANNEL_OUT_STEREO)
        val found = Found(
            soundbar = true, carrier = carrier, formats = formats, pcmChannels = pcm, pcmFloat = float, pcmRates = rates,
            key = hdmi.joinToString(";") { d -> "${d.type}:${d.productName}:${d.encodings.sorted().joinToString(",")}" },
            // Where the route is not told, the HDMI outputs taken stand for it.
            device = deviceKey(to ?: hdmi),
            about = about(hdmi.joinToString(", ") { nameOf(it) }, to != null, formats, carrier, listed, pcm, rates, eac3),
        )
        Timber.i("audio passthrough: hdmi=%s advertised=%s iec61937=%s raw=%s eac3=%s pcm=%s listed, %d unmixed at %s -> %s%s%s", hdmi.map { it.type }, advertised, carrier,
            raw.map { it.mpv }, eac3, listed.sorted(), found.pcmChannels, rates.sorted(), found.formats.map { it.mpv }, if (found.raw) " as raw frames" else "",
            if (found.encodeSurround) ", other surround as Dolby Digital" else "")
        return found
    }

    /** One line for people: which output, what it lists, and what that comes to. */
    internal fun about(name: String, routeKnown: Boolean, formats: List<Format>, carrier: Boolean, listed: Set<Int>, pcm: Int, rates: Set<Int>, eac3: Boolean = false): String {
        val takes = if (formats.isEmpty()) "takes neither Dolby Digital nor DTS from the player"
            else "takes " + formats.joinToString(", ") { it.label } + (if (carrier) " as an IEC 61937 stream" else " as raw frames")
        val surround = if (pcm >= 6) "PCM surround: $pcm channels unmixed at ${rates.sorted().joinToString("/") { "${it / 1000.0} kHz".replace(".0 kHz", " kHz") }}"
            else "PCM surround: no (it lists " + (if (listed.isEmpty()) "no PCM channels" else "PCM with ${listed.sorted().joinToString("/")} channels") +
                (if (listed.any { it >= 6 }) ", but the device has no unmixed way there)" else ")")
        val plus = if (eac3) "; it lists Dolby Digital Plus too (sent as Dolby Digital: the player sends no Dolby Digital Plus stream)" else ""
        return "$name" + (if (routeKnown) "" else " (where sound goes is not told by this Android: every HDMI output is taken)") + ": $takes; $surround$plus"
    }

    private fun nameOf(d: AudioDeviceInfo): String {
        val type = when (d.type) {
            AudioDeviceInfo.TYPE_HDMI -> "HDMI"
            AudioDeviceInfo.TYPE_HDMI_ARC -> "HDMI ARC"
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "the device's speakers"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth"
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> "headphones"
            AudioDeviceInfo.TYPE_LINE_DIGITAL -> "the digital output"
            AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET -> "USB"
            else -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && d.type == AudioDeviceInfo.TYPE_HDMI_EARC) "HDMI eARC" else "output ${d.type}"
        }
        val product = d.productName?.toString().orEmpty()
        return if (product.isEmpty() || product == Build.MODEL) type else "$type \"$product\""
    }

    /** A device's profiles one by one, from Android 12; null before, where it has none. */
    private fun profilesOf(device: AudioDeviceInfo): List<Profile>? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            device.audioProfiles.map { p ->
                Profile(p.format, (p.channelMasks.map { Integer.bitCount(it) } + p.channelIndexMasks.map { Integer.bitCount(it) }).toSet())
            }
        } else null

    /** Before Android 12: every listed channel count for every listed encoding (see [listedPcmChannels]). */
    private fun legacyProfiles(device: AudioDeviceInfo): List<Profile> = device.encodings.map { Profile(it, device.channelCounts.toSet()) }

    /**
     * The most PCM channels the HDMI plug reported (ACTION_HDMI_AUDIO_PLUG, kept by the
     * system since the plug was connected); null where the device made no such report.
     */
    private fun plugMaxChannels(context: Context): Int? = runCatching {
        val plug = context.registerReceiver(null, IntentFilter(AudioManager.ACTION_HDMI_AUDIO_PLUG)) ?: return null
        if (plug.getIntExtra(AudioManager.EXTRA_AUDIO_PLUG_STATE, 0) != 1) return null
        plug.getIntExtra(AudioManager.EXTRA_MAX_CHANNEL_COUNT, -1).takeIf { it >= 0 }
    }.getOrNull()

    /**
     * Where sound goes, as one word to keep the viewer's sound offset under (see
     * [SoundOutput.device]): the type and name of each output it is routed to (before
     * Android 13, which does not tell, the HDMI outputs in use; else none: "").
     */
    private fun deviceKey(routed: List<AudioDeviceInfo>): String =
        routed.joinToString(";") { "${it.type}:${it.productName}" }

    /** What to pass through, and how, for a [setting] ("auto" | "off"). */
    fun forSetting(context: Context, setting: String): Found =
        if (setting == "off") Found(soundbar = false, carrier = false, formats = emptyList(), about = "Soundbar Passthrough is off: everything is decoded here",
            device = context.getSystemService(AudioManager::class.java)?.let { routed(it) }?.let { deviceKey(it) }.orEmpty())
        else look(context)

    /**
     * The setting's "Auto" choice, with what it comes to on this device. [failed]: the
     * codecs (mpv's names) whose passthrough failed on this output and are decoded instead
     * (PassthroughMemory): named as such, so the setting does not say "Dolby Digital" for a
     * soundbar that gets it as stereo.
     */
    fun autoLabel(found: Found, failed: Set<String> = emptySet()): String = when {
        !found.soundbar -> "Auto (no soundbar found)"
        found.formats.isEmpty() && !found.carrier -> "Auto (not possible on this device)"
        found.formats.isEmpty() -> "Auto (nothing the soundbar takes)"
        else -> {
            val works = found.formats.filter { it.mpv !in failed }
            val not = found.formats.filter { it.mpv in failed }
            val sent = works.joinToString(", ") { it.label } + (if (found.copy(formats = works).encodeSurround) "; other surround as Dolby Digital" else "")
            val decoded = if (not.isEmpty()) "" else not.joinToString(", ") { it.label } + " decoded here: " + (if (not.size == 1) "it" else "they") + " did not play"
            "Auto (" + listOf(sent, decoded).filter { it.isNotEmpty() }.joinToString("; ") + ")"
        }
    }
}
