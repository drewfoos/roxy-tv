package tv.roxy.tv.ui.nav

import androidx.navigation.NavController
import tv.roxy.tv.RoxyApp
import tv.roxy.tv.ui.PageClock

/**
 * Opens [route]'s page. Every press that leads to a film, a series, a title of Discover's
 * or an album goes through here, whatever it was pressed on: the press is where the
 * page's own time counts from ([PageClock]), and the last moment to begin reading it.
 * [onTop]: a page of the same kind in front gives way to it (launchSingleTop).
 */
fun NavController.openPage(app: RoxyApp, route: Any, onTop: Boolean = false) {
    val page = app.pages.at(route)
    val kind = when (page?.kind) {
        app.pages.film -> PageClock.Kind.Film
        app.pages.series -> PageClock.Kind.Series
        app.pages.title -> PageClock.Kind.Title
        app.pages.album -> PageClock.Kind.Album
        else -> null
    }
    if (page != null && kind != null) PageClock.open(kind, page.id, app.scope)
    app.pages.ahead.opening(page)
    navigate(route) { launchSingleTop = onTop }
}
