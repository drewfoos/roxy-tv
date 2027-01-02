// Podcasts brought in by hand: one by its address (a paid one has an address of its
// own), or all those followed in another app, out of the file it exports.
import { useEffect, useRef, useState, type FormEvent, type ReactNode } from 'react'
import { createPortal } from 'react-dom'
import { useNavigate } from 'react-router'
import { listen } from '../api/listen'
import { NetworkError } from '../api/client'
import { errorText } from '../components/Form'
import { useKeyboardInside } from '../music/Menus'
import { listenChanges } from './player'
import { showPath } from './text'

/** What was typed is an address, not something to look for. */
export function isAddress(typed: string): boolean {
  const t = typed.trim()
  if (/\s/.test(t)) return false
  return /^(https?|feed|podcast|itpc|pcast):/i.test(t) || /^[\w-]+(\.[\w-]+)+(:\d+)?\/\S+$/.test(t) || /^(www|feeds?|rss)\.[\w-]+(\.[\w-]+)+$/i.test(t)
}

function Dialog({ title, onClose, busy = false, children }: { title: string; onClose: () => void; busy?: boolean; children: ReactNode }) {
  const box = useRef<HTMLDivElement>(null)
  useKeyboardInside(box, { hold: true })
  const close = useRef(onClose)
  close.current = busy ? () => undefined : onClose
  useEffect(() => {
    const key = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return
      e.stopPropagation()
      close.current()
    }
    document.addEventListener('keydown', key, true)
    return () => document.removeEventListener('keydown', key, true)
  }, [])
  return createPortal(
    <div className="mdialog__scrim" onPointerDown={(e) => e.target === e.currentTarget && close.current()}>
      <div ref={box} className="mdialog ldialog" role="dialog" aria-modal="true" aria-label={title}>
        <h2>{title}</h2>
        {children}
      </div>
    </div>,
    document.body,
  )
}

/** One podcast, by its address. */
export function AddByAddress({ initial = '', onClose }: { initial?: string; onClose: () => void }) {
  const nav = useNavigate()
  const [url, setUrl] = useState(initial)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState<string | null>(null)
  const submit = async (e: FormEvent) => {
    e.preventDefault()
    if (!url.trim() || busy) return
    setBusy(true)
    setError(null)
    try {
      const { id } = await listen.addShow(url.trim())
      listenChanges.tell()
      onClose()
      await nav(showPath(id))
    } catch (err) {
      setError(errorText(err))
      setBusy(false)
    }
  }
  return (
    <Dialog title="Add a podcast by its address" onClose={onClose} busy={busy}>
      <form className="ldialog__form" onSubmit={(e) => void submit(e)}>
        <p className="ldialog__say">Its feed, or a page that has it. A paid podcast gives you an address of your own: only this server keeps it.</p>
        <input autoFocus value={url} onChange={(e) => setUrl(e.target.value)} placeholder="https://example.com/feed.xml" aria-label="Address" inputMode="url" autoComplete="off" spellCheck={false} disabled={busy} />
        {error && (
          <div className="mdialog__error" role="alert">
            {error}
          </div>
        )}
        <div className="mdialog__actions">
          <button type="button" className="btn btn--grey" onClick={onClose} disabled={busy}>
            Cancel
          </button>
          <button type="submit" className="btn btn--brand" disabled={busy || !url.trim()}>
            {busy ? 'Looking…' : 'Add'}
          </button>
        </div>
      </form>
    </Dialog>
  )
}

interface Failed {
  title: string
  url: string
  why: string
}

/**
 * The podcasts another app's file lists, added one after the other: how far it is, and
 * afterwards which of them could not be added, and why. Closing it stops it; those added
 * stay, and the same file picked again goes over them without harm.
 */
export function ImportShows({ onClose }: { onClose: () => void }) {
  const file = useRef<HTMLInputElement>(null)
  const [error, setError] = useState<string | null>(null)
  const [run, setRun] = useState<{ done: number; of: number; now: string; failed: Failed[]; over: boolean } | null>(null)
  const stop = useRef(false)
  useEffect(
    () => () => {
      stop.current = true
      listenChanges.tell()
    },
    [],
  )
  const add = async (shows: { title: string; url: string }[]) => {
    stop.current = false
    const failed: Failed[] = []
    for (let i = 0; i < shows.length; i++) {
      const s = shows[i]
      setRun({ done: i, of: shows.length, now: s.title, failed: [...failed], over: false })
      try {
        await listen.addShow(s.url)
      } catch (e) {
        failed.push({ ...s, why: errorText(e) })
        // The server is away: every other one would fail the same way.
        if (e instanceof NetworkError) {
          for (const rest of shows.slice(i + 1)) failed.push({ ...rest, why: 'Not tried.' })
          break
        }
      }
      if (stop.current) return
    }
    setRun({ done: shows.length, of: shows.length, now: '', failed, over: true })
  }
  const pick = async (f: File | undefined) => {
    if (!f) return
    setError(null)
    try {
      const { shows } = await listen.readList(f)
      if (!shows.length) return setError('There are no podcasts in that file.')
      await add(shows)
    } catch (e) {
      setError(errorText(e))
    } finally {
      if (file.current) file.current.value = ''
    }
  }
  const working = !!run && !run.over
  return (
    <Dialog title="Bring your podcasts from another app" onClose={onClose}>
      {!run && <p className="ldialog__say">Other podcast apps can save the list of what you follow as an OPML file, usually under their settings. Pick it here.</p>}
      {run && (
        <div className="ldialog__run" role="status">
          <span>{run.over ? `${run.of - run.failed.length} of ${run.of} added.` : `${run.done + 1} of ${run.of}: ${run.now}`}</span>
          <span className="ldialog__bar">
            <i style={{ width: `${(run.done / Math.max(1, run.of)) * 100}%` }} />
          </span>
        </div>
      )}
      {run?.over && run.failed.length > 0 && (
        <ul className="ldialog__failed">
          {run.failed.map((f) => (
            <li key={f.url}>
              <b>{f.title}</b> {f.why}
            </li>
          ))}
        </ul>
      )}
      {error && (
        <div className="mdialog__error" role="alert">
          {error}
        </div>
      )}
      <input ref={file} type="file" hidden accept=".opml,.xml,text/x-opml,text/xml,application/xml" aria-label="OPML file" onChange={(e) => void pick(e.target.files?.[0])} />
      <div className="mdialog__actions">
        <button type="button" className="btn btn--grey" onClick={onClose}>
          {working ? 'Stop' : run?.over ? 'Done' : 'Cancel'}
        </button>
        {!run && (
          <button type="button" className="btn btn--brand" onClick={() => file.current?.click()}>
            Pick the file
          </button>
        )}
        {run?.over && run.failed.length > 0 && (
          <button type="button" className="btn btn--brand" onClick={() => void add(run.failed)}>
            Try those again
          </button>
        )}
      </div>
    </Dialog>
  )
}
