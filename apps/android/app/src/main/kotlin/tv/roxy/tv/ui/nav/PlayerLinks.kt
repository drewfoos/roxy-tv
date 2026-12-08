package tv.roxy.tv.ui.nav

import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.toRoute
import tv.roxy.tv.api.Item

/**
 * The player's link to its title: "All Episodes" under an episode, "Back to the movie"
 * under a film.
 *
 * It used to be the Back button under another name, which is the title's page only when
 * the player was opened from there. Opened from Home (a Continue Watching card), from a
 * search or from another device, "All Episodes" went back to Home.
 *
 * The player is a layer over the app's pages, and the link docks it (the caller does):
 * what is done here is to have the title's page in front under it.
 *  - that very page is in front already (the show's, the film's, or the downloaded
 *    show's): nothing to do;
 *  - anything else: the title's page opens over it, and Back from there goes where Back
 *    went before.
 *
 * With the server away the title's page is the downloaded one, when the title is
 * [downloaded]; when it is not there is no page to open, and what is in front stays.
 */
fun NavController.openTitleUnderPlayer(title: Item, online: Boolean, downloaded: Boolean) {
    if (currentBackStackEntry?.isPageOf(title) == true) return
    val page: Route = when {
        online -> if (title.isMovie) Route.Movie(title.id, title.title) else Route.Series(title.id, title.title)
        downloaded -> Route.DownloadedTitle(title.id)
        else -> return
    }
    navigate(page)
}

/** Whether this entry is [title]'s own page: the library's or the downloaded one. */
private fun NavBackStackEntry.isPageOf(title: Item): Boolean = when {
    destination.hasRoute<Route.Series>() -> !title.isMovie && toRoute<Route.Series>().id == title.id
    destination.hasRoute<Route.Movie>() -> title.isMovie && toRoute<Route.Movie>().id == title.id
    destination.hasRoute<Route.DownloadedTitle>() -> toRoute<Route.DownloadedTitle>().id == title.id
    else -> false
}
