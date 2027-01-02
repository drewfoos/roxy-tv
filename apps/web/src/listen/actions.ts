// What a press does to an episode, a book or a show, wherever it is pressed.
import { listen, type ListenItem, type ListenShow } from '../api/listen'
import { saveOrSay } from '../app/saving'
import { saveFile } from '../music/save'
import { toast } from '../music/toast'
import { listenChanges, listenPlayer } from './player'

/** Marks it heard to its end, or not begun at all. */
export async function markPlayed(item: ListenItem, played: boolean) {
  const whole = item.lengthMs ?? 0
  // In the player: it stops first, or its next word of where it is would undo this.
  listenPlayer.marked(item.id)
  const ok = await saveOrSay({ what: `"${item.title}"`, done: played ? 'marked as played' : 'marked as not played' }, () =>
    played ? listen.place(item.id, { positionMs: whole, ofMs: whole || undefined, finished: true, state: 'stopped' }) : listen.forget(item.id),
  )
  if (!ok) return
  listenChanges.tell()
  // (A slip is put right from the note: a place hours into a book is not easily found again.)
  const was = item.place
  toast.show(played ? 'Marked as played' : 'Marked as not played', undefined, {
    label: 'Undo',
    onSelect: () =>
      void saveOrSay({ what: `"${item.title}"`, done: 'put back' }, () =>
        was ? listen.place(item.id, { positionMs: was.positionMs, ofMs: was.ofMs, finished: !!was.finished, state: 'stopped' }) : listen.forget(item.id),
      ).then((done) => done && listenChanges.tell()),
  })
}

export async function follow(show: Pick<ListenShow, 'id' | 'title'>, on: boolean): Promise<boolean> {
  const ok = await saveOrSay({ what: `"${show.title}"`, done: on ? 'followed' : 'unfollowed' }, () => listen.follow(show.id, on))
  if (ok) {
    listenChanges.tell()
    toast.show(on ? `Following ${show.title}` : `No longer following ${show.title}`)
  }
  return ok
}

/** The file itself, to keep. (It may have to come from the podcast's server first.) */
export async function download(fileId: string) {
  try {
    const why = await listen.whyNot(fileId)
    if (why) throw why
    saveFile(listen.downloadUrl(fileId))
  } catch (e) {
    toast.show(`It couldn't be downloaded. ${e instanceof Error && 'status' in e ? e.message : "Can't reach your Roxy server."}`, 6000)
  }
}
