package tv.roxy.tv.listen

import android.net.Uri
import tv.roxy.tv.music.CoverProvider

/**
 * The pictures of podcasts and books as what is outside the app asks for them (the lock
 * screen, a car): the app's own cover address (music/CoverProvider.kt), since the server's
 * wants the sign-in.
 */
object ListenCovers {
    fun uri(packageName: String, key: String): Uri? =
        if (CoverProvider.artName(key)) Uri.Builder().scheme("content").authority("$packageName.covers").appendPath("listen").appendPath(key).build() else null

    /** The picture [uri] names, when it is one of these; null for any other address. */
    fun keyOf(uri: Uri, packageName: String): String? {
        if (uri.scheme != "content" || uri.authority != "$packageName.covers") return null
        val path = uri.pathSegments
        return if (path.size == 2 && path[0] == "listen") path[1].takeIf(CoverProvider::artName) else null
    }
}
