package tv.roxy.tv.data

import timber.log.Timber
import tv.roxy.tv.api.ApiException
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Changes saved in passing: a heart, the Watchlist, a watched mark, "Remove from Continue
 * Watching". The control shows the change at once (or the list does once it is saved) and
 * goes back when the server does not take it. One rule for all of them, on the phone and on
 * the TV (error audit 2026-12-20: EC-1, PV-5, TV-5, TV-14, PM-1): what did not take is SAID
 * where the person is, never only logged; and nothing says "done" before the server has it.
 *
 * Every such save that fails is told here ([tell]), and the shells say it: the phone in its
 * toast, the TV at the foot of the screen ([hear]). With nobody to hear (the app's pages
 * closed, a heart pressed in the car) the log has it, and the control goes back all the same.
 * Everything here is called on the main thread.
 */
class SaveFailures {
    /** What is said: [words], and what "Try again" does when there is a way to ([tryAgain]). */
    class Said(val words: String, val tryAgain: (() -> Unit)? = null)

    private val hearers = CopyOnWriteArrayList<(Said) -> Unit>()

    /** [hearer] is told every failed save from now on, until the returned handle is closed. */
    fun hear(hearer: (Said) -> Unit): AutoCloseable {
        hearers += hearer
        return AutoCloseable { hearers -= hearer }
    }

    /** [what] ("Couldn't mark it as watched") did not take, because of [t]: said to whoever hears. */
    fun tell(what: String, t: Throwable) {
        Timber.i("not saved: %s (%s)", what, t.message)
        say(Said(notSavedWords(what, t)))
    }

    /** Something the phone itself could not keep ([said], whole): said to whoever hears. */
    fun say(said: Said) {
        for (h in hearers) h(said)
    }
}

/**
 * What a person reads when a save did not take: what failed, then why, in words of its own:
 * "Couldn't mark it as watched. Roxy can't be reached right now." The server's own words
 * where it gave a person's sentence (a refusal it explains); the reference of a failure of the
 * server's own, so the owner can find it in the log; never a request's address or a raw body.
 */
fun notSavedWords(what: String, t: Throwable): String = "$what. ${whyNotSaved(t)}"

internal fun whyNotSaved(t: Throwable): String = when {
    t is ApiException && t.isUnauthorized -> "This device was signed out of Roxy."
    // (Short, so the reference is never what a toast's two lines cut off.)
    t is ApiException && !t.roxy -> "Roxy can't be reached right now."
    t is ApiException && t.code >= 500 && t.errorCode != "disk_full" -> "Roxy had a problem" + ((t.ref ?: referenceIn(t.message))?.let { " (reference $it)" } ?: "") + "."
    // A refusal the table of codes words (docs/api/errors.md): its words, the same everywhere.
    t is ApiException && t.errorCode != null -> tv.roxy.tv.api.errorWords(t).toString().replace("\n", " ")
    t is ApiException -> serverSentence(t) ?: "Roxy did not accept it."
    t is IOException -> "Roxy can't be reached right now."
    else -> "Try again in a moment."
}

/**
 * The server's own sentence in a refusal, when the message is one: a refusal read through
 * the helpers that keep only a request's line and body ("HTTP 409 POST /v1/…: {…}") holds
 * none fit to show.
 */
private fun serverSentence(e: ApiException): String? = e.message?.trim()?.takeIf { it.isNotEmpty() && !it.startsWith("HTTP ") }?.let { if (it.endsWith(".")) it else "$it." }

/** The server's reference for a failure of its own, as its answers name it ("… (reference 5e6f7a8b) …" or `"ref":"5e6f7a8b"`). */
internal fun referenceIn(text: String?): String? {
    if (text == null) return null
    return Regex("""reference ([0-9A-Za-z]{4,32})""").find(text)?.groupValues?.get(1)
        ?: Regex(""""ref"\s*:\s*"([0-9A-Za-z]{4,32})"""").find(text)?.groupValues?.get(1)
}
