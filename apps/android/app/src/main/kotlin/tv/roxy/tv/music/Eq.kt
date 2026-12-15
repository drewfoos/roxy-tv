package tv.roxy.tv.music

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * The equalizer's setting and what its filters do, by the web player's rules (eq.ts; the
 * cases of eq.test.ts are EqTest's). A setting is a list of filters as AutoEq and
 * Equalizer APO write them (a peak, a low shelf, a high shelf: a frequency, a gain, a Q)
 * and a preamp that makes room for what they add. It is kept on the device in the shape
 * the web keeps it in, and is the listener's own: the server knows nothing of it.
 */

@Serializable
enum class EqType {
    @SerialName("peak") Peak,
    @SerialName("lowshelf") LowShelf,
    @SerialName("highshelf") HighShelf,
}

/** One filter: what kind, where ([hz]), by how much (dB), and how wide (a higher [q] is narrower). */
@Serializable
data class EqFilter(val type: EqType = EqType.Peak, val hz: Double, val gain: Double, val q: Double)

/**
 * The equalizer as it is set. [preset]: a preset's id, "custom" (filters of the listener's
 * own making, or pasted), or "none". [auto]: the preamp is worked out ([safePreamp]: as
 * much down as the filters go up), which is what it is unless the listener set one lower.
 */
@Serializable
data class EqSetting(
    val on: Boolean = false, val preset: String = "none", val preamp: Double = 0.0, val filters: List<EqFilter> = emptyList(),
    val name: String? = null, val auto: Boolean = true,
)

val EQ_OFF = EqSetting()

/** No setting has more filters than this (the pasted ones are cut here). */
const val EQ_MAX_FILTERS = 32

/** The bounds of a filter's numbers: what is outside them makes no filter. */
const val EQ_MIN_HZ = 10.0
const val EQ_MAX_HZ = 24_000.0
const val EQ_MAX_GAIN = 30.0
const val EQ_MIN_Q = 0.05
const val EQ_MAX_Q = 50.0

/** A shelf that is given no Q is the plain shelf. */
val EQ_SHELF_Q = sqrt(0.5)

fun validFilter(f: EqFilter): Boolean =
    f.hz in EQ_MIN_HZ..EQ_MAX_HZ && f.gain.isFinite() && abs(f.gain) <= EQ_MAX_GAIN && f.q in EQ_MIN_Q..EQ_MAX_Q

/** A setting as text is read: its preamp, when it says one, and its filters. */
data class EqText(val preamp: Double?, val filters: List<EqFilter>)

private val KINDS = mapOf("PK" to EqType.Peak, "PEQ" to EqType.Peak, "LS" to EqType.LowShelf, "LSC" to EqType.LowShelf, "LSQ" to EqType.LowShelf, "HS" to EqType.HighShelf, "HSC" to EqType.HighShelf, "HSQ" to EqType.HighShelf)
private val PREAMP = Regex("^preamp\\s*:\\s*(-?[\\d.,]+)\\s*dB", RegexOption.IGNORE_CASE)
private val FILTER = Regex("^filter(?:\\s+\\d+)?\\s*:\\s*(ON|OFF)\\s+([A-Z]+)\\s+(.*)$", RegexOption.IGNORE_CASE)
private val FC = Regex("Fc\\s+(-?[\\d.,]+)\\s*Hz", RegexOption.IGNORE_CASE)
private val GAIN = Regex("Gain\\s+(-?[\\d.,]+)\\s*dB", RegexOption.IGNORE_CASE)
private val Q = Regex("\\bQ\\s+(-?[\\d.,]+)", RegexOption.IGNORE_CASE)

private fun number(text: String?): Double = text?.replace(',', '.')?.toDoubleOrNull() ?: Double.NaN

/**
 * Reads a setting as AutoEq and Equalizer APO write it:
 *
 *   Preamp: -6.1 dB
 *   Filter 1: ON LSC Fc 105 Hz Gain 7.1 dB Q 0.70
 *   Filter 2: ON PK Fc 119 Hz Gain -2.7 dB Q 0.23
 *
 * Filters that are switched off, of a kind not known here, or with numbers that make no
 * filter are left out. Null when the text holds no filter at all. A shelf without a Q
 * gets the plain shelf's. Without a Preamp line the preamp is null: the caller works out
 * a safe one ([safePreamp]).
 */
fun parseEq(text: String): EqText? {
    var preamp: Double? = null
    val filters = ArrayList<EqFilter>()
    for (raw in text.split("\n")) {
        val line = raw.trim()
        val pre = PREAMP.find(line)
        if (pre != null) {
            val v = number(pre.groupValues[1])
            if (v.isFinite()) preamp = max(-30.0, min(30.0, v))
            continue
        }
        val m = FILTER.find(line) ?: continue
        if (m.groupValues[1].uppercase() != "ON") continue
        val type = KINDS[m.groupValues[2].uppercase()] ?: continue
        val rest = m.groupValues[3]
        val hz = number(FC.find(rest)?.groupValues?.get(1))
        val gain = number(GAIN.find(rest)?.groupValues?.get(1))
        val qText = Q.find(rest)?.groupValues?.get(1)
        val q = if (qText == null) (if (type == EqType.Peak) Double.NaN else EQ_SHELF_Q) else number(qText)
        if (!(hz >= EQ_MIN_HZ && hz <= EQ_MAX_HZ) || !gain.isFinite() || abs(gain) > EQ_MAX_GAIN || !(q >= EQ_MIN_Q && q <= EQ_MAX_Q)) continue
        if (gain == 0.0) continue
        filters += EqFilter(type, hz, gain, q)
        if (filters.size == EQ_MAX_FILTERS) break
    }
    return if (filters.isEmpty()) null else EqText(preamp, filters)
}

/** A setting as text, the way it is read. */
fun formatEq(preamp: Double, filters: List<EqFilter>): String {
    fun kind(t: EqType) = when (t) { EqType.Peak -> "PK"; EqType.LowShelf -> "LSC"; EqType.HighShelf -> "HSC" }
    val lines = ArrayList<String>()
    lines += "Preamp: " + "%.1f".format(java.util.Locale.ROOT, preamp) + " dB"
    filters.forEachIndexed { i, f ->
        lines += "Filter ${i + 1}: ON ${kind(f.type)} Fc ${Math.round(f.hz)} Hz Gain " + "%.1f".format(java.util.Locale.ROOT, f.gain) + " dB Q " + "%.2f".format(java.util.Locale.ROOT, f.q)
    }
    return lines.joinToString("\n")
}

/** A filter's numbers at a sample rate: what goes forward (b) and what comes back (a). */
class Biquad(val b0: Double, val b1: Double, val b2: Double, val a0: Double, val a1: Double, val a2: Double)

/**
 * A filter's numbers at a sample rate (the Audio EQ Cookbook's). Null where the filter
 * cannot be made at that rate: its frequency is at or past half of it.
 */
fun biquad(f: EqFilter, rate: Double): Biquad? {
    if (!(f.hz > 0) || f.hz >= rate / 2 || !(f.q > 0)) return null
    val a = 10.0.pow(f.gain / 40)
    val w = 2 * PI * f.hz / rate
    val c = cos(w)
    val alpha = sin(w) / (2 * f.q)
    if (f.type == EqType.Peak) return Biquad(1 + alpha * a, -2 * c, 1 - alpha * a, 1 + alpha / a, -2 * c, 1 - alpha / a)
    val s = 2 * sqrt(a) * alpha
    return if (f.type == EqType.LowShelf) Biquad(
        a * (a + 1 - (a - 1) * c + s), 2 * a * (a - 1 - (a + 1) * c), a * (a + 1 - (a - 1) * c - s),
        a + 1 + (a - 1) * c + s, -2 * (a - 1 + (a + 1) * c), a + 1 + (a - 1) * c - s,
    ) else Biquad(
        a * (a + 1 + (a - 1) * c + s), -2 * a * (a - 1 + (a + 1) * c), a * (a + 1 + (a - 1) * c - s),
        a + 1 - (a - 1) * c + s, 2 * (a - 1 - (a + 1) * c), a + 1 - (a - 1) * c - s,
    )
}

/** What one filter does to a frequency, in dB. */
private fun gainAt(q: Biquad, hz: Double, rate: Double): Double {
    val w = 2 * PI * hz / rate
    val c1 = cos(w)
    val s1 = sin(w)
    val c2 = cos(2 * w)
    val s2 = sin(2 * w)
    val nr = q.b0 + q.b1 * c1 + q.b2 * c2
    val ni = -(q.b1 * s1 + q.b2 * s2)
    val dr = q.a0 + q.a1 * c1 + q.a2 * c2
    val di = -(q.a1 * s1 + q.a2 * s2)
    return 10 * log10((nr * nr + ni * ni) / (dr * dr + di * di))
}

/** What the filters together do to a frequency, in dB (the preamp not counted). */
fun filtersDb(filters: List<EqFilter>, hz: Double, rate: Double): Double {
    var db = 0.0
    for (f in filters) biquad(f, rate)?.let { db += gainAt(it, hz, rate) }
    return db
}

/** The frequencies a curve is looked at: from 20 Hz to 20 kHz, evenly by pitch. */
fun curveFrequencies(count: Int = 160): List<Double> = List(count) { i -> 20 * 1000.0.pow(i.toDouble() / (count - 1)) }

/** The most the filters add anywhere that is heard, in dB (0 when they only take away). */
fun peakDb(filters: List<EqFilter>, rate: Double): Double {
    var top = 0.0
    // Across the range, and at every filter's own frequency: a narrow peak (Q 50 is 2% of its frequency wide)
    // stands between two of the frequencies looked at, which are 1.75% apart.
    for (hz in curveFrequencies(400) + filters.map { it.hz }) if (hz < rate / 2) top = max(top, filtersDb(filters, hz, rate))
    return top
}

/**
 * The preamp that leaves room for what the filters add: as much down as they go up at
 * their highest, to a tenth of a dB (never up).
 */
fun safePreamp(filters: List<EqFilter>, rate: Double = 48_000.0): Double {
    // (Less a millionth: at a filter's own frequency its gain is exactly what it says, give or take the last
    // digit of a float, and 6.000000000000001 dB was given 6.1 of room.)
    val v = -ceil(peakDb(filters, rate) * 10 - 1e-6) / 10
    return if (v == 0.0) 0.0 else v
}

/**
 * A preamp somebody gave (in a pasted setting, or set by hand): never more than leaves
 * room for what the filters add. The equalizer comes after the volume control, so a
 * setting that said "Preamp: 30 dB" with a filter of +30 would be sixty decibels over
 * whatever the volume was set to, the moment it was used.
 */
fun boundedPreamp(given: Double, filters: List<EqFilter>, rate: Double = 48_000.0): Double = max(-30.0, min(given, safePreamp(filters, rate)))

/**
 * A setting as it may be used: filters that are none left out, no more of them than a
 * setting may have, the preamp bounded (or worked out, where it is the worked-out one or
 * none was kept), the name short. A setting with no filter left is flat: it does nothing
 * whether it is on or not, and keeps only whether it is on.
 */
fun readEq(s: EqSetting, preampKept: Boolean = true): EqSetting {
    val filters = s.filters.filter(::validFilter).take(EQ_MAX_FILTERS)
    if (filters.isEmpty()) return EqSetting(on = s.on)
    val preamp = if (s.auto || !preampKept || !s.preamp.isFinite()) safePreamp(filters) else boundedPreamp(s.preamp, filters)
    return EqSetting(s.on, s.preset.ifEmpty { "custom" }, preamp, filters, s.name?.takeIf { it.isNotEmpty() }?.take(80), s.auto)
}

private val eqJson = Json { ignoreUnknownKeys = true; explicitNulls = false; encodeDefaults = true }

/** The setting as it is kept on the device, and read back from there (anything that cannot be read: off). */
fun eqToText(s: EqSetting): String = eqJson.encodeToString(EqSetting.serializer(), s)
fun eqFromText(text: String?): EqSetting = if (text.isNullOrEmpty()) EQ_OFF else runCatching { readEq(eqJson.decodeFromString(EqSetting.serializer(), text)) }.getOrDefault(EQ_OFF)

/** [s] with other filters: the preamp follows them (worked out, or the one set by hand held to what they leave room for), and it is the listener's own setting from here. */
fun withFilters(s: EqSetting, filters: List<EqFilter>): EqSetting =
    readEq(s.copy(filters = filters.take(EQ_MAX_FILTERS), preset = "custom", name = null)).let { if (filters.isEmpty()) it.copy(preset = "none") else it }

/** A frequency in a few signs: "105 Hz", "1.2 kHz", "10 kHz". */
fun hzWords(hz: Double): String = when {
    hz < 100 -> "%.1f".format(java.util.Locale.ROOT, hz).removeSuffix(".0") + " Hz"
    hz < 1000 -> Math.round(hz).toString() + " Hz"
    hz < 10_000 -> "%.2f".format(java.util.Locale.ROOT, hz / 1000).trimEnd('0').removeSuffix(".") + " kHz"
    else -> "%.1f".format(java.util.Locale.ROOT, hz / 1000).removeSuffix(".0") + " kHz"
}

/** A gain with its sign: "+3.0 dB", "-2.5 dB", "0.0 dB". */
fun dbWords(db: Double): String = (if (db > 0.04) "+" else "") + "%.1f".format(java.util.Locale.ROOT, if (abs(db) < 0.05) 0.0 else db) + " dB"
