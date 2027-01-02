package tv.roxy.tv.ui.phone.listen

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import tv.roxy.tv.data.Prefs
import tv.roxy.tv.listen.ListenSide
import tv.roxy.tv.ui.nav.Route
import tv.roxy.tv.ui.phone.Tab

/** The presses of the listening pages, done by [side]. [go]: to a page of the side (a route, or one of its tabs). */
internal fun listenHands(side: ListenSide, prefs: Prefs, scope: CoroutineScope, go: (Any) -> Unit): ListenHands {
    val player = side.player
    return ListenHands(
        play = player::play, pause = player::pause, toggle = player::toggle, seek = player::seek, skip = player::skip, chapter = player::chapter,
        position = { player.positionMs }, length = { player.lengthMs },
        setSpeed = player::setSpeed, makeUsual = { scope.launch { prefs.setListenSpeed(player.state.value.speed) } }, skipSilence = { on -> scope.launch { prefs.setListenSkipSilence(on) } },
        sleepIn = player::sleepIn, setSleep = player::setSleep, sleepLeft = player::sleepLeftMs,
        addNext = side::addNext, removeNext = { side.removeNext(it) }, setNext = side::setNext, mark = side::mark, keep = side::keep, unkeep = side::unkeep,
        openItem = { go(Route.ListenItem(it)) }, openShow = { go(Route.ListenShow(it)) }, openLine = { go(Tab.ListenNext) },
    )
}
