import { useEffect, useRef, useState } from 'react'
import { useParams } from 'react-router'
import { listen, type ListenChoices, type ListenShow } from '../api/listen'
import { saveOrSay } from '../app/saving'
import { LoadError } from '../components/Connection'
import { Footer } from '../components/Footer'
import { errorText } from '../components/Form'
import { IconAdd, IconAlert, IconCheck, IconClose, IconPlay, IconPodcast, IconSearch } from '../components/Icons'
import { Spinner } from '../components/Skeleton'
import { TopBar } from '../components/TopBar'
import { useAsync, useReloadOnFocus } from '../hooks/useAsync'
import { follow } from '../listen/actions'
import { BackTo } from '../listen/BackTo'
import { ItemRow, ListenCover, Notes } from '../listen/Parts'
import { listenPlayer, SPEEDS } from '../listen/player'
import { begun, dayOf, speedText, troubleOf } from '../listen/text'
import { useEpisodes } from '../listen/useEpisodes'
import { useListenChanges } from '../listen/useListen'
import { FloatingMenu, MenuItems, MoreButton, useMenu } from '../music/Menus'
import { Empty, ListSkeleton } from '../music/Parts'
import { useTintOf } from '../music/tint'
import { toast } from '../music/toast'
import '../styles/music.css'
import '../styles/listen.css'

/** /podcasts/show/:id: a podcast, with its episodes. */
export function PodcastShow() {
  const { id = '' } = useParams()
  const { data, error, loading, reload } = useAsync('listen-show-' + id, () => listen.show(id))
  useReloadOnFocus(reload)
  useListenChanges(reload)
  return (
    <div className="page page--phone lp">
      <TopBar phone="tab" />
      {data ? <Show key={id} show={data.show} about={data.about} choices={data.choices} reload={reload} /> : loading ? <Spinner /> : <LoadError error={error} title="This podcast couldn't be loaded" onRetry={() => reload()} />}
      <Footer />
    </div>
  )
}

function Show({ show, about, choices, reload }: { show: ListenShow; about: Parameters<typeof Notes>[0]['blocks']; choices: ListenChoices; reload: (silent?: boolean) => Promise<void> }) {
  const tint = useTintOf(listen.artUrl(show.image, 160))
  const [words, setWords] = useState('')
  const [q, setQ] = useState('')
  useEffect(() => {
    const t = setTimeout(() => setQ(words.trim()), words.trim() ? 250 : 0)
    return () => clearTimeout(t)
  }, [words])
  const oldest = choices.oldestFirst ?? show.serial ?? false
  const [unfinished, setUnfinished] = useState(false)
  const episodes = useEpisodes(show.id, { q, order: oldest ? 'oldest' : 'newest', unfinished })
  useListenChanges(episodes.reload)
  // Looked at: its feed is read anew when that was a while ago, and what is new joins the list.
  const asked = useRef(false)
  useEffect(() => {
    if (asked.current) return
    asked.current = true
    listen.refresh(show.id).then(
      (r) => {
        if (r.show.episodes !== show.episodes || r.show.trouble !== show.trouble) void Promise.all([reload(true), episodes.reload(true)])
      },
      () => undefined, // (what is here is shown: that it may be a little old is no failure of the page)
    )
  }, []) // eslint-disable-line react-hooks/exhaustive-deps
  const [following, setFollowing] = useState(show.following)
  const [saving, setSaving] = useState(false)
  useEffect(() => setFollowing(show.following), [show.following])
  const press = async () => {
    if (saving) return
    const to = !following
    setSaving(true)
    setFollowing(to)
    if (!(await follow(show, to))) setFollowing(!to)
    setSaving(false)
  }
  const choose = async (c: ListenChoices, what: string) => {
    // (A speed chosen in the player just now goes first: the answer names all that is chosen, and the player follows it.)
    const save = async () => {
      await listenPlayer.speedSaved()
      listenPlayer.chosen(show.id, await listen.choose(show.id, c))
    }
    if (!(await saveOrSay({ what, done: 'saved' }, save))) return
    await reload(true)
  }
  const first = useFirst(show, oldest)
  return (
    <div className="lshow" style={tint ? ({ '--one': tint.one, '--two': tint.two } as React.CSSProperties) : undefined}>
      <div className="lshow__light" aria-hidden="true" />
      <BackTo />
      <header className="lshow__head">
        <ListenCover image={show.image} title={show.title} hint={260} className="lshow__cover" />
        <div className="lshow__words">
          <h1>{show.title}</h1>
          {show.author && <p className="lshow__by">{show.author}</p>}
          <p className="lshow__facts">{[`${show.episodes.toLocaleString('en-US')} ${show.episodes === 1 ? 'episode' : 'episodes'}`, show.latestAt ? `latest ${dayOf(show.latestAt).replace(/^(Today|Yesterday)$/, (d) => d.toLowerCase())}` : ''].filter(Boolean).join(' · ')}</p>
          <div className="lshow__do">
            {first && (
              <button type="button" className="btn btn--white" onClick={() => listenPlayer.play(first.id)}>
                <IconPlay size={22} /> {first.says}
              </button>
            )}
            <button type="button" className={'btn ' + (following ? 'btn--grey' : 'btn--brand')} aria-pressed={following} aria-busy={saving || undefined} onClick={() => void press()}>
              {following ? <IconCheck size={20} /> : <IconAdd size={20} />} {following ? 'Following' : 'Follow'}
            </button>
            <ShowMenu show={show} choices={choices} oldest={oldest} choose={choose} reload={() => Promise.all([reload(true), episodes.reload(true)])} />
          </div>
        </div>
      </header>
      {show.trouble && (
        <p className="ltrouble" role="status">
          <IconAlert size={20} /> {troubleOf(show.trouble)}
        </p>
      )}
      {about.length > 0 && <About blocks={about} />}
      <div className="lshow__bar">
        <h2>Episodes</h2>
        <label className="lfind lfind--small">
          <IconSearch size={18} />
          <input value={words} onChange={(e) => setWords(e.target.value)} placeholder="Search its episodes" aria-label="Search its episodes" />
          {words && (
            <button type="button" onClick={() => setWords('')} aria-label="Clear the search">
              <IconClose size={18} />
            </button>
          )}
        </label>
        <button type="button" className={'chip' + (unfinished ? ' chip--on' : '')} aria-pressed={unfinished} onClick={() => setUnfinished(!unfinished)}>
          Not played
        </button>
        <button type="button" className="chip" onClick={() => void choose({ oldestFirst: !oldest }, 'The order')}>
          {oldest ? 'Oldest first' : 'Newest first'}
        </button>
      </div>
      {episodes.list.length > 0 ? (
        <>
          <div className="lrows lrows--one lrows--pad">
            {episodes.list.map((x) => (
              <ItemRow key={x.id} item={x} ofShow />
            ))}
          </div>
          <MoreOf {...episodes} />
        </>
      ) : episodes.busy ? (
        <div className="lrows--pad">
          <ListSkeleton count={8} />
        </div>
      ) : episodes.error ? (
        <LoadError error={episodes.error} title="Its episodes couldn't be loaded" onRetry={() => void episodes.reload()} />
      ) : (
        <Empty icon={<IconPodcast size={44} />} title={q ? `No episode called "${q}"` : unfinished ? 'All of it is played' : 'No episodes yet'} small>
          {q ? 'The search looks through the titles.' : unfinished ? 'New episodes show up here as they come.' : 'They show up here as soon as the podcast has some.'}
        </Empty>
      )}
    </div>
  )
}

/** What Play begins with: one that was begun, else where such a show is begun. */
function useFirst(show: ListenShow, oldest: boolean) {
  const { data, reload } = useAsync(`listen-first-${show.id}-${oldest}`, () => listen.episodes(show.id, { limit: 20, order: oldest ? 'oldest' : 'newest', unfinished: true }))
  useListenChanges(reload)
  const list = data?.episodes ?? []
  const was = list.filter(begun).sort((a, b) => (b.place!.heardAt > a.place!.heardAt ? 1 : -1))[0]
  if (was) return { id: was.id, says: 'Continue' }
  const one = list.find((x) => !x.part) ?? list[0]
  if (!one) return null
  return { id: one.id, says: oldest ? (list[0]?.id === one.id && !show.new ? 'Play' : 'Play next') : 'Play latest' }
}

/** More of a long list, as its end comes near; said, with Try again, when they don't come. */
function MoreOf({ list, total, error, busy, more }: ReturnType<typeof useEpisodes>) {
  const end = useRef<HTMLDivElement>(null)
  const left = total != null && list.length < total
  useEffect(() => {
    const el = end.current
    if (!el || !left || error || typeof IntersectionObserver === 'undefined') return
    const seen = new IntersectionObserver((es) => es.some((e) => e.isIntersecting) && void more(), { rootMargin: '900px 0px' })
    seen.observe(el)
    return () => seen.disconnect()
  }, [left, error, more, list.length])
  if (!left) return null
  return (
    <div ref={end} className="lshow__more">
      {error && <span>{error}</span>}
      <button type="button" className="lmore" disabled={busy} onClick={() => void more()}>
        {busy ? 'Loading…' : error ? 'Try again' : 'Show more'}
      </button>
    </div>
  )
}

/** What the podcast says of itself: its first lines, and the rest at a press. */
function About({ blocks }: { blocks: Parameters<typeof Notes>[0]['blocks'] }) {
  const [open, setOpen] = useState(false)
  const box = useRef<HTMLDivElement>(null)
  const [long, setLong] = useState(false)
  useEffect(() => {
    const el = box.current
    if (el && !open) setLong(el.scrollHeight > el.clientHeight + 4)
  }, [blocks, open])
  return (
    <div className={'labout' + (open ? ' labout--open' : '')}>
      <div ref={box} className="labout__words">
        <Notes blocks={blocks} />
      </div>
      {(long || open) && (
        <button type="button" className="lmore" onClick={() => setOpen(!open)}>
          {open ? 'Less' : 'More'}
        </button>
      )}
    </div>
  )
}

/** What of its start and its end is left out, in seconds. */
const LEFT_OUT = [0, 10, 15, 20, 30, 45, 60, 90, 120, 180]
const secondsText = (s: number) => (s === 0 ? 'Nothing' : s < 60 ? `${s} seconds` : s % 60 ? `${Math.floor(s / 60)} min ${s % 60} s` : `${s / 60} min`)

function ShowMenu({ show, choices, oldest, choose, reload }: { show: ListenShow; choices: ListenChoices; oldest: boolean; choose: (c: ListenChoices, what: string) => Promise<void>; reload: () => Promise<unknown> }) {
  const menu = useMenu()
  const refresh = async () => {
    try {
      const r = await listen.refresh(show.id, true)
      await reload()
      toast.show(r.show.trouble ? troubleOf(r.show.trouble) : r.show.episodes > show.episodes ? `${r.show.episodes - show.episodes} new` : 'Nothing new', r.show.trouble ? 6000 : undefined)
    } catch (e) {
      toast.show(errorText(e), 6000)
    }
  }
  return (
    <>
      <MoreButton label="Settings of this podcast" onClick={menu.toggle} open={!!menu.at} />
      {menu.at && (
        <FloatingMenu at={menu.at} onClose={menu.close} wide>
          <div className="lset">
            <label>
              <span>Speed</span>
              <select value={choices.speed ?? 0} onChange={(e) => void choose({ speed: Number(e.target.value) }, 'The speed')}>
                <option value={0}>As usual</option>
                {SPEEDS.map((s) => (
                  <option key={s} value={s}>
                    {speedText(s)}
                  </option>
                ))}
                {choices.speed && !(SPEEDS as readonly number[]).includes(choices.speed) ? <option value={choices.speed}>{speedText(choices.speed)}</option> : null}
              </select>
            </label>
            <LeaveOut label="Skip at the start" ms={choices.skipStartMs} onChange={(ms) => void choose({ skipStartMs: ms }, 'What is skipped')} />
            <LeaveOut label="Skip at the end" ms={choices.skipEndMs} onChange={(ms) => void choose({ skipEndMs: ms }, 'What is skipped')} />
          </div>
          <div className="mmenu__line" role="separator" />
          <MenuItems
            onClose={menu.close}
            items={[
              { label: oldest ? 'Newest first' : 'Oldest first', onSelect: () => void choose({ oldestFirst: !oldest }, 'The order') },
              { label: 'Look for new episodes', onSelect: () => void refresh() },
              ...(show.link ? [{ label: 'Its website', onSelect: () => void window.open(show.link, '_blank', 'noopener,noreferrer') }] : []),
            ]}
          />
        </FloatingMenu>
      )}
    </>
  )
}

function LeaveOut({ label, ms = 0, onChange }: { label: string; ms?: number; onChange: (ms: number) => void }) {
  const s = Math.round(ms / 1000)
  const all = LEFT_OUT.includes(s) ? LEFT_OUT : [...LEFT_OUT, s].sort((a, b) => a - b)
  return (
    <label>
      <span>{label}</span>
      <select value={s} onChange={(e) => onChange(Number(e.target.value) * 1000)}>
        {all.map((n) => (
          <option key={n} value={n}>
            {secondsText(n)}
          </option>
        ))}
      </select>
    </label>
  )
}
