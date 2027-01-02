package tv.roxy.tv.listen

import tv.roxy.tv.api.ListenItem
import tv.roxy.tv.api.ListenItemPage
import tv.roxy.tv.api.ListenShow
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

// Lengths, days and what is said of an episode or a book, as plain words: the web's rules
// (apps/web/src/listen/text.ts, and its tests), so the two say the same of the same thing.

/** 754000 -> "12:34", 4530000 -> "1:15:30". */
fun clockOf(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600
    val m = s % 3600 / 60
    return if (h > 0) "%d:%02d:%02d".format(Locale.ROOT, h, m, s % 60) else "%d:%02d".format(Locale.ROOT, m, s % 60)
}

/** "34 min", "1 hr 12 min", "under a minute". */
fun lasts(ms: Long): String {
    val m = Math.round(ms / 60_000.0)
    return when {
        m < 1 -> "under a minute"
        m < 60 -> "$m min"
        m % 60 == 0L -> "${m / 60} hr"
        else -> "${m / 60} hr ${m % 60} min"
    }
}

/** What is left of it; null where its length is not known. */
fun leftOf(item: ListenItem, positionMs: Long = item.place?.positionMs ?: 0): Long? = item.lengthMs?.takeIf { it > 0 }?.let { (it - positionMs).coerceAtLeast(0) }

/** How much of it was heard, 0 to 1; null: nothing to draw a line for. */
fun shareOf(item: ListenItem): Float? {
    val whole = item.lengthMs?.takeIf { it > 0 } ?: return null
    return if (begun(item)) (item.place!!.positionMs.toFloat() / whole).coerceIn(0.01f, 1f) else null
}

fun begun(item: ListenItem): Boolean = item.place?.let { !it.finished && it.positionMs > 0 } == true
fun heard(item: ListenItem): Boolean = item.place?.finished == true

private val WEEKDAY = DateTimeFormatter.ofPattern("EEEE", Locale.US)
private val DAY = DateTimeFormatter.ofPattern("MMM d", Locale.US)
private val DAY_OF_YEAR = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)

/** An instant as the server writes it, in milliseconds; 0 when it is none. */
fun instantMs(iso: String?): Long = if (iso.isNullOrEmpty()) 0 else runCatching { Instant.parse(iso).toEpochMilli() }.getOrDefault(0)

/** "Today", "Yesterday", "Tuesday" within the week, "Dec 14"; "Dec 14, 2024" where the day alone could be taken for a later one. */
fun dayOf(iso: String?, nowMs: Long = System.currentTimeMillis(), zone: ZoneId = ZoneId.systemDefault()): String {
    val at = instantMs(iso).takeIf { it > 0 } ?: return ""
    val day = Instant.ofEpochMilli(at).atZone(zone).toLocalDate()
    val today: LocalDate = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
    val ago = ChronoUnit.DAYS.between(day, today)
    return when {
        ago == 0L -> "Today"
        ago == 1L -> "Yesterday"
        ago in 2..6 -> WEEKDAY.format(day)
        day.year == today.year || ago in 1..299 -> DAY.format(day)
        else -> DAY_OF_YEAR.format(day)
    }
}

/** Which one of its show it is: "S2 E14", "E14", "Trailer", "Bonus". */
fun numberOf(item: ListenItem): String = when {
    item.part == "trailer" -> "Trailer"
    item.part == "bonus" -> "Bonus"
    item.number.isNullOrEmpty() -> ""
    (item.season ?: 0) > 0 -> "S${item.season} E${item.number}"
    else -> "E${item.number}"
}

/** How long it is, or how much is left of one that was begun, or that it was heard. */
fun howLong(item: ListenItem): String {
    if (heard(item)) return "Played"
    val at = item.place?.positionMs ?: 0
    val left = leftOf(item, at) ?: return ""
    return when {
        at <= 0 -> lasts(left)
        left < 60_000 -> "Under a minute left"
        else -> lasts(left) + " left"
    }
}

/** Whose it is: the show of an episode, the writer of a book. */
fun byOf(item: ListenItem): String = if (item.isBook) item.author.orEmpty() else item.showTitle ?: item.author.orEmpty()
fun byOf(item: ListenItemPage): String = byOf(item.item)

/** 1.25 -> "1.25×", 1 -> "1×". */
fun speedText(speed: Float): String = "%.2f".format(Locale.ROOT, speed).trimEnd('0').trimEnd('.') + "×"

/** What a screen reader says of it. */
fun speedSaid(speed: Float): String = speedText(speed).dropLast(1) + " times as fast"

/**
 * The line under an episode in a list: the day, how long, and its show ([withShow]; else its
 * number in the show). The show is last: a narrow row cuts the end, and its cover says it too.
 */
fun factsOf(item: ListenItem, withShow: Boolean = true, nowMs: Long = System.currentTimeMillis()): String = when {
    item.isBook -> listOf(howLong(item), byOf(item))
    withShow -> listOf(dayOf(item.publishedAt, nowMs), howLong(item), byOf(item))
    else -> listOf(numberOf(item), dayOf(item.publishedAt, nowMs), howLong(item))
}.filter { it.isNotEmpty() }.joinToString(" · ")

/** The line under a show: how many are new, or how many there are. */
fun showFacts(s: ListenShow): String = when {
    s.new > 0 -> if (s.new > 99) "99+ new" else "${s.new} new"
    s.episodes == 1 -> "1 episode"
    s.episodes > 1 -> "${"%,d".format(Locale.US, s.episodes)} episodes"
    else -> s.author.orEmpty()
}

/** What the trouble of a show is, in words; empty: none. */
fun troubleOf(trouble: String?): String = when (trouble) {
    null, "" -> ""
    "gone" -> "Its server says this podcast has ended. What is here stays."
    "missing" -> "Its server doesn't have it at that address any more. What is here stays."
    "locked" -> "Its server doesn't let Roxy in any more. If it's a paid podcast, its address may have changed."
    "no_feed" -> "What its server sends isn't a podcast right now. Roxy keeps trying."
    "too_large" -> "Its list of episodes is too large to read."
    else -> "Its server isn't answering right now. Roxy keeps trying."
}
