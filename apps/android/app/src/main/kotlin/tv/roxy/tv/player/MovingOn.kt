package tv.roxy.tv.player

/** An item shorter than this keeps no resume point: past its first [SHORT_ITEM_MIN_SEC] it is watched (the server's ShortItemMs). */
private const val SHORT_ITEM_SEC = 300.0
private const val SHORT_ITEM_MIN_SEC = 30.0

/**
 * Whether moving on to the next episode (the controls' Next, a remote's or a headset's skip,
 * "Play on"'s next, the card's Play now) finishes the one playing: it is reported at its end
 * and marked watched. Only while the next-episode card is up ([cardUp]) or the file has
 * ended ([atEnd]), or where the position counts as watched anyway: the server's rule
 * (api/userdata.go playStateEnding), from the start of the version's ending when one is
 * known in its back 40 % ([outroStartsSec]), else from 90 %, or in the last second; an item
 * under 5 minutes once past its first 30 s. Before, moving on always finished it, the
 * Netflix way meant for the card: a headset's skip at 0:10 ticked an episode never watched
 * and moved Continue Watching past it. Otherwise the player reports where it was left.
 */
internal fun movingOnFinishes(positionSec: Double?, durationSec: Double?, outroStartsSec: List<Double>, cardUp: Boolean, atEnd: Boolean): Boolean {
    if (cardUp || atEnd) return true
    if (positionSec == null || durationSec == null || durationSec <= 0) return false
    val ninety = positionSec >= durationSec * 0.9 || positionSec >= durationSec - 1
    if (durationSec < SHORT_ITEM_SEC) return ninety || positionSec >= SHORT_ITEM_MIN_SEC
    val ending = outroStartsSec.filter { it >= durationSec * 0.6 && it < durationSec }.minOrNull() ?: return ninety
    return positionSec >= ending || positionSec >= durationSec - 1
}
