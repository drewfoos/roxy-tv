// The menus of the music pages: what can be done with a song, an album, an artist or a
// playlist (play it next, put it at the end of the queue, add it to a playlist, go to
// where it comes from). Opened from a ⋮ button or with the right mouse button.
import { copyText } from '../components/Form'
import { songLink } from './links'
import { useEffect, useLayoutEffect, useRef, useState, type FormEvent, type KeyboardEvent as ReactKeyboardEvent, type MouseEvent as ReactMouseEvent, type ReactNode } from 'react'
import { createPortal } from 'react-dom'
import { useNavigate } from 'react-router'
import { music, type MusicPlaylist, type MusicTrack, type RadioOf } from '../api/music'
import { IconAdd, IconBack, IconMore } from '../components/Icons'
import { playlistsChanged } from './changes'
import { DOWNLOAD_CHECK_MS, startDownload, type DownloadKind } from './save'
import { player, type PlayedFrom } from './player'
import { toast } from './toast'
import { NOT_SAVED_MS, whyNotSaved } from '../app/saving'

export type MenuItem = { label: string; onSelect: () => void; danger?: boolean } | 'divider'

/** Where a menu opens: under a button, or at the pointer. */
export interface MenuAt {
  x: number
  y: number
  /** The button it belongs to: the menu opens under it (or over it when there is no room). */
  box?: DOMRect
}

/**
 * A menu floating over the page, kept inside the window and clear of the player bar,
 * closed by a press elsewhere or Escape. It is placed again whenever its size changes
 * (the playlists arriving, a line added to the settings).
 */
export function FloatingMenu({ at, onClose, wide = false, children }: { at: MenuAt; onClose: () => void; wide?: boolean; children: ReactNode }) {
  const ref = useRef<HTMLDivElement>(null)
  const [pos, setPos] = useState<{ left: number; top: number } | null>(null)
  useLayoutEffect(() => {
    const el = ref.current
    if (!el) return
    const place = () => {
      const pad = 8
      // It stays above the player bar, opened from the bar too: it goes up from the bar's
      // edge, not from the button in it (4 px over that button it lay across the upper
      // half of the bar, on the buttons beside its own). What does not fit between the
      // window's top and the bar scrolls inside it.
      const bar = document.querySelector('.mbar')?.getBoundingClientRect()
      const floor = bar ? bar.top : window.innerHeight
      el.style.maxHeight = Math.max(120, floor - 2 * pad) + 'px'
      // Its laid-out size: while it opens it is drawn a little smaller than it is.
      const width = el.offsetWidth
      const height = el.offsetHeight
      let left = at.box ? at.box.right - width : at.x
      let top = at.box ? at.box.bottom + 4 : at.y
      if (top + height > floor - pad) top = at.box ? at.box.top - height - 4 : at.y - height
      left = Math.max(pad, Math.min(left, window.innerWidth - width - pad))
      top = Math.max(pad, Math.min(top, floor - height - pad))
      setPos((was) => (was && was.left === left && was.top === top ? was : { left, top }))
    }
    place()
    if (typeof ResizeObserver === 'undefined') return
    const ro = new ResizeObserver(place)
    ro.observe(el)
    return () => ro.disconnect()
  }, [at])
  // The keyboard goes into the menu when it opens and back to where it was when it closes.
  // The menu is drawn at the end of the page: left where it was, Tab went through every
  // remaining row of a list before it reached "Play next". Up and Down step through what
  // is in it.
  const entered = useRef(false)
  useEffect(() => {
    if (!pos || entered.current) return
    entered.current = true
    focusable(ref.current)[0]?.focus({ preventScroll: true })
  }, [pos])
  // What is in the menu was changed for something else ("Add to playlist…" for the list
  // of playlists, the settings for the equalizer): the button that was pressed is gone,
  // and the keyboard with it, to nowhere. It goes to the first of what is there now.
  useEffect(() => {
    if (!entered.current || !ref.current) return
    const on = document.activeElement
    if (on && on !== document.body && on.isConnected) return
    focusable(ref.current)[0]?.focus({ preventScroll: true })
  })
  // The button this menu was opened by (the one that is where the menu was asked for).
  const own = useRef<Element | null>(null)
  useEffect(() => {
    const box = at.box
    if (!box) return
    for (const el of document.querySelectorAll('[aria-expanded="true"]')) {
      const b = el.getBoundingClientRect()
      if (Math.abs(b.left - box.left) < 1 && Math.abs(b.top - box.top) < 1 && Math.abs(b.width - box.width) < 1) own.current = el
    }
  }, []) // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => {
    const opener = document.activeElement instanceof HTMLElement ? document.activeElement : null
    return () => {
      // Back to the opener, unless the keyboard has gone somewhere of its own since (a
      // field of the page that was pressed), or the opener is not there any more.
      const now = document.activeElement
      if (opener?.isConnected && (!now || now === document.body || !now.isConnected)) opener.focus({ preventScroll: true })
    }
  }, [])
  const step = (e: ReactKeyboardEvent) => {
    const by = e.key === 'ArrowDown' ? 1 : e.key === 'ArrowUp' ? -1 : 0
    const items = focusable(ref.current)
    if (!items.length || (!by && e.key !== 'Home' && e.key !== 'End')) return
    // (A slider or a list in the menu keeps its own arrows.)
    const on = document.activeElement
    // (So does a box that is written in: the arrows, Home and End move in the text.)
    if (on instanceof HTMLInputElement || on instanceof HTMLSelectElement || on instanceof HTMLTextAreaElement || (on instanceof HTMLElement && on.isContentEditable)) return
    e.preventDefault()
    const at = items.indexOf(on as HTMLElement)
    const to = e.key === 'Home' ? 0 : e.key === 'End' ? items.length - 1 : (at + by + items.length) % items.length
    items[to]?.focus({ preventScroll: true })
  }
  useEffect(() => {
    const away = (e: Event) => {
      const t = e.target as Element | null
      // The button that opened it closes it by its own press (it would open it again here).
      // Its own button: any button that had something open was taken for it, and a press
      // on the bar's Queue button with the drawer open left a page's menu standing.
      const opener = t?.closest?.('[aria-expanded="true"]')
      if (ref.current?.contains(t) || (opener != null && (own.current == null || opener === own.current))) return
      onClose()
    }
    const key = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return
      e.stopPropagation()
      onClose()
    }
    document.addEventListener('pointerdown', away, true)
    document.addEventListener('keydown', key, true)
    window.addEventListener('resize', onClose)
    window.addEventListener('blur', onClose)
    return () => {
      document.removeEventListener('pointerdown', away, true)
      document.removeEventListener('keydown', key, true)
      window.removeEventListener('resize', onClose)
      window.removeEventListener('blur', onClose)
    }
  }, [onClose])
  return createPortal(
    <div ref={ref} className={'menu menu--float mmenu' + (wide ? ' mmenu--wide' : '')} role="menu" onKeyDown={step} style={pos ? { left: pos.left, top: pos.top } : { left: 0, top: 0, visibility: 'hidden' }} onClick={(e) => e.stopPropagation()} onContextMenu={(e) => e.preventDefault()}>
      {children}
    </div>,
    document.body,
  )
}

/** What the keyboard can stand on inside a menu, in its order. */
function focusable(menu: HTMLElement | null): HTMLElement[] {
  // (Not what lies under something of its own and is inert meanwhile: "now playing" under its queue.)
  return Array.from(menu?.querySelectorAll<HTMLElement>('button:not([disabled]), a[href], input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])') ?? []).filter((el) => !el.closest('[inert]'))
}

/**
 * The keyboard, for something that lies over the page while it is open (a dialog, "now
 * playing", the queue): it goes in when the thing opens and back to where it was when the
 * thing closes; and where the thing is all there is to use (`hold`), Tab goes round what
 * is in it and not on into the page behind. These things said they were windows of their
 * own and left the keyboard on the page under them: Tab walked through rows that could
 * not be seen, and after closing, the keyboard was nowhere.
 *
 * `open` false is "closing": the keyboard goes back at once, not when the thing is gone.
 */
export function useKeyboardInside(box: { current: HTMLElement | null }, { open = true, hold = false }: { open?: boolean; hold?: boolean } = {}) {
  useEffect(() => {
    if (!open) return
    const opener = document.activeElement instanceof HTMLElement ? document.activeElement : null
    if (box.current && !box.current.contains(document.activeElement)) focusable(box.current)[0]?.focus({ preventScroll: true })
    const key = (e: KeyboardEvent) => {
      const here = box.current
      if (!hold || e.key !== 'Tab' || !here) return
      const on = document.activeElement
      // (Something of its own that lies over it in turn, a menu or a dialog, has the keyboard to itself.)
      if (on instanceof Element && !here.contains(on) && on.closest('.mmenu, .mset, .mdialog')) return
      // (What is in it and not shown, a button of another screen size, cannot take the keyboard.)
      const all = focusable(here).filter((el) => el === on || typeof el.checkVisibility !== 'function' || el.checkVisibility())
      if (!all.length) return
      const first = all[0]
      const last = all[all.length - 1]
      if (!here.contains(on)) {
        e.preventDefault()
        first.focus({ preventScroll: true })
      } else if (e.shiftKey && on === first) {
        e.preventDefault()
        last.focus({ preventScroll: true })
      } else if (!e.shiftKey && on === last) {
        e.preventDefault()
        first.focus({ preventScroll: true })
      }
    }
    document.addEventListener('keydown', key, true)
    return () => {
      document.removeEventListener('keydown', key, true)
      // Back to where it was, unless the keyboard went somewhere of its own meanwhile.
      const now = document.activeElement
      const inside = !!box.current && box.current.contains(now)
      if (opener?.isConnected && (inside || !now || now === document.body || !now.isConnected)) opener.focus({ preventScroll: true })
    }
  }, [open, hold]) // eslint-disable-line react-hooks/exhaustive-deps
}

/** A menu's entries, each closing the menu as it is chosen. */
export function MenuItems({ items, onClose }: { items: MenuItem[]; onClose: () => void }) {
  return (
    <>
      {items.map((it, i) =>
        it === 'divider' ? (
          <div key={i} className="mmenu__line" role="separator" />
        ) : (
          <button
            key={i}
            role="menuitem"
            className={it.danger ? 'mmenu__danger' : ''}
            onClick={() => {
              onClose()
              it.onSelect()
            }}
          >
            {it.label}
          </button>
        ),
      )}
    </>
  )
}

const plural = (n: number) => `${n} ${n === 1 ? 'song' : 'songs'}`

/** The list of the profile's playlists to add songs to, with "New playlist" at the top. */
function PlaylistPicker({ tracks, onBack, onNew, onClose }: { tracks: () => Promise<MusicTrack[]>; onBack: () => void; onNew: () => void; onClose: () => void }) {
  const [lists, setLists] = useState<MusicPlaylist[] | null>(null)
  const [failed, setFailed] = useState(false)
  useEffect(() => {
    let live = true
    music
      .playlists()
      .then((r) => live && setLists(r.playlists))
      .catch(() => live && setFailed(true))
    return () => {
      live = false
    }
  }, [])
  const add = async (list: MusicPlaylist) => {
    onClose()
    try {
      const songs = await tracks()
      if (!songs.length) return
      await music.addToPlaylist(list.id, songs.map((t) => t.id))
      playlistsChanged()
      toast.show(`Added ${plural(songs.length)} to ${list.name}`)
    } catch (e) {
      // Why (the server's words for its code: "That playlist is full."), with its reference.
      toast.show(`Could not add to ${list.name}. ${whyNotSaved(e)}`, NOT_SAVED_MS)
    }
  }
  return (
    <>
      <button role="menuitem" className="mmenu__back" onClick={onBack}>
        <IconBack size={18} /> Add to playlist
      </button>
      <div className="mmenu__line" role="separator" />
      <button role="menuitem" onClick={onNew}>
        <IconAdd size={18} /> New playlist
      </button>
      <div className="mmenu__scroll">
        {lists?.map((l) => (
          <button key={l.id} role="menuitem" onClick={() => void add(l)}>
            <span className="mmenu__name">{l.name}</span>
            <span className="mmenu__count">{l.trackCount}</span>
          </button>
        ))}
        {failed && <div className="mmenu__note">The playlists could not be read.</div>}
        {lists?.length === 0 && <div className="mmenu__note">No playlists yet.</div>}
      </div>
    </>
  )
}

/**
 * A menu for songs: one song (a row) or many (an album, an artist, a playlist: `tracks`
 * then fetches them when an entry is chosen). `extra` are entries of the place it is
 * opened in ("Remove from queue").
 */
export function SongsMenu({
  at,
  onClose,
  tracks,
  single,
  extra = [],
  play = false,
  from,
}: {
  at: MenuAt
  onClose: () => void
  tracks: () => Promise<MusicTrack[]>
  /** The one song the menu is for (gives "Go to artist" and "Go to album"). */
  single?: MusicTrack
  extra?: MenuItem[]
  /** Offer Play and Shuffle too (a tile has no row to press). */
  play?: boolean
  /** What the songs are (an album, an artist, a playlist), for Play and Shuffle. */
  from?: PlayedFrom
}) {
  const nav = useNavigate()
  const [picking, setPicking] = useState(false)
  const [naming, setNaming] = useState(false)
  const withTracks = (fn: (t: MusicTrack[]) => void, said?: (n: number) => string) => async () => {
    try {
      const t = await tracks()
      if (!t.length) return
      fn(t)
      // Songs, each once: the queue takes a song once (a list can hold one twice).
      if (said) toast.show(said(new Set(t.map((x) => x.id)).size))
    } catch {
      toast.show('That could not be read from the server')
    }
  }
  // A download is said once the server has said yes, or why it did not (save.ts). A check
  // that takes a while says it is under way.
  const save = (address: string, kind: DownloadKind) => {
    const slow = setTimeout(() => toast.show(`Asking Roxy for the ${kind}…`, DOWNLOAD_CHECK_MS), 1000)
    void startDownload(address, kind).then(({ ok, said }) => {
      clearTimeout(slow)
      toast.show(said, ok ? undefined : 6000)
    })
  }
  // A radio: songs that go with this one (or this artist, this album), picked by the
  // server, played from the first. It takes the queue's place, as Play does.
  const radio = (of: RadioOf) => async () => {
    try {
      const r = await music.radio(of)
      if (!r.tracks.length) return
      player.playTracks(r.tracks, 0, { shuffle: false })
      toast.show('Radio started: ' + plural(r.tracks.length))
    } catch {
      toast.show('The radio could not be made')
    }
  }
  /** What this menu's radio would be made from, when it is one thing a radio can be made from. */
  const radioOf: RadioOf | null = single ? { track: single.id } : from?.kind === 'album' ? { album: from.id } : from?.kind === 'artist' ? { artist: from.id } : null
  const items: MenuItem[] = []
  if (play) {
    items.push({ label: 'Play', onSelect: withTracks((t) => player.playTracks(t, 0, { shuffle: false, from })) })
    items.push({ label: 'Shuffle', onSelect: withTracks((t) => player.playTracks(t, Math.floor(Math.random() * t.length), { shuffle: true, from })) })
  }
  items.push({ label: 'Play next', onSelect: withTracks((t) => player.playNext(t), (n) => (n === 1 ? 'Playing next' : `${plural(n)} playing next`)) })
  items.push({ label: 'Add to queue', onSelect: withTracks((t) => player.addToQueue(t), (n) => (n === 1 ? 'Added to the queue' : `${plural(n)} added to the queue`)) })
  if (radioOf) items.push({ label: 'Start radio', onSelect: radio(radioOf) })
  if (single) {
    items.push('divider')
    items.push({ label: 'Go to artist', onSelect: () => nav('/music/artist/' + single.artistId) })
    if (single.albumId) items.push({ label: 'Go to album', onSelect: () => nav('/music/album/' + single.albumId) })
    // The song's own address, to hand to somebody (it is also what the address bar shows while "now playing" is open).
    items.push({ label: 'Copy link', onSelect: () => void copyText(songLink(single.id)).then((ok) => toast.show(ok ? 'Link copied' : 'The link could not be copied')) })
    // The song as a file, named for the song.
    items.push({ label: 'Download', onSelect: () => save(music.trackDownloadUrl(single.id), 'song') })
  } else if (from?.kind === 'album' || from?.kind === 'playlist') {
    // An album or a playlist as one ZIP of its songs as they are. (An artist is not one thing to save.)
    items.push('divider')
    items.push({
      label: 'Download',
      onSelect: () => (from.kind === 'album' ? save(music.albumDownloadUrl(from.id), 'album') : save(music.playlistDownloadUrl(from.id), 'playlist')),
    })
  }
  if (extra.length) items.push('divider', ...extra)
  // The window that asks for a new playlist's name stands in for the menu (inside it, a
  // press in the window would count as a press outside the menu and close both).
  if (naming)
    return (
      <NameDialog
        title="New playlist"
        action="Create"
        onClose={onClose}
        onSubmit={async (name) => {
          const songs = await tracks()
          const made = await music.createPlaylist(name, songs.map((t) => t.id))
          playlistsChanged()
          toast.show(songs.length ? `Added ${plural(songs.length)} to ${made.name}` : `Made ${made.name}`)
        }}
      />
    )
  return (
    <FloatingMenu at={at} onClose={onClose}>
      {picking ? (
        <PlaylistPicker tracks={tracks} onBack={() => setPicking(false)} onNew={() => setNaming(true)} onClose={onClose} />
      ) : (
        <>
          <MenuItems items={items.slice(0, play ? 4 : 2)} onClose={onClose} />
          <button role="menuitem" onClick={() => setPicking(true)}>
            Add to playlist…
          </button>
          <MenuItems items={items.slice(play ? 4 : 2)} onClose={onClose} />
        </>
      )}
    </FloatingMenu>
  )
}

/** Opens a menu from a ⋮ button, or at the pointer for the right mouse button. */
export function useMenu() {
  const [at, setAt] = useState<MenuAt | null>(null)
  return {
    at,
    close: () => setAt(null),
    /** For a button's onClick. */
    toggle: (e: ReactMouseEvent) => {
      e.stopPropagation()
      const box = (e.currentTarget as HTMLElement).getBoundingClientRect()
      setAt((was) => (was ? null : { x: box.right, y: box.bottom, box }))
    },
    /** For onContextMenu. */
    context: (e: ReactMouseEvent) => {
      e.preventDefault()
      e.stopPropagation()
      setAt({ x: e.clientX, y: e.clientY })
    },
  }
}

/** The ⋮ of a song, an album, an artist or a playlist. */
export function MoreButton({ label, onClick, open, className = '' }: { label: string; onClick: (e: ReactMouseEvent) => void; open: boolean; className?: string }) {
  return (
    <button type="button" className={'micon' + (className ? ' ' + className : '')} onClick={onClick} aria-label={label} aria-haspopup="menu" aria-expanded={open} title="More">
      <IconMore size={20} />
    </button>
  )
}

/** A small window asking for a name (a new playlist, a new name for one). */
export function NameDialog({ title, action, initial = '', onSubmit, onClose }: { title: string; action: string; initial?: string; onSubmit: (name: string) => Promise<unknown>; onClose: () => void }) {
  const [name, setName] = useState(initial)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const input = useRef<HTMLInputElement>(null)
  const form = useRef<HTMLFormElement>(null)
  useKeyboardInside(form, { hold: true })
  // The name is taken up (focused, all of it selected) once, when the window opens. It was
  // done again whenever the window's owner was drawn anew, since every owner hands over a
  // new onClose with each draw: with music playing a list is drawn at every song change,
  // and whatever had been typed was selected, to be replaced by the next key.
  const close = useRef(onClose)
  close.current = onClose
  useEffect(() => {
    input.current?.focus()
    input.current?.select()
    const key = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return
      e.stopPropagation()
      close.current()
    }
    document.addEventListener('keydown', key, true)
    return () => document.removeEventListener('keydown', key, true)
  }, [])
  const submit = async (e: FormEvent) => {
    e.preventDefault()
    const clean = name.trim()
    if (!clean || busy) return
    setBusy(true)
    setError(null)
    try {
      await onSubmit(clean)
      onClose()
    } catch (err) {
      setError(err instanceof Error ? err.message : 'That did not work.')
      setBusy(false)
    }
  }
  return createPortal(
    <div className="mdialog__scrim" onPointerDown={(e) => e.target === e.currentTarget && onClose()} onClick={(e) => e.stopPropagation()}>
      <form ref={form} className="mdialog" onSubmit={submit} role="dialog" aria-modal="true" aria-label={title}>
        <h2>{title}</h2>
        <input ref={input} value={name} onChange={(e) => setName(e.target.value)} maxLength={120} placeholder="Name" aria-label="Name" />
        {error && <div className="mdialog__error">{error}</div>}
        <div className="mdialog__actions">
          <button type="button" className="btn btn--grey" onClick={onClose}>
            Cancel
          </button>
          <button type="submit" className="btn btn--brand" disabled={!name.trim() || busy} aria-busy={busy}>
            {action}
          </button>
        </div>
      </form>
    </div>,
    document.body,
  )
}
