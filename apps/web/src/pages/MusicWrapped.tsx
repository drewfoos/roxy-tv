import { useEffect, useRef, useState, type CSSProperties, type ReactNode } from 'react'
import { px } from '../api/client'
import { useNavigate } from 'react-router'
import { music, type Wrapped, type WrappedArtist } from '../api/music'
import { LoadError } from '../components/Connection'
import { useAsync } from '../hooks/useAsync'
import { player } from '../music/player'
import { toast } from '../music/toast'
import { MONTHS, MUTED_KEY, WEEKDAYS, dayName, hourName, ownZone, partOfDay, peakOf, soundtrack, wrappedSlides, type Slide } from '../music/wrapped'
import { canShareFile, cardFile, keepFile } from '../music/wrappedCard'
import '../styles/music.css'
import '../styles/wrapped.css'

/**
 * Roxy Wrapped on the web (the phone's is ui/phone/music/MusicWrapped.kt): a profile's year
 * in music as a story, a slide at a time. A press at a slide's left goes back, anywhere else
 * on; the arrow keys do the same and Escape closes it. On a wide screen it is a tall card in
 * the middle of the page; on a phone it fills it.
 */

const n = (x: number) => x.toLocaleString()

/** The slides' colours: a bold pair each, white words on all of them. */
const PALETTE: [string, string][] = [
  ['#4a1d96', '#e0457b'], ['#0b4f6c', '#01baef'], ['#7a1f1f', '#f26b38'],
  ['#14532d', '#22c55e'], ['#1e3a8a', '#8b5cf6'], ['#831843', '#f59e0b'],
]

export function MusicWrapped() {
  const navigate = useNavigate()
  const [year, setYear] = useState<number | null>(null)
  const zone = ownZone()
  const { data, error, loading, reload } = useAsync(`music-wrapped-${year ?? 0}-${zone}`, () => music.wrapped(year, zone))
  const close = () => navigate('/music')
  const play = async (ids: string[]) => {
    try {
      // The songs as they are now, in the story's order; one gone from the library is left out.
      const found = new Map((await music.tracksByIds(ids)).map((t) => [t.id, t]))
      const tracks = ids.flatMap((id) => (found.has(id) ? [found.get(id)!] : []))
      if (tracks.length === 0) toast.show('None of them is in the library')
      else player.playTracks(tracks, 0)
    } catch {
      toast.show('The songs could not be read')
    }
  }
  return (
    <div className="wr" data-testid="wrapped">
      <div className="wr__frame">
        {data ? (
          <Story key={data.year} w={data} onClose={close} onYear={setYear} onPlay={(ids) => void play(ids)} />
        ) : loading ? (
          <div className="wr__wait">
            <span className="spinner" />
          </div>
        ) : (
          <div className="wr__wait">
            <LoadError error={error} onRetry={() => reload()} />
          </div>
        )}
        <button type="button" className="wr__close" aria-label="Close" onClick={close}>
          ×
        </button>
      </div>
    </div>
  )
}

function Story({ w, onClose, onYear, onPlay }: { w: Wrapped; onClose: () => void; onYear: (y: number) => void; onPlay: (ids: string[]) => void }) {
  const slides = wrappedSlides(w)
  const [at, setAt] = useState(0)
  const go = (to: number) => setAt((now) => Math.max(0, Math.min(slides.length - 1, to ?? now)))
  const latest = useRef({ at, go, onClose })
  latest.current = { at, go, onClose }
  useEffect(() => {
    const key = (e: KeyboardEvent) => {
      if (e.key === 'ArrowRight' || e.key === ' ') latest.current.go(latest.current.at + 1)
      else if (e.key === 'ArrowLeft') latest.current.go(latest.current.at - 1)
      else if (e.key === 'Escape') latest.current.onClose()
      else return
      e.preventDefault()
    }
    window.addEventListener('keydown', key)
    return () => window.removeEventListener('keydown', key)
  }, [])
  const [muted, setMuted] = useState(() => localStorage.getItem(MUTED_KEY) === '1')
  const songs = soundtrack(slides, w)
  useSoundtrack(songs[at] ?? null, muted)
  const [top, bottom] = PALETTE[at % PALETTE.length]
  const slide = slides[at]
  return (
    <div
      className="wr__slide"
      data-testid={`wrapped-slide-${slide}`}
      style={{ '--wr-top': top, '--wr-bottom': bottom } as CSSProperties}
      onClick={(e) => {
        // A slide's buttons take their own presses.
        if ((e.target as HTMLElement).closest('button, a')) return
        const box = e.currentTarget.getBoundingClientRect()
        go(e.clientX - box.left < box.width / 3 ? at - 1 : at + 1)
      }}
    >
      <div className="wr__bars" aria-label={`Slide ${at + 1} of ${slides.length}`}>
        {slides.map((s, i) => (
          <span key={s} className={'wr__bar' + (i <= at ? ' wr__bar--on' : '')} />
        ))}
      </div>
      <div className="wr__body" key={slide}>
        <SlideBody slide={slide} w={w} onYear={onYear} onPlay={onPlay} />
      </div>
      {songs.some((id) => id != null) && (
        <button
          type="button"
          className="wr__mute"
          aria-pressed={muted}
          aria-label={muted ? 'Play the songs' : 'Silence the songs'}
          onClick={() => {
            localStorage.setItem(MUTED_KEY, muted ? '0' : '1')
            setMuted(!muted)
          }}
        >
          {muted ? '🔇' : '🔊'}
        </button>
      )}
    </div>
  )
}

/** How loud the story's songs play, and how long they take to come and go. */
const SNIPPET_VOLUME = 0.7
const FADE_MS = 500

/**
 * Plays the slide's song under it (song: a song of the library, null for none), a part from
 * a third of the way in, fading from one to the next; a slide with the same song lets it
 * play on. The music that was playing is paused while the story has songs and goes on
 * when it closes. Not a listen: the story's own sound, and nothing is reported.
 */
function useSoundtrack(song: string | null, muted: boolean) {
  const audio = useRef<HTMLAudioElement | null>(null)
  const playing = useRef<string | null>(null)
  const fade = useRef<ReturnType<typeof setInterval> | undefined>(undefined)
  // The music of the player, paused for the story and taken up again after it.
  useEffect(() => {
    const was = player.get().playing
    if (was) player.pause()
    return () => {
      clearInterval(fade.current)
      audio.current?.pause()
      if (audio.current) audio.current.src = ''
      if (was && !player.get().playing) player.toggle()
    }
  }, [])
  useEffect(() => {
    const a = (audio.current ??= new Audio())
    const ramp = (to: number, then?: () => void) => {
      clearInterval(fade.current)
      const from = a.volume
      const start = Date.now()
      fade.current = setInterval(() => {
        const t = Math.min(1, (Date.now() - start) / FADE_MS)
        a.volume = from + (to - from) * t
        if (t >= 1) {
          clearInterval(fade.current)
          then?.()
        }
      }, 40)
    }
    if (muted || song == null) {
      ramp(0, () => a.pause())
      if (muted) playing.current = null
      return
    }
    if (playing.current === song) {
      if (a.paused) void a.play().catch(() => {})
      ramp(SNIPPET_VOLUME)
      return
    }
    const start = () => {
      playing.current = song
      a.volume = 0
      a.src = music.streamUrl(song)
      a.onloadedmetadata = () => {
        if (Number.isFinite(a.duration) && a.duration > 30) a.currentTime = a.duration / 3
      }
      void a.play().catch(() => {}) // a browser that will not play before a press: the story goes on silent
      ramp(SNIPPET_VOLUME)
    }
    if (playing.current && !a.paused) ramp(0, start)
    else start()
  }, [song, muted])
}

/** A number that counts up to its value when its slide comes, as the services' stories do. */
function CountUp({ value, className }: { value: number; className?: string }) {
  const [shown, setShown] = useState(typeof requestAnimationFrame === 'function' ? 0 : value)
  useEffect(() => {
    if (typeof requestAnimationFrame !== 'function') return setShown(value)
    let frame = 0
    const start = performance.now()
    const step = (now: number) => {
      const t = Math.min(1, (now - start) / 900)
      setShown(Math.round(value * (1 - Math.pow(1 - t, 3))))
      if (t < 1) frame = requestAnimationFrame(step)
    }
    frame = requestAnimationFrame(step)
    return () => cancelAnimationFrame(frame)
  }, [value])
  return (
    <span className={className} aria-label={n(value)}>
      {n(shown)}
    </span>
  )
}

const Kicker = ({ children }: { children: ReactNode }) => <p className="wr__kicker">{children}</p>

function Cover({ art, size, round }: { art?: string; name: string; size: number; round?: boolean }) {
  const url = music.artUrl(art, px(size))
  const cls = 'wr__cover' + (round ? ' wr__cover--round' : '')
  return url ? (
    <img className={cls} src={url} alt="" width={size} height={size} />
  ) : (
    <span className={cls + ' wr__cover--none'} style={{ width: size, height: size }} aria-hidden="true">
      ♪
    </span>
  )
}

function Rank({ i, title, sub, art, round, small }: { i: number; title: string; sub: string; art?: string; round?: boolean; small?: boolean }) {
  return (
    <li className={'wr__rank' + (small ? ' wr__rank--small' : '')}>
      <span className="wr__n">{i}</span>
      {(art || !small) && <Cover art={art} name={title} size={small ? 40 : 52} round={round} />}
      <span className="wr__rankText">
        <b>{title}</b>
        {sub && <small>{sub}</small>}
      </span>
    </li>
  )
}

function SlideBody({ slide, w, onYear, onPlay }: { slide: Slide; w: Wrapped; onYear: (y: number) => void; onPlay: (ids: string[]) => void }) {
  switch (slide) {
    case 'intro':
      return (
        <>
          <Kicker>Roxy Wrapped</Kicker>
          <h1 className="wr__big wr__big--xl">Your {w.year} in music</h1>
          {w.listens === 0 ? (
            <p className="wr__line">Nothing was played in {w.year}.</p>
          ) : (
            <>
              <CountUp value={w.minutes} className="wr__count" />
              <p className="wr__line">minutes of music</p>
              <p className="wr__line">
                {n(w.listens)} songs played on {n(w.days)} days, by {n(w.artists)} artists.
              </p>
            </>
          )}
          {w.years.some((y) => y !== w.year) && (
            <div className="wr__years">
              {(w.years.includes(w.year) ? w.years : [w.year, ...w.years]).map((y) => (
                <button key={y} type="button" className={'wr__year' + (y === w.year ? ' wr__year--on' : '')} aria-pressed={y === w.year} onClick={() => y !== w.year && onYear(y)}>
                  {y}
                </button>
              ))}
            </div>
          )}
          {w.listens > 0 && <p className="wr__line wr__line--soft">Click or press → to go on</p>}
        </>
      )
    case 'topArtist': {
      const a = w.topArtists[0]
      return (
        <>
          <Kicker>Your top artist</Kicker>
          <div className="wr__hero">
            <Cover art={a.art} name={a.name} size={200} round />
          </div>
          <h1 className="wr__big">{a.name}</h1>
          <p className="wr__line">
            {n(a.plays)} plays, {n(a.minutes)} minutes.
          </p>
        </>
      )
    }
    case 'topArtists':
      return (
        <>
          <Kicker>Your top artists</Kicker>
          <ol className="wr__list">
            {w.topArtists.slice(0, 5).map((a, i) => (
              <Rank key={a.name} i={i + 1} title={a.name} sub={`${n(a.plays)} plays`} art={a.art} round />
            ))}
          </ol>
        </>
      )
    case 'topSong': {
      const s = w.topSongs[0]
      return (
        <>
          <Kicker>Your top song</Kicker>
          <div className="wr__hero">
            <Cover art={s.art} name={s.title} size={220} />
          </div>
          <h1 className="wr__big">{s.title}</h1>
          <p className="wr__line">{s.artist}</p>
          <p className="wr__line">Played {n(s.plays)} times.</p>
        </>
      )
    }
    case 'topSongs': {
      const ids = w.topSongs.flatMap((s) => (s.id ? [s.id] : []))
      return (
        <>
          <Kicker>Your top songs</Kicker>
          <ol className="wr__list">
            {w.topSongs.slice(0, 8).map((s, i) => (
              <Rank key={s.title + '\u001f' + s.artist} i={i + 1} title={s.title} sub={s.artist} art={s.art} small />
            ))}
          </ol>
          {ids.length > 0 && (
            <button type="button" className="wr__play" onClick={() => onPlay(ids)}>
              Play them
            </button>
          )}
        </>
      )
    }
    case 'albums':
      return (
        <>
          <Kicker>Albums you played most</Kicker>
          <ol className="wr__list">
            {w.topAlbums.map((a, i) => (
              <Rank key={a.id} i={i + 1} title={a.title} sub={a.artist} art={a.art} />
            ))}
          </ol>
        </>
      )
    case 'genres': {
      const most = Math.max(1, w.topGenres[0].plays)
      return (
        <>
          <Kicker>Your sound</Kicker>
          <h1 className="wr__big wr__big--xl">{w.topGenres[0].name}</h1>
          <div className="wr__genres">
            {w.topGenres.map((g) => (
              <div key={g.name}>
                <span>{g.name}</span>
                <i style={{ width: `${(g.plays / most) * 100}%` }} />
              </div>
            ))}
          </div>
        </>
      )
    }
    case 'when': {
      const month = peakOf(w.months)
      const hour = peakOf(w.hours)
      const part = partOfDay(w.hours)
      const day = peakOf(w.weekdays)
      const most = Math.max(1, ...w.months)
      return (
        <>
          <Kicker>When you listened</Kicker>
          {month >= 0 && <h1 className="wr__big">{MONTHS[month]} was your month</h1>}
          <div className="wr__months" aria-hidden="true">
            {w.months.map((c, i) => (
              <div key={i} className={'wr__month' + (i === month ? ' wr__month--on' : '')}>
                <span className="wr__monthBar">
                  <i style={{ height: `${Math.max(2, (c / most) * 100)}%` }} />
                </span>
                <small>{MONTHS[i][0]}</small>
              </div>
            ))}
          </div>
          {part && (
            <p className="wr__line">
              Mostly {part}
              {hour >= 0 ? `, most of all around ${hourName(hour)}.` : '.'}
            </p>
          )}
          {day >= 0 && <p className="wr__line">{WEEKDAYS[day]} had the most music.</p>}
        </>
      )
    }
    case 'found':
      return (
        <>
          <Kicker>New to you</Kicker>
          <p className="wr__countLine">
            <CountUp value={w.newArtists} className="wr__count" /> <span>artists</span>
          </p>
          <p className="wr__line">heard for the first time this year. The ones you came back to most:</p>
          <ol className="wr__list">
            {w.newArtistsTop.map((a: WrappedArtist, i) => (
              <Rank key={a.name} i={i + 1} title={a.name} sub={`${n(a.plays)} plays`} art={a.art} round small />
            ))}
          </ol>
        </>
      )
    case 'days': {
      const d = w.biggestDay!
      return (
        <>
          <Kicker>Your biggest day</Kicker>
          <h1 className="wr__big">{dayName(d.date)}</h1>
          <p className="wr__line">{n(d.listens)} songs in one day.</p>
          {w.streak && w.streak.days > 1 && (
            <>
              <Kicker>Longest streak</Kicker>
              <h2 className="wr__big wr__big--m">{n(w.streak.days)} days in a row</h2>
              <p className="wr__line">
                {dayName(w.streak.from)} to {dayName(w.streak.to)}.
              </p>
            </>
          )}
          {w.first && (
            <>
              <Kicker>Your first song of {w.year}</Kicker>
              <p className="wr__line">
                {w.first.title} · {w.first.artist}
              </p>
            </>
          )}
        </>
      )
    }
    case 'missing':
      return (
        <>
          <Kicker>Not in your library</Kicker>
          <p className="wr__countLine">
            <CountUp value={w.notInLibrary} className="wr__count" /> <span>plays</span>
          </p>
          <p className="wr__line">of songs you played elsewhere and do not have yet:</p>
          <ol className="wr__list">
            {w.missing.slice(0, 5).map((s, i) => (
              <Rank key={s.title + '\u001f' + s.artist} i={i + 1} title={s.title} sub={s.artist} small />
            ))}
          </ol>
        </>
      )
    case 'summary':
      return (
        <div className="wr__summary" data-testid="wrapped-summary">
          <Kicker>Roxy Wrapped {w.year}</Kicker>
          {w.topArtists[0] && (
            <div className="wr__sumTop">
              <Cover art={w.topArtists[0].art} name={w.topArtists[0].name} size={72} round />
              <div>
                <small>Top artist</small>
                <b>{w.topArtists[0].name}</b>
              </div>
            </div>
          )}
          <div className="wr__sumCols">
            <div>
              <small>Top artists</small>
              <ol>
                {w.topArtists.slice(0, 5).map((a) => (
                  <li key={a.name}>{a.name}</li>
                ))}
              </ol>
            </div>
            <div>
              <small>Top songs</small>
              <ol>
                {w.topSongs.slice(0, 5).map((s) => (
                  <li key={s.title + '\u001f' + s.artist}>{s.title}</li>
                ))}
              </ol>
            </div>
          </div>
          <div className="wr__sumCols">
            <div>
              <small>Minutes</small>
              <b>{n(w.minutes)}</b>
            </div>
            {w.topGenres[0] && (
              <div>
                <small>Top genre</small>
                <b>{w.topGenres[0].name}</b>
              </div>
            )}
          </div>
          <ShareButtons w={w} />
        </div>
      )
  }
}

/** Save image and Share: the summary drawn into a picture in this browser (it holds no address of the server). */
function ShareButtons({ w }: { w: Wrapped }) {
  const [file, setFile] = useState<File | null>(null)
  const [busy, setBusy] = useState(false)
  const made = async () => {
    if (file) return file
    const f = await cardFile(w, music.artUrl(w.topArtists[0]?.art, 480))
    setFile(f)
    return f
  }
  const run = async (what: (f: File) => Promise<void> | void) => {
    setBusy(true)
    try {
      await what(await made())
    } catch (e) {
      if ((e as Error)?.name !== 'AbortError') toast.show((e as Error)?.message || 'The picture could not be made')
    } finally {
      setBusy(false)
    }
  }
  const shareable = typeof navigator !== 'undefined' && typeof navigator.share === 'function'
  return (
    <div className="wr__share">
      <button type="button" className="wr__play" disabled={busy} onClick={() => void run((f) => keepFile(f))}>
        Save image
      </button>
      {shareable && (
        <button
          type="button"
          className="wr__play wr__play--ghost"
          disabled={busy}
          onClick={() =>
            void run(async (f) => {
              if (!canShareFile(f)) {
                keepFile(f)
                toast.show('This browser cannot share pictures: it was saved instead')
                return
              }
              await navigator.share({ files: [f], title: `Roxy Wrapped ${w.year}` })
            })
          }
        >
          Share
        </button>
      )}
    </div>
  )
}
