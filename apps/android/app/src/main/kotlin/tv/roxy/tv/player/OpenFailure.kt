package tv.roxy.tv.player

private val HTTP_STATUS = Regex("""(?i)\b(?:HTTP error|Server returned) ([45])(\d\d|XX)\b""")

/**
 * The HTTP status in one of mpv's log lines about a refused open ("http: HTTP error 404 Not
 * Found", "Server returned 5XX Server Error reply"), or null when the line has none. ffmpeg
 * names some answers only by their class: those come back as 400 and 500.
 */
internal fun httpErrorStatus(line: String): Int? {
    val m = HTTP_STATUS.find(line) ?: return null
    return m.groupValues[1].toInt() * 100 + (m.groupValues[2].toIntOrNull() ?: 0)
}

/** What follows a used-up round of reconnects (see [afterAttemptsUsedUp]). */
internal enum class AfterAttempts { Wait, GiveUp }

/**
 * All the quick reconnects failed. The wait that follows asks an endpoint that answers
 * whenever the server is up, and then starts a fresh round, which is right for a server
 * that is away and wrong for one that is there and will not serve this stream (the file is
 * gone, the source was removed, the transcode cannot start): that was reopened for ever.
 *
 * So with the server answering ([serverUp]): a 4xx for the stream ([httpStatus], from the
 * last failed open) is its answer and asking again changes nothing; anything else (a 5xx, a
 * stream that opens and dies) gets one wait and one more round, and stops when that fails
 * too ([failedRounds] counts rounds used up with the server answering and no real playback
 * in between, this one included). A server that does not answer is waited for as before.
 */
internal fun afterAttemptsUsedUp(serverUp: Boolean, httpStatus: Int?, failedRounds: Int): AfterAttempts = when {
    !serverUp -> AfterAttempts.Wait
    httpStatus != null && httpStatus in 400..499 -> AfterAttempts.GiveUp
    failedRounds >= 2 -> AfterAttempts.GiveUp
    else -> AfterAttempts.Wait
}

/** What the player says when it stops trying ([httpStatus]: the server's answer, when it gave one): words, never a bare number. */
internal fun cannotOpenMessage(httpStatus: Int?): String = when {
    httpStatus == null -> "Roxy is there, but this video keeps failing. Press play to try again."
    httpStatus == 404 || httpStatus == 410 -> FILE_GONE
    httpStatus >= 500 -> "Roxy had a problem opening this video. Press play to try again."
    else -> "Roxy would not open this video. Press play to try again."
}

private const val FILE_GONE = "This video is no longer on the server."

/** What a person can do about a refused stream: ask again, sign in again, or only go back. */
enum class RefusalAction { TryAgain, SignIn, Back }

/**
 * The server answered and would not open the stream: [words] (the reference small under
 * them, see ErrorWords) and what the button does. [code]: what the start report says.
 */
data class Refusal(val words: tv.roxy.tv.api.ErrorWords, val action: RefusalAction, val code: String)

/** What the server said when it was asked why the stream would not open (RoxyApi.whyRefused). */
internal sealed interface Asked {
    /** The file itself opens: the refusal was the media token's or the conversion's. */
    data object FileFine : Asked
    /** The file's own refusal: its code, words and reference. */
    data class Refused(val e: tv.roxy.tv.api.ApiException) : Asked
    /** Nothing answered: the server is away. */
    data object Away : Asked
}

/** What the player does after a refused open (see [afterRefusedOpen]). */
internal sealed interface OpenStep {
    /** Open again at once ([freshToken]: a new media token first). */
    data class Reopen(val freshToken: Boolean) : OpenStep
    /** Open again after [ms], saying [words] meanwhile (null: quietly, the table's "quietly"). */
    data class Wait(val ms: Long, val words: String?) : OpenStep
    /** Stop and say why. */
    data class Refuse(val refusal: Refusal) : OpenStep
    /** The server is away: the reconnects and the wait for it, as for a dropped stream. */
    data object Away : OpenStep
}

/**
 * After an open the server refused with [status] (mpv's only word of it), with [asked] what
 * the server says of the file, [transcoding] whether a conversion was asked for, and
 * [tries] how many times this open was already asked again for the same cause. The player
 * used to take every refusal for a lost connection: a minute of "Lost connection to Roxy.
 * Reconnecting…", then "error 503, press play", and Play began the minute again (error
 * audit TV-1, TV-2, PV-2). Now the words follow docs/api/errors.md at once:
 * - signed out: say why, and lead to the sign-in (no more reconnects);
 * - the file gone: say so, and no "Try again" (asking again cannot help);
 * - the file unreadable or not media: the words and the reference, Try again;
 * - every conversion place taken: asked again after the server's wait, a few times, saying
 *   so ([CONVERSION_TRIES]), then the words with Try again;
 * - a refused media token: a fresh one, once more;
 * - a failure of the server's own: once more quietly, then the words with its reference.
 */
internal fun afterRefusedOpen(status: Int, asked: Asked, transcoding: Boolean, tries: Int): OpenStep {
    val e = (asked as? Asked.Refused)?.e
    if (asked is Asked.Away) return OpenStep.Away
    if (e != null) {
        if (!e.roxy) return OpenStep.Away
        val words = tv.roxy.tv.api.errorWords(e, doing = "opening this video")
        return when {
            e.isUnauthorized -> OpenStep.Refuse(Refusal(words, RefusalAction.SignIn, "unauthorized"))
            e.errorCode == "file_gone" || e.code == 404 || e.code == 410 -> OpenStep.Refuse(Refusal(tv.roxy.tv.api.ErrorWords(FILE_GONE, e.ref), RefusalAction.Back, "file_gone"))
            (e.errorCode == "busy" || e.retryAfterSec != null) && tries < QUIET_TRIES -> OpenStep.Wait(waitMs(e.retryAfterSec, 2_000), null)
            e.code >= 500 && e.errorCode == null && tries < QUIET_TRIES -> OpenStep.Wait(2_000, null)
            else -> OpenStep.Refuse(Refusal(words, RefusalAction.TryAgain, e.errorCode ?: "http ${e.code}"))
        }
    }
    // The file opens: what was refused is the token or the conversion.
    return when {
        status == 401 || status == 403 -> if (tries < QUIET_TRIES) OpenStep.Reopen(freshToken = true)
            else OpenStep.Refuse(Refusal(tv.roxy.tv.api.ErrorWords("Roxy would not open this video. Try again in a moment."), RefusalAction.TryAgain, "http $status"))
        // A conversion or a remux (the file itself opens): every place is taken.
        status == 503 -> if (tries < CONVERSION_TRIES) OpenStep.Wait(CONVERSIONS_FULL_WAIT_MS, CONVERSIONS_FULL_WAITING)
            else OpenStep.Refuse(Refusal(conversionsFullWords, RefusalAction.TryAgain, "conversions_full"))
        status == 429 -> if (tries < QUIET_TRIES) OpenStep.Wait(3_000, null)
            else OpenStep.Refuse(Refusal(tv.roxy.tv.api.ErrorWords("This device started too many videos at once. Wait a moment."), RefusalAction.TryAgain, "too_many_conversions"))
        status == 404 || status == 410 -> OpenStep.Refuse(Refusal(tv.roxy.tv.api.ErrorWords(FILE_GONE), RefusalAction.Back, "file_gone"))
        status >= 500 -> if (tries < QUIET_TRIES) OpenStep.Wait(2_000, null)
            else OpenStep.Refuse(Refusal(tv.roxy.tv.api.ErrorWords("Roxy had a problem opening this video. Try again in a moment."), RefusalAction.TryAgain, "http $status"))
        else -> OpenStep.Refuse(Refusal(tv.roxy.tv.api.ErrorWords("Roxy would not open this video. Try again in a moment."), RefusalAction.TryAgain, "http $status"))
    }
}

/** Whether a refused conversion of an item that was playing goes back to its file (PV-23): every place taken, or this device too quick. */
internal fun conversionRefused(step: OpenStep): Boolean =
    (step as? OpenStep.Refuse)?.refusal?.code.let { it == "conversions_full" || it == "too_many_conversions" } ||
        (step is OpenStep.Wait && step.words == CONVERSIONS_FULL_WAITING)

private fun waitMs(retryAfterSec: Int?, otherwise: Long): Long = retryAfterSec?.let { (it.coerceIn(1, 60)) * 1000L } ?: otherwise

/** Asked again quietly this many times before a refusal is said. */
internal const val QUIET_TRIES = 1
/** A conversion refused for every place taken: asked again this many times, the server's wait apart. */
internal const val CONVERSION_TRIES = 3
/** The server's Retry-After for conversions_full (refusals.go: conversionsFullWait). */
internal const val CONVERSIONS_FULL_WAIT_MS = 10_000L
internal const val CONVERSIONS_FULL_WAITING = "The server is converting as many videos as it can. Trying again in a moment…"
internal val conversionsFullWords = tv.roxy.tv.api.ErrorWords("The server is converting as many videos as it can. Try again when one ends, or choose Original quality.")

/** What the player says while a refused conversion of a playing video gives way to its file (PV-23). */
internal const val PLAYING_THE_ORIGINAL = "Roxy is busy converting other videos: playing the original file."

/**
 * Whether the answer to a failed open ([httpStatus]) says the media token was not taken
 * (401, 403): the server restarted and forgot it, or the sign-in it belonged to ended. The
 * app keeps a token per source for hours, so the reconnect that follows has to ask for a
 * new one first; with the kept one every attempt was refused the same way.
 */
internal fun tokenRefused(httpStatus: Int?): Boolean = httpStatus == 401 || httpStatus == 403
