package tv.roxy.tv.music

import android.content.pm.PackageManager

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import okhttp3.Request
import timber.log.Timber
import tv.roxy.tv.RoxyApp
import java.io.File
import java.io.FileNotFoundException

/**
 * Covers for what shows the music without the app's sign-in. A car's screen lists albums
 * and songs with their pictures, and cannot ask the server for them: it has no token, and
 * may not be on the server's network at all. It asks this provider instead, by the
 * picture's name, and the app fetches the picture with its own sign-in and keeps it in its
 * cache folder.
 *
 * Who may read: the app itself, whatever is connected to the player's session (only what
 * the system vouches for: MusicService.mayControl), and what the system vouches for as a
 * controller of media whether it is connected just now or not (it holds
 * MEDIA_CONTENT_CONTROL: Android Auto does). A car follows what plays through a connection
 * of its own and may have let go of the one it browsed with: the picture of the song that
 * plays, asked for then, was refused and the car showed none. Any other app on the phone is
 * refused (and the refusal is logged with who asked): asked by name, it could otherwise
 * learn which covers the library has.
 */
class CoverProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun getType(uri: Uri): String = "image/*"

    /**
     * A cover asked for as a type (a reader may say "image/jpeg", "image/webp"): served as
     * any other. Android's own handling compares that type with [getType] (an image of any kind) and
     * refused it before [openFile] was asked, which nothing here saw (a car's screen showed
     * no picture for the song that plays, with nothing refused in the log).
     */
    override fun openTypedAssetFile(uri: Uri, mimeTypeFilter: String, opts: android.os.Bundle?): android.content.res.AssetFileDescriptor {
        Timber.i("music: cover asked for as %s by %s", mimeTypeFilter, callingPackage)
        return android.content.res.AssetFileDescriptor(openFile(uri, "r"), 0, android.content.res.AssetFileDescriptor.UNKNOWN_LENGTH)
    }

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val context = context ?: throw FileNotFoundException("no app")
        // Vouched for: a controller of media by the system's word (the permission), or Android Auto as the phone's system
        // ships it (privileged, with no such permission: found in the owner's car, 2026-12-16). Not every app the system
        // ships: a phone's makers and carriers ship many (the owner's word on reading this).
        val vouched = context.checkCallingPermission(MEDIA_CONTROL) == PackageManager.PERMISSION_GRANTED || aCarOfTheSystem(context, callingPackage)
        if (!mayRead(callingPackage, context.packageName, MusicService.connected, vouched)) {
            Timber.i("music: a cover was refused to %s", callingPackage)
            throw SecurityException("covers are for the player's own controllers")
        }
        val art = uri.lastPathSegment?.takeIf(::artName) ?: throw FileNotFoundException("no such cover")
        // A podcast's or a book's (listen/ListenCovers.kt): the same rules, another shelf of the server's.
        if (tv.roxy.tv.listen.ListenCovers.keyOf(uri, context.packageName) != null) {
            val app = RoxyApp.get(context)
            app.listen.copies.cover(art)?.let { return ParcelFileDescriptor.open(it, ParcelFileDescriptor.MODE_READ_ONLY) }
            val kept = File(File(context.cacheDir, FOLDER), "listen-$art")
            if (!kept.isFile) fetch(app.api.listen.artUrl(art, COVER_PX), kept)
            return ParcelFileDescriptor.open(kept, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        // A kept song's cover, kept with it on the phone: a car shows it with the server away too (OM-4).
        RoxyApp.get(context).keptSongs.extras?.cover(art)?.let { own ->
            Timber.i("music: cover %s served to %s (kept with its song, %d bytes)", art.take(12), callingPackage, own.length())
            return ParcelFileDescriptor.open(own, ParcelFileDescriptor.MODE_READ_ONLY)
        }
        val kept = File(File(context.cacheDir, FOLDER), art)
        val had = kept.isFile
        if (!had) fetch(RoxyApp.get(context).api.music.artUrl(art, COVER_PX), kept)
        // Who reads covers, and which: a car's screen showed no picture for the song that plays with nothing refused,
        // so what it asks for (or that it asks at all) is written down.
        Timber.i("music: cover %s served to %s (%s, %d bytes)", art.take(12), callingPackage, if (had) "kept" else "fetched", kept.length())
        return ParcelFileDescriptor.open(kept, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    /** Asks the server for the cover and writes it to [to], whole or not at all. Called on a binder thread: it may wait. */
    private fun fetch(address: String?, to: File) {
        val app = RoxyApp.get(context ?: throw FileNotFoundException("no app"))
        val url = address ?: throw FileNotFoundException("no such cover")
        try {
            app.api.http.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                if (!resp.isSuccessful) throw FileNotFoundException("cover: HTTP " + resp.code)
                val bytes = readAtMost(resp.body.source(), COVER_MOST_BYTES)
                to.parentFile?.let { dir ->
                    dir.mkdirs()
                    // The folder does not grow for ever: with many in it, the ones longest unread go.
                    dir.listFiles()?.takeIf { it.size >= MOST_KEPT }?.sortedBy { it.lastModified() }?.take(MOST_KEPT / 4)?.forEach { it.delete() }
                }
                val part = File(to.path + ".part")
                part.writeBytes(bytes)
                if (!part.renameTo(to)) {
                    part.delete()
                    throw FileNotFoundException("the cover could not be kept")
                }
            }
        } catch (e: FileNotFoundException) {
            throw e
        } catch (e: Exception) {
            Timber.i("music: a cover for a browser could not be fetched (%s)", e.message)
            throw FileNotFoundException("the cover could not be fetched")
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0

    companion object {
        private const val FOLDER = "music-covers"
        private const val MOST_KEPT = 400

        /** The width a browser's covers are asked for at: one of the server's own widths. */
        private const val COVER_PX = 320

        /** Where the cover named [art] is asked for by a browser of the app [packageName]. */
        fun uri(packageName: String, art: String): Uri = Uri.Builder().scheme("content").authority("$packageName.covers").appendPath(art).build()

        /** The cover [uri] names, when it is one of the app's own cover addresses (see [uri]); null for any other address. */
        fun artOf(uri: Uri, packageName: String): String? = if (uri.scheme == "content" && uri.authority == "$packageName.covers" && uri.pathSegments.size == 1) uri.lastPathSegment?.takeIf(::artName) else null

        /**
         * Whether [art] can be a cover's name: letters, digits, dashes and underscores (the
         * server's are hashes). It becomes a file's name and part of an address: nothing
         * that could climb out of a folder, or name another address, is one.
         */
        fun artName(art: String): Boolean = art.length in 1..128 && art.all { it.isLetterOrDigit() && it.code < 128 || it == '-' || it == '_' }

        /** The cars' apps that read covers: Android Auto. (A car with Google built in runs the player itself.) */
        val CARS = setOf("com.google.android.projection.gearhead")

        /**
         * Whether [caller] is one of [CARS] as the phone's system ships it (updated or not): by its name, and only from
         * the system's own copy, so an app installed as any other that took the name (where none is installed) is not.
         */
        fun aCarOfTheSystem(context: android.content.Context, caller: String?): Boolean = caller != null && caller in CARS &&
            runCatching { context.packageManager.getApplicationInfo(caller, 0).flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0 }.getOrDefault(false)

        /** What the system gives the controllers of media it vouches for (the system's own). */
        const val MEDIA_CONTROL = "android.permission.MEDIA_CONTENT_CONTROL"

        /**
         * Whether [caller] may read covers: the app itself ([own]), a package now connected to
         * the player's session ([connected]), or one the system vouches for as a controller of
         * media ([vouched]: it holds [MEDIA_CONTROL]).
         */
        fun mayRead(caller: String?, own: String, connected: Set<String>, vouched: Boolean = false): Boolean = caller != null && (caller == own || caller in connected || vouched)
    }
}
