package tv.roxy.tv.tv

/**
 * What the launcher's Watch Next row should become, from what the server lists as in
 * progress (its Continue Watching, `GET /v1/me/resume`) and the rows the launcher holds for
 * the app. Pure, so it is tested on the JVM; [WatchNext.sync] reads both and does the plan.
 *
 * The row used to be written only by the TV's own player: an episode finished on the phone
 * or the web kept its "Continue at 12:03" card on the launcher, and one started elsewhere
 * never appeared. Jellyfin's TV app rebuilds the row from the server's lists every hour and
 * at every stop of the app, and deletes the rows the viewer removed and those no longer
 * listed; so does this.
 *
 * Rules:
 * - a title in progress on the server has one row, at the server's position (written when
 *   it has none, or when its position differs);
 * - a row whose title is no longer in progress (finished, removed from Continue Watching,
 *   gone) goes; a second row of the same title goes;
 * - a row the viewer removed from the launcher (no longer browsable) goes, and is not put
 *   back while the title stands where it stood then: only once it was watched again (its
 *   position moved). That is forgotten once the title is no longer in progress.
 */
object WatchNextSync {
    /** A title the server lists as in progress: where it stands, its length, when it was last watched (Unix ms; 0 unknown). */
    data class Want(val itemId: String, val positionMs: Long, val durationMs: Long = 0, val playedAtMs: Long = 0)

    /** A row the launcher holds for the app. */
    data class Row(val itemId: String, val rowId: Long, val browsable: Boolean, val positionMs: Long)

    /**
     * [write]: titles to insert or update; [delete]: rows to delete; [dismissed]: the titles the
     * viewer removed, with the position each stood at then, as they are to be kept from now on.
     */
    data class Plan(val write: List<Want>, val delete: List<Row>, val dismissed: Map<String, Long>)

    fun plan(wants: List<Want>, rows: List<Row>, dismissed: Map<String, Long>): Plan {
        val wanted = LinkedHashMap<String, Want>()
        for (w in wants) if (w.positionMs > 0 && w.itemId.isNotEmpty() && w.itemId !in wanted) wanted[w.itemId] = w
        val delete = ArrayList<Row>()
        // Removed by the viewer: by the position that title stood at then.
        val removed = HashMap<String, Long>()
        for ((id, at) in dismissed) if (id in wanted) removed[id] = at // a title no longer in progress is forgotten
        val kept = HashMap<String, Row>()
        for (r in rows) {
            when {
                !r.browsable -> { delete += r; wanted[r.itemId]?.let { removed[r.itemId] = it.positionMs } }
                r.itemId !in wanted -> delete += r
                r.itemId in kept -> delete += r
                else -> kept[r.itemId] = r
            }
        }
        val write = ArrayList<Want>()
        for (w in wanted.values) {
            val gone = removed[w.itemId]
            if (gone != null) {
                if (gone == w.positionMs) continue // still where it stood when it was removed
                removed.remove(w.itemId) // watched again since: back on the row
            }
            if (kept[w.itemId]?.positionMs != w.positionMs) write += w
        }
        return Plan(write, delete, removed)
    }
}
