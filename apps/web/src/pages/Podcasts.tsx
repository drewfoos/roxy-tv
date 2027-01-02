import { useEffect, useMemo, useState, type ReactNode } from 'react'
import { Link, useSearchParams } from 'react-router'
import { listen, type ListenHome, type ListenItem, type ListenShow } from '../api/listen'
import { Row } from '../components/Cards'
import { LoadError, Said } from '../components/Connection'
import { Footer } from '../components/Footer'
import { IconAdd, IconClose, IconPodcast, IconSearch } from '../components/Icons'
import { SideHat } from '../components/SideHat'
import { TopBar } from '../components/TopBar'
import { useAsync, useReloadOnFocus } from '../hooks/useAsync'
import { Later, useGrowing } from '../hooks/useGrowing'
import { AddByAddress, ImportShows, isAddress } from '../listen/Add'
import { moveNext, knowNext, useNext } from '../listen/next'
import { BegunTile, BookTile, FoundBookTile, FoundShowTile, ItemRow, ListenCover, PlayRing, ShowTile } from '../listen/Parts'
import { byOf, dayOf, howLong, itemPath, numberOf, shareOf, showPath } from '../listen/text'
import { useListenChanges, usePlaceOn } from '../listen/useListen'
import { FloatingMenu, MenuItems, useMenu } from '../music/Menus'
import { Empty, TileSkeleton } from '../music/Parts'
import { useReorder } from '../music/Reorder'
import { saveFile } from '../music/save'
import { useTintOf } from '../music/tint'
import '../styles/music.css'
import '../styles/listen.css'

const KINDS = [
  { id: '', label: 'All' },
  { id: 'podcasts', label: 'Podcasts' },
  { id: 'books', label: 'Audiobooks' },
] as const
type Kind = (typeof KINDS)[number]['id']

/** How long what is heard most stands before it is asked for again. */
const CHARTS_FRESH_MS = 30 * 60_000
const NEW_SHOWN = 8
const NEXT_SHOWN = 5

const plain = (s: string) =>
  s
    .normalize('NFD')
    .replace(/[̀-ͯ]/g, '')
    .toLowerCase()
/** Every word typed is in one of its names. */
export function named(typed: string, ...names: (string | undefined)[]): boolean {
  const text = plain(names.filter(Boolean).join(' '))
  return plain(typed)
    .split(/\s+/)
    .filter(Boolean)
    .every((w) => text.includes(w))
}

/** What the page opens with: what was heard last, else what is next in line, else the newest. */
export function opensWith(home: ListenHome, kind: Kind): { item: ListenItem; says: string } | null {
  const of = (list: ListenItem[]) => list.find((x) => !kind || (kind === 'books') === (x.kind === 'book'))
  const begun = of(home.continue)
  if (begun) return { item: begun, says: 'Continue listening' }
  const next = of(home.next)
  if (next) return { item: next, says: 'Up next' }
  const fresh = of(home.new)
  return fresh ? { item: fresh, says: 'New' } : null
}

/** /podcasts: what was begun, what is next, what is new, the shows and the books, and what else there is. */
export function Podcasts() {
  const [params, setParams] = useSearchParams()
  const { data, error, loading, reload } = useAsync('listen-home', listen.home)
  useReloadOnFocus(reload)
  useListenChanges(reload)
  useEffect(() => {
    if (data) knowNext(data.next)
  }, [data])
  const typed = params.get('q') ?? ''
  const kind = (KINDS.find((k) => k.id === params.get('c'))?.id ?? '') as Kind
  const change = (key: string, value: string) =>
    setParams(
      (was) => {
        const next = new URLSearchParams(was)
        if (value) next.set(key, value)
        else next.delete(key)
        return next
      },
      { replace: true },
    )
  const [dialog, setDialog] = useState<{ open: 'none' | 'address' | 'import'; url?: string }>({ open: 'none' })
  return (
    <div className="page page--tab page--phone lp">
      <TopBar phone="tab" />
      <div className="lhead">
        <SideHat />
        <h1>Podcasts &amp; Audiobooks</h1>
        <Search typed={typed} onType={(q) => change('q', q)} />
        <More onAddress={() => setDialog({ open: 'address' })} onImport={() => setDialog({ open: 'import' })} canExport={!!data?.shows.length} />
      </div>
      {!typed && (
        <div className="lkinds" role="group" aria-label="Show">
          {KINDS.map((k) => (
            <button key={k.id} type="button" className={'chip' + (k.id === kind ? ' chip--on' : '')} aria-pressed={k.id === kind} onClick={() => change('c', k.id)}>
              {k.label}
            </button>
          ))}
        </div>
      )}
      {typed ? (
        <Found typed={typed} home={data} onAddress={(url) => setDialog({ open: 'address', url })} />
      ) : loading && !data ? (
        <>
          <div className="lhero lhero--wait bone" />
          <TileSkeleton count={8} />
        </>
      ) : !data ? (
        <LoadError error={error} title="Your podcasts couldn't be loaded" onRetry={() => reload()} />
      ) : (
        <HomeOf home={data} kind={kind} />
      )}
      {dialog.open === 'address' && <AddByAddress initial={dialog.url} onClose={() => setDialog({ open: 'none' })} />}
      {dialog.open === 'import' && <ImportShows onClose={() => setDialog({ open: 'none' })} />}
      <Footer />
    </div>
  )
}

/** What is typed is looked for a moment after the last key. */
function Search({ typed, onType }: { typed: string; onType: (q: string) => void }) {
  const [words, setWords] = useState(typed)
  // (Changed from outside: Back, or a link to the page without a search.)
  useEffect(() => setWords((was) => (was.trim() === typed ? was : typed)), [typed])
  useEffect(() => {
    if (words.trim() === typed) return
    const t = setTimeout(() => onType(words.trim()), words.trim() ? 350 : 0)
    return () => clearTimeout(t)
  }, [words]) // eslint-disable-line react-hooks/exhaustive-deps
  return (
    <form
      className="lfind"
      role="search"
      onSubmit={(e) => {
        e.preventDefault()
        onType(words.trim())
      }}
    >
      <IconSearch size={20} />
      <input value={words} onChange={(e) => setWords(e.target.value)} placeholder="Find a podcast or an audiobook" aria-label="Find a podcast or an audiobook" enterKeyHint="search" />
      {words && (
        <button type="button" onClick={() => setWords('')} aria-label="Clear the search">
          <IconClose size={18} />
        </button>
      )}
    </form>
  )
}

function More({ onAddress, onImport, canExport }: { onAddress: () => void; onImport: () => void; canExport: boolean }) {
  const menu = useMenu()
  return (
    <>
      <button type="button" className="lhead__add" onClick={menu.toggle} aria-label="Add podcasts" title="Add podcasts" aria-haspopup="menu" aria-expanded={!!menu.at}>
        <IconAdd size={24} />
      </button>
      {menu.at && (
        <FloatingMenu at={menu.at} onClose={menu.close}>
          <MenuItems
            onClose={menu.close}
            items={[
              { label: 'Add by address', onSelect: onAddress },
              { label: 'Bring from another app', onSelect: onImport },
              ...(canExport ? [{ label: 'Save my list as a file', onSelect: () => saveFile(listen.exportUrl()) }] : []),
            ]}
          />
        </FloatingMenu>
      )}
    </>
  )
}

function HomeOf({ home, kind }: { home: ListenHome; kind: Kind }) {
  const line = useNext() ?? home.next
  const podcasts = kind !== 'books'
  const books = kind !== 'podcasts'
  const top = opensWith(home, kind)
  const is = (x: ListenItem) => (x.kind === 'book' ? books : podcasts)
  // (One line for both kinds: shown whole, where it has any of the kind that is looked at.)
  const lined = line.some(is) ? line : []
  const others = home.continue.filter((x) => is(x) && x.id !== top?.item.id)
  const fresh = podcasts ? home.new.filter((x) => x.id !== top?.item.id) : []
  const nothing = !home.shows.length && !home.books.length && !home.continue.length && !home.next.length
  return (
    <>
      {top && <Hero item={top.item} says={top.says} />}
      {nothing && (
        <div className="lwelcome">
          <span className="lwelcome__icon">
            <IconPodcast size={44} />
          </span>
          <div>
            <h2>Nothing here yet</h2>
            <p>Follow a podcast and its new episodes show up here. The audiobooks below are free, read by volunteers from books out of copyright.</p>
          </div>
        </div>
      )}
      {others.length > 0 && (
        <Row title="Also begun" squares>
          {others.map((x) => (
            <BegunTile key={x.id} item={x} />
          ))}
        </Row>
      )}
      {(lined.length > 0 || fresh.length > 0) && (
        <div className={'lsplit' + (lined.length && fresh.length ? ' lsplit--two' : '')}>
          {fresh.length > 0 && <Fresh items={fresh} />}
          {lined.length > 0 && <UpNext items={lined} />}
        </div>
      )}
      {podcasts && home.shows.length > 0 && (
        <Section title="Your podcasts" count={home.shows.length}>
          <div className="lgrid">
            {home.shows.map((s) => (
              <ShowTile key={s.id} show={s} />
            ))}
          </div>
        </Section>
      )}
      {books && home.books.length > 0 && <Books books={home.books} />}
      <Later height="340px">
        <Charts podcasts={podcasts} books={books} mine={home.shows} />
      </Later>
    </>
  )
}

function Section({ title, count, children }: { title: string; count?: number; children: ReactNode }) {
  return (
    <section className="lsection">
      <h2 className="lsection__title">
        {title}
        {count != null && <span>{count}</span>}
      </h2>
      {children}
    </section>
  )
}

/** The one to go on with, large, in the light of its cover. */
function Hero({ item, says }: { item: ListenItem; says: string }) {
  const at = usePlaceOn(item.id)
  const tint = useTintOf(listen.artUrl(item.image, 160))
  const share = shareOf(item, at ?? undefined)
  return (
    <section className="lhero" style={tint ? ({ '--one': tint.one, '--two': tint.two } as React.CSSProperties) : undefined}>
      <div className="lhero__light" aria-hidden="true" />
      <Link to={itemPath(item.id)} className="lhero__cover" tabIndex={-1} aria-hidden="true" draggable={false}>
        <ListenCover image={item.image} title={byOf(item) || item.title} hint={260} />
      </Link>
      <div className="lhero__words">
        <span className="lhero__says">{says}</span>
        <h2 className="lhero__title">
          <Link to={itemPath(item.id)}>{item.title}</Link>
        </h2>
        <p className="lhero__facts">
          {item.showId ? <Link to={showPath(item.showId)}>{item.showTitle}</Link> : byOf(item)}
          {[numberOf(item), dayOf(item.publishedAt)].filter(Boolean).map((t) => (
            <span key={t}>{t}</span>
          ))}
        </p>
        <div className="lhero__do">
          <PlayRing item={item} size={64} className="lring--lit" />
          <div className="lhero__at">
            <b>{howLong(item, at ?? undefined)}</b>
            {share > 0 && (
              <span className="lhero__bar">
                <i style={{ width: `${share * 100}%` }} />
              </span>
            )}
          </div>
        </div>
      </div>
    </section>
  )
}

function Fresh({ items }: { items: ListenItem[] }) {
  const [all, setAll] = useState(false)
  return (
    <Section title="New episodes" count={items.length}>
      <div className="lrows">
        {(all ? items : items.slice(0, NEW_SHOWN)).map((x) => (
          <ItemRow key={x.id} item={x} />
        ))}
      </div>
      {items.length > NEW_SHOWN && (
        <button type="button" className="lmore" onClick={() => setAll(!all)}>
          {all ? 'Show fewer' : `Show all ${items.length}`}
        </button>
      )}
    </Section>
  )
}

/** What plays after this, in the order it is put in by hand. */
function UpNext({ items }: { items: ListenItem[] }) {
  const [all, setAll] = useState(false)
  const shown = all ? items : items.slice(0, NEXT_SHOWN)
  const order = useReorder(shown.length, (from, to) => void moveNext(from, to), '.lep')
  return (
    <Section title="Up next" count={items.length}>
      <div className="lrows lrows--one" ref={order.listRef}>
        {shown.map((x, i) => (
          <ItemRow key={x.id} item={x} handle={order.handle(i)} carried={order.rowClass(i)} />
        ))}
      </div>
      {items.length > NEXT_SHOWN && (
        <button type="button" className="lmore" onClick={() => setAll(!all)}>
          {all ? 'Show fewer' : `Show all ${items.length}`}
        </button>
      )}
    </Section>
  )
}

function Books({ books }: { books: ListenItem[] }) {
  const { shown, rest } = useGrowing(books, books.length, 60)
  return (
    <Section title="Your audiobooks" count={books.length}>
      <div className="lgrid">
        {books.slice(0, shown).map((b) => (
          <BookTile key={b.id} book={b} />
        ))}
        {rest}
      </div>
    </Section>
  )
}

/** What is heard most out there. Its failing says so in its own place: the rest of the page is the server's own. */
function Charts({ podcasts, books, mine }: { podcasts: boolean; books: boolean; mine: ListenShow[] }) {
  const { data, error, loading, reload } = useAsync('listen-charts', () => listen.find(), [], CHARTS_FRESH_MS)
  if (loading && !data)
    return (
      <Section title="Find something new">
        <TileSkeleton count={8} />
      </Section>
    )
  if (!data) return <LoadError error={error} title="What is popular couldn't be loaded" onRetry={() => reload()} />
  return (
    <>
      {podcasts && data.shows.length > 0 && (
        <Row title="Popular podcasts" squares>
          {data.shows.map((f) => (
            <FoundShowTile key={f.feed} found={f} mine={mine.some((s) => s.id === f.showId)} />
          ))}
        </Row>
      )}
      {podcasts && data.showsError && <NoAnswer title="Popular podcasts" why={data.showsError} onRetry={() => reload()} />}
      {books && data.books.length > 0 && (
        <Row title="Free audiobooks" squares>
          {data.books.map((f) => (
            <FoundBookTile key={f.ref} found={f} />
          ))}
        </Row>
      )}
      {books && data.booksError && <NoAnswer title="Free audiobooks" why={data.booksError} onRetry={() => reload()} />}
    </>
  )
}

function NoAnswer({ title, why, onRetry }: { title: string; why: string; onRetry: () => void }) {
  return (
    <Section title={title}>
      <p className="lquiet">
        <Said text={why} />{' '}
        <button type="button" className="link-brand" onClick={onRetry}>
          Try again
        </button>
      </p>
    </Section>
  )
}

/** What was typed: what is here already, then what there is out there. */
function Found({ typed, home, onAddress }: { typed: string; home: ListenHome | null; onAddress: (url: string) => void }) {
  const address = isAddress(typed)
  const { data, error, loading, reload } = useAsync(address ? null : 'listen-find-' + typed.toLowerCase(), () => listen.find(typed), [], CHARTS_FRESH_MS)
  const shows = useMemo(() => (home?.shows ?? []).filter((s) => named(typed, s.title, s.author)), [home, typed])
  const books = useMemo(() => (home?.books ?? []).filter((b) => named(typed, b.title, b.author, b.reader, b.series)), [home, typed])
  const here = new Set([...shows.map((s) => s.id), ...books.map((b) => b.id)])
  if (address)
    return (
      <Empty
        icon={<IconPodcast size={48} />}
        title="That's an address"
        small
        action={
          <button type="button" className="btn btn--brand" onClick={() => onAddress(typed)}>
            Add this podcast
          </button>
        }
      >
        Roxy can read the podcast at it.
      </Empty>
    )
  const outShows = (data?.shows ?? []).filter((f) => !f.showId || !here.has(f.showId))
  const outBooks = (data?.books ?? []).filter((f) => !f.bookId || !here.has(f.bookId))
  return (
    <>
      {shows.length + books.length > 0 && (
        <Section title="Yours">
          <div className="lgrid">
            {shows.map((s) => (
              <ShowTile key={s.id} show={s} />
            ))}
            {books.map((b) => (
              <BookTile key={b.id} book={b} />
            ))}
          </div>
        </Section>
      )}
      {loading && !data ? (
        <Section title="Podcasts">
          <TileSkeleton count={8} />
        </Section>
      ) : !data ? (
        <LoadError error={error} title="The search didn't work" onRetry={() => reload()} />
      ) : (
        <>
          {outShows.length > 0 && (
            <Section title="Podcasts">
              <div className="lgrid">
                {outShows.map((f) => (
                  <FoundShowTile key={f.feed} found={f} />
                ))}
              </div>
            </Section>
          )}
          {data.showsError && <NoAnswer title="Podcasts" why={data.showsError} onRetry={() => reload()} />}
          {outBooks.length > 0 && (
            <Section title="Free audiobooks">
              <div className="lgrid">
                {outBooks.map((f) => (
                  <FoundBookTile key={f.ref} found={f} />
                ))}
              </div>
            </Section>
          )}
          {data.booksError && <NoAnswer title="Free audiobooks" why={data.booksError} onRetry={() => reload()} />}
          {!outShows.length && !outBooks.length && !here.size && !data.showsError && !data.booksError && (
            <Empty icon={<IconSearch size={48} />} title={`Nothing called "${typed}"`} small>
              A podcast that isn't listed anywhere can be added by its address.
            </Empty>
          )}
        </>
      )}
    </>
  )
}
