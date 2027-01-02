package tv.roxy.tv.api

import java.io.IOException

/**
 * What a person reads when something failed: [text], and the server's reference [ref] for
 * a failure the server logged, which is shown small under the words ("Reference 6004615f")
 * so a report to the server's owner can be found in its log (error audit 2026-12-20, D3).
 */
data class ErrorWords(val text: String, val ref: String? = null) {
    /** As one text, for a place that shows one: the words, and the reference on a line of its own. */
    override fun toString(): String = if (ref == null) text else "$text\n$REFERENCE $ref"

    companion object {
        /** The word that begins the reference's line. */
        const val REFERENCE = "Reference"

        /** [shown] (an [ErrorWords] as one text) taken apart again: the words, and the reference when it has one. */
        fun of(shown: String): ErrorWords {
            val i = shown.lastIndexOf("\n$REFERENCE ")
            if (i < 0) return ErrorWords(shown)
            return ErrorWords(shown.substring(0, i), shown.substring(i + REFERENCE.length + 2).trim().ifEmpty { null })
        }
    }
}

/** Words for a failure that is not the server's answer at all: nothing answered, or not in time. */
const val AWAY_WORDS = "Can't reach Roxy right now."
const val SLOW_WORDS = "Roxy didn't answer in time. Try again in a moment."
const val NOT_ROXY_WORDS = "Something other than Roxy answered at this address."
const val NO_ROOM_WORDS = "There's no room left on this device."
const val SIGNED_OUT_WORDS = "You're signed out. Sign in again."

/**
 * An answer that came back whole and is not Roxy's JSON (a captive portal, a web page, a
 * half-started server): its words say so, and never the address or the path asked.
 */
class NotRoxyAnswer(cause: Throwable? = null) : IOException(NOT_ROXY_WORDS, cause)

/**
 * The words of every failure the app shows, in ONE place: the table of codes in the
 * server's docs/api/errors.md, the same words on the web, the phone and the TV
 * (ErrorWordsTableTest reads that table and holds these words to it).
 *
 * - The server answered with a code: the table's words for it ([doing] names what was being
 *   done, "loading the library", for the server's own failure; [admin] gets the words an
 *   admin can act on where the table has them; [song] for the play refusals of a song).
 * - It answered with no code: its own sentence for a 4xx, the server_error words for a 5xx.
 * - Something not Roxy answered (a proxy's page), or nothing did: the server can't be reached.
 *
 * Never a request's line, a path, a body or an address.
 */
fun errorWords(t: Throwable, doing: String? = null, admin: Boolean = false, song: Boolean = false): ErrorWords = when (t) {
    is ApiException -> apiWords(t, doing, admin, song)
    is NotRoxyAnswer -> ErrorWords(NOT_ROXY_WORDS)
    is java.net.SocketTimeoutException -> ErrorWords(SLOW_WORDS)
    is IOException -> if (noRoom(t)) ErrorWords(NO_ROOM_WORDS) else ErrorWords(AWAY_WORDS)
    // The app's own sentences (a file that is not a listening history): as they are.
    else -> ErrorWords(t.message?.takeIf { it.isNotBlank() } ?: "Something went wrong. Try again in a moment.")
}

/** A write on this device that failed for want of room (ENOSPC, EDQUOT). */
internal fun noRoom(t: Throwable): Boolean {
    var e: Throwable? = t
    while (e != null) {
        val m = e.message.orEmpty()
        if ("ENOSPC" in m || "EDQUOT" in m || "No space left" in m) return true
        e = e.cause
    }
    return false
}

/** Every code of docs/api/errors.md the app has words for (ErrorWordsTableTest: the table and this list agree). */
val KNOWN_CODES: Set<String> = setOf(
    "unauthorized", "profile_gone", "client_too_old", "too_many_wrong_passwords", "link_expired", "setup_code",
    "server_error", "disk_full", "busy",
    "rate_limited", "too_many_at_once", "body_timeout", "poll_replaced", "check_running",
    "file_gone", "file_replaced", "file_unreadable", "not_media", "conversions_full", "too_many_conversions", "conversions_busy", "cannot_convert", "waveform_busy", "downloads_busy",
    "discover_not_set_up", "requests_not_set_up", "no_source",
    "upstream_away", "upstream_key", "upstream_error", "source_away", "source_key", "source_later", "not_a_source", "source_cannot", "trakt_key",
    "too_many_profiles", "not_a_title", "too_many_ids", "too_many_songs", "too_many_playlists", "playlist_full", "playlists_full",
    "too_many_entries", "import_full", "too_many_aliases", "unknown_artist", "unknown_time_zone",
    "in_library", "too_many_gets", "unknown_song", "too_many_hidden", "not_found",
    "listen_address", "listen_no_podcast", "listen_gone", "listen_locked", "listen_too_large", "listen_away", "listen_no_sound", "listen_book_gone", "listen_no_list",
)

/** The words of a sign-out by its `reason` (docs/api/errors.md, "The reason of unauthorized"); none known: the plain words. */
fun signedOutWords(reason: String?): String = when (reason) {
    "removed" -> "This device was signed out from another device. Sign in again."
    "password" -> "You were signed out because the password was changed. Sign in with the new password."
    "idle" -> "You were signed out because this device wasn't used for six months. Sign in again."
    "signed_out" -> "You signed out on this device. Sign in again."
    "account_disabled" -> "This account has been turned off. Ask the server's owner."
    "account_deleted" -> "This account no longer exists on this server."
    else -> SIGNED_OUT_WORDS
}

/** A wait in seconds as people say it: "30 seconds", "a minute", "5 minutes" (the server's Retry-After). */
fun waitWords(seconds: Int?): String {
    val s = seconds?.coerceAtLeast(1) ?: return "a moment"
    return when {
        s == 1 -> "1 second"
        s < 60 -> "$s seconds"
        s < 120 -> "a minute"
        s < 3600 -> "${(s + 59) / 60} minutes"
        s < 7200 -> "an hour"
        else -> "${(s + 3599) / 3600} hours"
    }
}

/** {Service} of the table: the service as people write it. */
fun serviceName(upstream: String?): String = when (upstream?.lowercase()) {
    "sonarr" -> "Sonarr"
    "radarr" -> "Radarr"
    "tmdb" -> "TMDB"
    "anilist" -> "AniList"
    null, "" -> "A service the server uses"
    else -> upstream.replaceFirstChar { it.uppercase() }
}

private fun apiWords(e: ApiException, doing: String?, admin: Boolean, song: Boolean): ErrorWords {
    // A proxy's page, not Roxy's answer: the server cannot be reached (the table's rule).
    if (!e.roxy) return ErrorWords(AWAY_WORDS)
    val ref = e.ref ?: referenceIn(e.message)
    val said = e.message?.trim().orEmpty()
    val own = said.ifEmpty { "Roxy didn't do that." }
    val service = serviceName(e.upstream)
    val problem = "Roxy had a problem${doing?.let { " $it" }.orEmpty()}. Try again in a moment."
    return when (e.errorCode) {
        // Signed in or not
        "unauthorized" -> ErrorWords(signedOutWords(e.reason))
        "profile_gone" -> ErrorWords("That profile no longer exists. Choose a profile.")
        "client_too_old" -> ErrorWords("This app is too old for this server. Update the app.")
        "too_many_wrong_passwords" -> ErrorWords("Too many wrong passwords. Try again in ${waitWords(e.retryAfterSec)}.")
        "link_expired" -> ErrorWords("This code has expired. Ask the TV for a new one.")
        "setup_code" -> ErrorWords(own)
        // The server's own failures
        "server_error" -> ErrorWords(problem, ref)
        "disk_full" -> ErrorWords("The server's disk is full, so this wasn't saved. The server's owner needs to make room.", ref)
        "busy" -> ErrorWords("Roxy is busy. Try again in a moment.")
        // Busy and limits that pass
        "rate_limited", "too_many_at_once" -> ErrorWords("Roxy is getting too many requests from this device. Try again in a moment.")
        "body_timeout" -> ErrorWords("The upload stopped. Try again.")
        "poll_replaced" -> ErrorWords(own)
        "check_running" -> ErrorWords("A check of the database is already running.")
        // Playing a video or a song
        "file_gone" -> ErrorWords(if (song) "This song is no longer on the server." else "This video is no longer on the server.")
        "file_replaced" -> ErrorWords("This video was replaced on the server. Playing the new file.")
        "file_unreadable" -> ErrorWords("The server can't read this file. The server's owner can see why.", ref)
        "not_media" -> ErrorWords("This file isn't a video or a song any more. The server's owner can see why.", ref)
        "conversions_full" -> ErrorWords("The server is converting as many videos as it can. Try again when one ends, or choose Original quality.")
        "too_many_conversions" -> ErrorWords("This device started too many videos at once. Wait a moment.")
        "conversions_busy" -> ErrorWords("Playing the original file: Roxy is busy converting.")
        "cannot_convert" -> ErrorWords("This song can't be converted, so its original file plays.")
        "waveform_busy" -> ErrorWords(own)
        "downloads_busy" -> ErrorWords("Too many downloads are under way. Try again when one has finished.")
        // Not set up
        "discover_not_set_up" -> ErrorWords(if (admin) "Discover needs a TMDB key: add one under Account → Server." else "Discover isn't set up on this server yet.")
        "requests_not_set_up" -> ErrorWords(if (admin) "Connect Sonarr and Radarr under Account → Server." else "Requests aren't set up on this server yet.")
        "no_source" -> ErrorWords("Music Discover isn't set up on this server.")
        // Another service
        "upstream_away" -> if (admin) ErrorWords("$service isn't answering. Check its address under Account → Server.", ref)
            else ErrorWords("$service isn't answering. Try again later.", ref)
        "upstream_key" -> ErrorWords("$service refused the server's key. The server's owner needs to enter it again.")
        "upstream_error" -> if (admin) ErrorWords(own + (e.detail?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()), ref)
            else ErrorWords("$service couldn't do this. The server's owner can see why.", ref)
        "source_away" -> ErrorWords("The music source isn't answering. Try again in a moment.")
        "source_key" -> ErrorWords("The music source refuses the server's key. The server's owner needs to fix it.")
        "source_later" -> ErrorWords("The music source is holding back for now. Try again later.")
        "not_a_source", "trakt_key" -> ErrorWords(own)
        "source_cannot" -> ErrorWords("The music source can't do that.")
        // Limits of what is saved
        "too_many_profiles" -> ErrorWords("An account has at most 6 profiles. Remove one to add another.")
        "not_a_title" -> ErrorWords("Only a show or a film can be on the Watchlist.")
        "too_many_songs" -> ErrorWords("That's more songs than a playlist holds.")
        "too_many_playlists" -> ErrorWords("You have as many playlists as a profile can have. Delete one to make another.")
        "playlist_full" -> ErrorWords("That playlist is full.")
        "playlists_full" -> ErrorWords("Your playlists are full. Remove some songs first.")
        "import_full" -> ErrorWords("That's as much listening history as a profile keeps.")
        "unknown_artist" -> ErrorWords("That artist isn't in the library.")
        "too_many_ids", "too_many_entries", "too_many_aliases", "unknown_time_zone" -> ErrorWords(own)
        // Music Discover
        "in_library" -> ErrorWords("That song is already in your library.")
        "unknown_song" -> ErrorWords("That suggestion isn't there any more. Open Discover again.")
        "too_many_hidden" -> ErrorWords("That's as many suggestions as can be hidden.")
        "too_many_gets", "not_found" -> ErrorWords(own)
        // Podcasts and audiobooks
        "listen_address" -> ErrorWords("That isn't an address. A podcast's looks like https://example.com/feed.xml.")
        "listen_no_podcast" -> ErrorWords("There's no podcast at that address.")
        "listen_gone" -> ErrorWords("Its server doesn't have this any more.")
        "listen_locked" -> ErrorWords("Its server doesn't let Roxy in. If it's a paid podcast, its address may have changed.")
        "listen_too_large" -> ErrorWords("What's at that address is too large.")
        "listen_away" -> ErrorWords("Its server isn't answering. Try again in a moment.")
        "listen_no_sound" -> ErrorWords("What its server sends can't be played.")
        "listen_book_gone" -> ErrorWords("That book isn't there any more.")
        "listen_no_list" -> ErrorWords("That isn't a list of podcasts. Another app calls it an OPML file.")
        // No code (an older server, or a plain refusal): the server's sentence for a 4xx, the
        // server_error words for a 5xx; a code this app does not know yet: the server's sentence.
        null -> when {
            e.code == 401 -> ErrorWords(signedOutWords(e.reason))
            e.code >= 500 -> ErrorWords(problem, ref)
            else -> ErrorWords(sentence(own))
        }
        else -> if (e.code >= 500 && said.isEmpty()) ErrorWords(problem, ref) else ErrorWords(sentence(own), ref)
    }
}

/** A refusal's words as a sentence: the server's shorthand ("already approved") begins with a capital and ends with a stop. */
private fun sentence(s: String): String {
    val t = s.trim().replaceFirstChar { it.uppercase() }
    return if (t.endsWith(".") || t.endsWith("!") || t.endsWith("?")) t else "$t."
}

/** The server's reference for a failure of its own, as its words name it ("… (reference 5e6f7a8b) …" or `"ref":"5e6f7a8b"`). */
fun referenceIn(text: String?): String? {
    if (text == null) return null
    return Regex("""reference ([0-9A-Za-z]{4,32})""").find(text)?.groupValues?.get(1)
        ?: Regex(""""ref"\s*:\s*"([0-9A-Za-z]{4,32})"""").find(text)?.groupValues?.get(1)
}
