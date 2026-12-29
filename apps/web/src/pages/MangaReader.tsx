import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import { useNavigate, useParams } from 'react-router'
import { manga, type MangaChoices, type MangaVolumePage, type PageSize } from '../api/manga'
import { useAsync } from '../hooks/useAsync'
import { saveOrSay } from '../app/saving'
import { Art } from '../components/Cards'
import { LoadError } from '../components/Connection'
import { px } from '../api/imageWidths'
import { IconBack, IconFullscreen, IconFullscreenExit, IconList, IconSettings, IconCheck } from '../components/Icons'
import { land } from '../manga/fly'
import { useGlow } from '../manga/glow'
import { chapterAt, directionOf, lastOf, modeOf, openingOf, openings as openingsOf, pageWords, startPage, wanted } from '../manga/layout'
import { look, STRIP_MAX, STRIP_MIN, useLook } from '../manga/look'
import { heightOf, Paged, type PagesHandle } from '../manga/Paged'
import { ChaptersSheet, SettingsSheet } from '../manga/Panels'
import { PageSlider } from '../manga/PageSlider'
import { PlaceKeeper, unsentPlace } from '../manga/place'
import { Strip, type Near } from '../manga/Strip'
import { usePresent } from '../manga/usePresent'
import { copyFor, line } from '../manga/line'
import { PageLane } from '../manga/lane'
import { ratio } from '../manga/turning'
import '../styles/manga.css'

/** How long the controls stay when a volume opens, and after the mouse left them. */
const SHOWN_FIRST_MS = 2600
const SHOWN_AFTER_MS = 900
const span = ([from, to]: [number, number]) => Array.from({ length: Math.max(0, to - from + 1) }, (_, i) => from + i)

/** Openings fetched ahead, and how near the end the next volume is got ready. */
const AHEAD = 4
const NEXT_WITHIN = 5

/**
 * /manga/read/:id: a volume, over the whole window. Every volume is one page (App keys it
 * so): going to the next keeps fullscreen.
 */
export function MangaReader() {
  const { id = '' } = useParams()
  const { data, error, fresh, reload } = useAsync(`manga-volume:${id}`, () => manga.volume(id), [id])
  const nav = useNavigate()
  const l = useLook()
  useEffect(() => {
    document.body.classList.add('reading')
    return () => {
      document.body.classList.remove('reading')
      if (document.fullscreenElement) void document.exitFullscreen().catch(() => undefined)
    }
  }, [])
  const seriesId = data?.series.id
  const leave = useCallback(() => {
    // Back to where one came from; opened by its address, to the series.
    if ((window.history.state as { idx?: number } | null)?.idx) nav(-1)
    else nav(seriesId ? `/manga/series/${seriesId}` : '/manga', { replace: true })
  }, [nav, seriesId])
  // What an earlier visit left in memory says where one was then: the server is waited
  // for, unless it does not answer.
  const ready = data && (fresh || error)
  return (
    <div className={'mr mr--' + l.back}>
      {ready ? (
        <Reader key={data.volume.id} data={data} leave={leave} />
      ) : error ? (
        <div className="mr__error">
          <button type="button" className="mrbtn mr__out" onClick={leave} aria-label="Back">
            <IconBack size={26} />
          </button>
          <LoadError error={error} title="This volume couldn't be opened" onRetry={() => reload()} />
        </div>
      ) : (
        <div className="mr__wait">
          <div className="spinner" />
        </div>
      )}
    </div>
  )
}

/** The window's size, as the pages have it. */
function useWindow() {
  const [size, setSize] = useState(() => ({ w: window.innerWidth, h: window.innerHeight }))
  useEffect(() => {
    const on = () => setSize({ w: window.innerWidth, h: window.innerHeight })
    window.addEventListener('resize', on)
    return () => window.removeEventListener('resize', on)
  }, [])
  return size
}

function useFullscreen(): [boolean, () => void] {
  const [on, setOn] = useState(() => !!document.fullscreenElement)
  useEffect(() => {
    const change = () => setOn(!!document.fullscreenElement)
    document.addEventListener('fullscreenchange', change)
    return () => document.removeEventListener('fullscreenchange', change)
  }, [])
  // The whole page, not the reader's box: a note at the foot of the page shows over it.
  const toggle = () => void (document.fullscreenElement ? document.exitFullscreen() : document.documentElement.requestFullscreen?.())?.catch(() => undefined)
  return [on, toggle]
}

function Reader({ data, leave }: { data: MangaVolumePage; leave: () => void }) {
  const { volume, series, chapters, next, previous, version } = data
  const nav = useNavigate()
  const l = useLook()
  const size = useWindow()
  const [full, toggleFull] = useFullscreen()

  // ---- the pages, and how they are shown ----
  const [sizes, setSizes] = useState<PageSize[]>(data.pages)
  const onShape = useCallback((n: number, w: number, h: number) => {
    // Only for a page whose size the server could not tell.
    setSizes((was) => (was[n]?.[0] || !w || !h ? was : was.map((s, i) => (i === n ? [w, h] : s))))
  }, [])
  const [choices, setChoices] = useState<MangaChoices>(data.choices)
  const choose = async (change: Partial<MangaChoices>) => {
    const before = choices
    setChoices({ ...choices, ...change })
    const ok = await saveOrSay({ what: `How you read "${series.title}"`, done: 'saved' }, () => manga.choose(series.id, change))
    if (!ok) setChoices((now) => ({ ...now, ...Object.fromEntries(Object.keys(change).map((k) => [k, before[k as keyof MangaChoices]])) }))
  }
  const mode = modeOf(choices, volume, size.w, size.h)
  const direction = directionOf(choices)
  const all = useMemo(() => openingsOf(sizes, mode === 'double', choices.shifted), [sizes, mode, choices.shifted])

  // ---- where one is ----
  const [page, setPage] = useState(() => {
    // A place this browser could not tell the server is where one was, if it is the later one.
    const mine = unsentPlace(volume.id)
    if (mine && (!volume.progress || mine.at > Date.parse(volume.progress.readAt))) return startPage({ ...volume, progress: { page: mine.page, finished: false, readAt: '' } })
    return startPage(volume)
  })
  const [ended, setEnded] = useState(false)
  const [goTo, setGoTo] = useState<{ page: number; resume?: boolean }>({ page, resume: true })
  const at = ended ? all.length : openingOf(all, page)
  const opening = all[Math.min(at, all.length - 1)]

  // ---- the place, kept ----
  const [notSaved, setNotSaved] = useState(false)
  const keeper = useRef<PlaceKeeper | null>(null)
  useEffect(() => {
    const k = new PlaceKeeper(volume.id, volume.pages, setNotSaved)
    keeper.current = k
    const away = () => document.visibilityState === 'hidden' && k.flush()
    const gone = () => k.flush()
    document.addEventListener('visibilitychange', away)
    window.addEventListener('pagehide', gone)
    return () => {
      document.removeEventListener('visibilitychange', away)
      window.removeEventListener('pagehide', gone)
      k.close()
      keeper.current = null
    }
  }, [volume.id, volume.pages])
  const reached = useCallback((n: number) => keeper.current?.reached(n), [])

  // ---- the controls ----
  const [open, setOpen] = useState(true)
  const [near, setNear] = useState(false)
  const [sheet, setSheet] = useState<'none' | 'settings' | 'chapters'>('none')
  const [settings, settingsGoing] = usePresent(sheet === 'settings')
  const [list, listGoing] = usePresent(sheet === 'chapters')
  const shown = open || near || sheet !== 'none' || ended || notSaved
  const hide = useRef<ReturnType<typeof setTimeout> | undefined>(undefined)
  useEffect(() => {
    hide.current = setTimeout(() => setOpen(false), SHOWN_FIRST_MS)
    return () => clearTimeout(hide.current)
  }, [])
  const showControls = (on: boolean) => {
    clearTimeout(hide.current)
    setOpen(on)
  }
  const leaving = useRef<ReturnType<typeof setTimeout> | undefined>(undefined)
  useEffect(() => () => clearTimeout(leaving.current), [])
  const mouse = (e: React.PointerEvent) => {
    if (e.pointerType !== 'mouse' || e.buttons) return
    const edge = e.clientY < 84 || e.clientY > size.h - 104
    clearTimeout(leaving.current)
    if (edge) setNear(true)
    else if (near) leaving.current = setTimeout(() => setNear(false), SHOWN_AFTER_MS)
  }

  // ---- turning ----
  const [first, setFirst] = useState(0)
  const toNext = () => {
    if (next) nav(`/manga/read/${next.id}`, { replace: true })
  }
  /** To an opening; one past the last is the card at the end. */
  const show = (to: number) => {
    if (to >= all.length) {
      setEnded(true)
      return
    }
    const n = lastOf(all[to])
    setEnded(false)
    setPage(n)
    reached(n)
  }
  const turn = (dir: 1 | -1): boolean => {
    showControls(false)
    setNear(false)
    if (dir > 0 && ended) {
      if (next) toNext()
      return !!next
    }
    if (dir < 0 && at === 0) {
      setFirst((n) => n + 1) // says that this is the first page
      return false
    }
    show(at + dir)
    return true
  }
  /** To a page, from the slider or the chapters. */
  const go = (n: number) => {
    setEnded(false)
    setPage(mode === 'strip' ? n : lastOf(all[openingOf(all, n)]))
    setGoTo({ page: n })
    reached(n)
  }
  const chapter = chapterAt(chapters, mode === 'strip' ? page : (opening?.[0] ?? 0))
  const chapterBy = (dir: 1 | -1) => {
    const from = mode === 'strip' ? page : (opening?.[0] ?? 0)
    const to = dir > 0 ? chapters.find((c) => c.page > from) : [...chapters].reverse().find((c) => c.page < from)
    if (to) go(to.page)
  }
  // Another layout: a strip begins at the page that was on screen.
  const wasStrip = useRef(mode === 'strip')
  useEffect(() => {
    if (mode === 'strip' && !wasStrip.current) setGoTo({ page, resume: true })
    if (mode !== 'strip' && wasStrip.current) setEnded(false)
    wasStrip.current = mode === 'strip'
  }, [mode]) // eslint-disable-line react-hooks/exhaustive-deps

  // ---- the keyboard ----
  const handle = useRef<PagesHandle | null>(null)
  const keys = (e: KeyboardEvent) => {
    if (e.ctrlKey || e.metaKey || e.altKey) return
    if (e.key === 'Escape') {
      if (sheet !== 'none') setSheet('none')
      else if (!document.fullscreenElement) leave()
      return
    }
    const on = e.target as HTMLElement | null
    if (e.key === 'Tab') showControls(true)
    // A slider keeps its arrows, a button its Space and Enter; an open sheet everything.
    if (sheet !== 'none' || on?.closest?.('input, textarea, select')) return
    // A button pressed with the mouse keeps the focus: Space is for the pages all the same.
    const held = on?.closest?.<HTMLElement>('button, a') ?? null
    const press = held != null && !!held.matches(':focus-visible')
    if (held && !press) held.blur()
    const strip = mode === 'strip'
    const onward = (dir: 1 | -1) => {
      if (!handle.current?.scroll(dir) && !strip) turn(dir)
    }
    const act: Record<string, (() => void) | undefined> = {
      ArrowRight: () => (strip ? onward(1) : turn(direction === 'rtl' ? -1 : 1)),
      ArrowLeft: () => (strip ? onward(-1) : turn(direction === 'rtl' ? 1 : -1)),
      ArrowDown: () => (strip ? document.querySelector('.mrstrip')?.scrollBy({ top: e.repeat ? 70 : 140, behavior: e.repeat ? 'auto' : 'smooth' }) : onward(1)),
      ArrowUp: () => (strip ? document.querySelector('.mrstrip')?.scrollBy({ top: e.repeat ? -70 : -140, behavior: e.repeat ? 'auto' : 'smooth' }) : onward(-1)),
      ' ': press ? undefined : () => onward(e.shiftKey ? -1 : 1),
      Enter: press || !ended ? undefined : toNext,
      PageDown: () => onward(1),
      PageUp: () => onward(-1),
      Home: () => go(0),
      End: () => go(volume.pages - 1),
      '[': () => chapterBy(-1),
      ']': () => chapterBy(1),
      '+': () => (strip ? look.set({ strip: Math.min(STRIP_MAX, l.strip + 80) }) : handle.current?.zoom(1)),
      '=': () => (strip ? look.set({ strip: Math.min(STRIP_MAX, l.strip + 80) }) : handle.current?.zoom(1)),
      '-': () => (strip ? look.set({ strip: Math.max(STRIP_MIN, l.strip - 80) }) : handle.current?.zoom(-1)),
      '0': () => (strip ? look.set({ strip: 800 }) : handle.current?.zoom(0)),
      f: toggleFull,
      m: () => showControls(!shown),
    }
    const run = act[e.key.length === 1 ? e.key.toLowerCase() : e.key]
    if (!run) return
    e.preventDefault()
    run()
  }
  const live = useRef(keys)
  live.current = keys
  useEffect(() => {
    const on = (e: KeyboardEvent) => live.current(e)
    window.addEventListener('keydown', on)
    return () => window.removeEventListener('keydown', on)
  }, [])

  // ---- which copy of a page ----
  // On a slow line a page comes at the width it is drawn at (line.ts); looked at closely, as
  // it is in its file. What a page was asked for as stays: else it would be fetched twice.
  const askedAs = useRef(new Map<number, number>())
  const [whole, setWhole] = useState<ReadonlySet<number>>(() => new Set())
  const drawn = useRef<(n: number) => number>(() => 0)
  drawn.current = (n) => {
    if (mode === 'strip') return Math.min(l.strip, size.w)
    const together = all[openingOf(all, n)] ?? [n]
    return heightOf(together.reduce((sum, m) => sum + ratio(sizes[m]), 0), size, l.fit) * ratio(sizes[n])
  }
  const urlOf = useCallback(
    (n: number) => {
      let w = whole.has(n) ? 0 : askedAs.current.get(n)
      if (w == null) askedAs.current.set(n, (w = line.slow() ? copyFor(px(drawn.current(n)), data.pages[n]?.[0] ?? 0) : 0))
      return manga.pageUrl(volume.id, n, version, w || undefined)
    },
    [volume.id, version, whole, data.pages],
  )
  const closely = useRef<() => void>(() => {})
  closely.current = () => {
    if (opening?.some((n) => askedAs.current.get(n) && !whole.has(n))) setWhole((was) => new Set([...was, ...opening]))
  }
  const onZoom = useCallback(() => closely.current(), [])
  const thumbOf = useCallback((n: number) => manga.pageUrl(volume.id, n, version, px(110)), [volume.id, version])

  // ---- the light behind the pages ----
  const glow = useGlow(l.back === 'glow' ? urlOf(mode === 'strip' ? page : (opening?.[0] ?? 0)) : null)
  // The cover that flew here goes when the page it became is drawn.
  const firstUrl = useRef(urlOf(mode === 'strip' ? page : (opening?.[0] ?? 0)))
  useEffect(() => {
    const img = new Image()
    img.onload = img.onerror = () => land()
    img.src = firstUrl.current
    return () => {
      img.onload = img.onerror = null
    }
  }, [])

  // ---- pages got ready ----
  const nearEnd = page >= volume.pages - NEXT_WITHIN
  const [ahead, setAhead] = useState<string[]>([])
  useEffect(() => {
    if (!nearEnd || !next) return
    let live = true
    // The next volume's first pages: it opens as this one goes on.
    manga
      .volume(next.id)
      .then((v) => live && setAhead([0, 1, 2].filter((n) => n < v.pages.length).map((n) => manga.pageUrl(next.id, n, v.version))))
      .catch(() => undefined) // (asked for again when it is opened)
    return () => {
      live = false
    }
  }, [nearEnd, next])
  // What is looked at has the line to itself; then what comes next, a few at a time.
  const [strip, setStrip] = useState<Near>({ seen: [page, page], near: [page, page] })
  const seenKey = (mode === 'strip' ? span(strip.seen) : (opening ?? [])).join()
  const nearKey = (mode === 'strip' ? [...span([strip.seen[1] + 1, strip.near[1]]), ...span([strip.near[0], strip.seen[0] - 1]).reverse()] : wanted(all, Math.min(at, all.length - 1), AHEAD)).join()
  const [, setBegun] = useState(0)
  const lane = useRef<PageLane | null>(null)
  lane.current ??= new PageLane(() => setBegun((n) => n + 1))
  useEffect(() => () => lane.current?.close(), [])
  useEffect(() => {
    const urls = (key: string) => (key ? key.split(',').map((n) => urlOf(Number(n))) : [])
    lane.current?.want(urls(seenKey), [...urls(nearKey), ...ahead])
  }, [seenKey, nearKey, ahead, urlOf])
  const onScreen = new Set(seenKey.split(',').map(Number))
  const may = (n: number) => onScreen.has(n) || !!lane.current?.has(urlOf(n))

  const end = (
    <EndCard
      data={data}
      onNext={toNext}
      onLeave={leave}
    />
  )
  return (
    <div className={'mrview' + (shown ? ' mrview--shown' : '')} tabIndex={-1} onPointerMove={mouse} style={{ '--glow-a': glow.left, '--glow-b': glow.right } as React.CSSProperties}>
      {l.back === 'glow' && <div className="mrglow" aria-hidden="true" />}
      {mode === 'strip' ? (
        <Strip
          pages={sizes}
          width={l.strip}
          seams={!volume.strip}
          goTo={goTo}
          urlOf={urlOf}
          may={may}
          onNear={setStrip}
          onShape={onShape}
          handle={handle}
          onPress={() => showControls(!shown)}
          onPage={(n, moved) => {
            setPage(n)
            if (!moved) return
            reached(n)
            if (sheet === 'none') showControls(false)
          }}
          end={end}
        />
      ) : (
        <Paged openings={all} pages={sizes} at={at} direction={direction} fit={l.fit} turn={l.turn} size={size} urlOf={urlOf} may={may} onZoom={onZoom} onTurn={turn} onMiddle={() => showControls(!shown)} onShape={onShape} handle={handle} end={end} />
      )}

      <header className="mrtop" inert={!shown}>
        <button type="button" className="mrbtn" onClick={leave} aria-label="Back" title="Back">
          <IconBack size={26} />
        </button>
        <div className="mrtop__names">
          <b>{series.title}</b>
          <span>
            {volume.name}
            {chapter && ` · ${chapter.name}`}
            {chapter?.title && `: ${chapter.title}`}
          </span>
        </div>
        <button type="button" className={'mrbtn' + (sheet === 'chapters' ? ' mrbtn--on' : '')} onClick={() => setSheet((s) => (s === 'chapters' ? 'none' : 'chapters'))} aria-label="Chapters" title="Chapters" aria-expanded={sheet === 'chapters'}>
          <IconList size={24} />
        </button>
        <button type="button" className={'mrbtn' + (sheet === 'settings' ? ' mrbtn--on' : '')} onClick={() => setSheet((s) => (s === 'settings' ? 'none' : 'settings'))} aria-label="Reading settings" title="Reading settings" aria-expanded={sheet === 'settings'}>
          <IconSettings size={24} />
        </button>
        {document.fullscreenEnabled && (
          <button type="button" className="mrbtn" onClick={toggleFull} aria-label={full ? 'Leave fullscreen' : 'Fullscreen'} title={full ? 'Leave fullscreen' : 'Fullscreen'}>
            {full ? <IconFullscreenExit size={24} /> : <IconFullscreen size={24} />}
          </button>
        )}
      </header>

      <footer className="mrfoot" inert={!shown}>
        {notSaved && (
          <div className="mrfoot__note" role="status">
            Your place isn't saved on the server yet. Roxy keeps trying.
          </div>
        )}
        {volume.pages > 1 && !(ended && mode !== 'strip') && (
          <div className="mrfoot__row">
            <PageSlider page={page} pages={volume.pages} chapters={chapters} direction={mode === 'strip' ? 'ltr' : direction} onGo={go} thumbOf={thumbOf} />
            <span className="mrfoot__page">{pageWords(mode === 'strip' ? [page] : opening, volume.pages)}</span>
          </div>
        )}
      </footer>
      <span className="mrcount" aria-hidden="true">
        {ended && mode !== 'strip' ? '' : pageWords(mode === 'strip' ? [page] : opening, volume.pages)}
      </span>
      {first > 0 && (
        <div key={first} className="mrfirst" role="status">
          {previous ? `The first page. ${previous.name} is in the list of chapters.` : 'This is the first page'}
        </div>
      )}
      {settings && <SettingsSheet mode={mode} choices={choices} direction={direction} onChoose={(c) => void choose(c)} going={settingsGoing} onClose={() => setSheet('none')} />}
      {list && (
        <ChaptersSheet
          data={data}
          page={mode === 'strip' ? page : (opening?.[0] ?? 0)}
          going={listGoing}
          onGo={(n) => {
            go(n)
            setSheet('none')
          }}
          onClose={() => setSheet('none')}
        />
      )}
    </div>
  )
}

/** After the last page: the volume is read, and the next one is a press away. */
function EndCard({ data, onNext, onLeave }: { data: MangaVolumePage; onNext: () => void; onLeave: () => void }) {
  const { volume, next, series, edition } = data
  return (
    <div className="mrend">
      <span className="mrend__done">
        <IconCheck size={18} /> {volume.name} read
      </span>
      {next ? (
        <>
          <button type="button" className="mrend__next" onClick={onNext} aria-label={`Read ${next.name}`}>
            <span className="mrend__cover">
              <Art title={next.name} hint={220} pick={(w) => manga.artUrl(next.cover, w)} />
            </span>
          </button>
          <span className="mrend__up">Up next</span>
          <b className="mrend__name">{next.name}</b>
          <button type="button" className="btn btn--brand" onClick={onNext}>
            Read {next.name}
          </button>
        </>
      ) : (
        <>
          <b className="mrend__name">{edition.kind === 'extra' ? series.title : "You're up to date"}</b>
          <p>{edition.kind === 'extra' ? '' : `That was the last volume of ${series.title} in your library.`}</p>
        </>
      )}
      <button type="button" className="btn btn--grey" onClick={onLeave}>
        Back to {series.title}
      </button>
    </div>
  )
}
