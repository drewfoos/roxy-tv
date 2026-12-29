import { useState, type ReactNode } from 'react'
import { Link } from 'react-router'
import { api } from '../api/client'
import { useDrawnWidth } from '../hooks/useDrawnWidth'
import { ageLabel, languageName, primarySource, progressFraction, runtimeLabel, starScore, timeLeftLabel, yearOf } from '../api/items'
import { saveOrSay } from '../app/saving'
import { shownCast } from '../pages/castChoice'
import type { Item, ItemDetails } from '../api/types'
import { formatAirDate, isWatched } from './Cards'
import { IconCheck, IconCheckCircle } from './Icons'
import { PhoneTitleHeader } from './PhoneChrome'
import { TopBar } from './TopBar'

/** What only one kind of title says beside its year: a film's length and picture, a series' seasons. */
type Extra = string | null | (string | null)[]

type Kind = 'film' | 'series'

/**
 * The top of every title page (films, series, Discover's titles), as the app's film page
 * has it: the art whole at the right, fading into the page at its left and its foot, and
 * over it the logo, the facts, the story, who is in it and the buttons, each said once. On
 * a phone the art is as wide as the screen and the rest stands under it, Play first.
 *
 * The two kinds differ in what the page is for. A film is one thing to play: its art fills
 * the window. A series is for its next episode: a low banner that names it, so that the
 * episodes are on screen without scrolling.
 * `details`: the cast and crew (null while they are read: lines in their place).
 */
export function TitleBanner({ kind, item, badge, extra, details, lines = [], actions, playing }: { kind: Kind; item: Item; badge: string | null; extra?: Extra; details?: ItemDetails | null; lines?: [string, ReactNode][]; actions?: ReactNode; playing?: Item | null }) {
  const [expanded, setExpanded] = useState(false)
  const [art, w] = useDrawnWidth<HTMLDivElement>(1300, { aspect: 16 / 9 })
  const [logoBox, logoW] = useDrawnWidth<HTMLHeadingElement>(420)
  const url = w == null ? null : (api.imageUrl(item, 'backdrop', w) ?? api.imageUrl(item, 'poster', w))
  const [noLogo, setNoLogo] = useState<string | null>(null) // (the one that did not load: its name stands there)
  const hasLogo = api.imageUrl(item, 'logo') != null && noLogo !== item.id
  const logo = logoW == null ? null : api.imageUrl(item, 'logo', logoW)
  const long = (item.overview ?? '').length > 180
  const credits: [string, ReactNode][] = [...creditsOf(details), ...lines]
  return (
    <div className={`title__banner title__banner--${kind}`}>
      <PhoneTitleHeader title={item.title} />
      <div className="title__art" ref={art}>
        {url && <img src={url} alt="" />}
      </div>
      <div className="title__over">
        <h1 className={'title__head' + (hasLogo ? '' : ' title__name')} ref={logoBox}>
          {hasLogo ? logo && <img className="title__logo" src={logo} alt={item.title} onError={() => setNoLogo(item.id)} /> : item.title}
        </h1>
        <TitleFacts item={item} badge={badge} extra={extra} />
        {item.overview && (
          <div className="title__story">
            <p className={'title__synopsis' + (expanded || !long ? '' : ' title__synopsis--clamped')}>{item.overview}</p>
            {long && (
              // (A wide window has the whole story further down, under "About".)
              <button className="title__morebtn phone-only" aria-expanded={expanded} onClick={() => setExpanded((e) => !e)}>
                {expanded ? 'Less' : 'More'}
              </button>
            )}
          </div>
        )}
        {(credits.length > 0 || details === null) && (
          <div className="title__credits">
            {details === null && [260, 150].map((width) => <div key={width} className="bone bone--line" data-pending="credits" style={{ width }} />)}
            {credits.map(([k, v]) => (
              <div key={k}>
                <span>{k}:</span> {v}
              </div>
            ))}
          </div>
        )}
        {playing && <Playing item={playing} />}
        {actions && <div className="title__actions">{actions}</div>}
      </div>
    </div>
  )
}

/** Who is in it and who made it, for the two lines over the art. */
function creditsOf(details: ItemDetails | null | undefined): [string, string][] {
  const out: [string, string][] = []
  const cast = shownCast(details).members.slice(0, 4)
  if (cast.length) out.push(['Starring', cast.map((c) => c.name).join(', ')])
  if (details?.directors?.length) out.push([details.directors.length > 1 ? 'Directors' : 'Director', details.directors.slice(0, 3).join(', ')])
  return out
}

/** What Play plays, over the buttons: an episode by its name, and how far it has got. */
function Playing({ item }: { item: Item }) {
  const left = timeLeftLabel(item)
  const f = progressFraction(item)
  const begun = left != null && f != null
  const name = item.type === 'episode' ? item.title : null
  if (!begun && !name) return null
  return (
    <div className="title__left">
      {name && !begun && <span>Up next</span>}
      {name && <b>{name}</b>}
      {begun && (
        <>
          <span className="title__bar">
            <i style={{ width: `${f * 100}%` }} />
          </span>
          {left}
        </>
      )}
    </div>
  )
}

/** "2016  PG-13  2h 10m  ★ 4.2  Dub | Sub  1080p", then the genres, each a way to its titles. */
function TitleFacts({ item, badge, extra }: { item: Item; badge: string | null; extra?: Extra }) {
  const genres = (item.genres ?? []).slice(0, 4)
  const year = yearOf(item)
  return (
    <>
      <div className="title__facts">
        {year != null && <span>{year}</span>}
        {item.officialRating && <span className="age">{ageLabel(item.officialRating)}</span>}
        {[extra].flat().map((x) => x && <span key={x}>{x}</span>)}
        {item.communityRating != null && <span>★ {starScore(item.communityRating)}</span>}
        {badge && <span>{badge}</span>}
      </div>
      {genres.length > 0 && (
        <div className="title__genres">
          {genres.map((g) => (
            <Link key={g} to={'/browse?c=' + encodeURIComponent('genre:' + g)}>
              {g}
            </Link>
          ))}
        </div>
      )}
    </>
  )
}

const known = (list: (string | null | undefined)[] | undefined) => Array.from(new Set((list ?? []).filter((l): l is string => !!l && l !== 'und')))
const track = (item: Item, type: string) => (primarySource(item)?.streams ?? []).filter((s) => s.type === type)

/** Marks a film watched or not; what it shows changes once the server has taken it. */
export function WatchedButton({ item, onChanged }: { item: Item; onChanged?: () => unknown }) {
  const watched = isWatched(item)
  const [saving, setSaving] = useState(false)
  const press = async () => {
    if (saving) return
    setSaving(true)
    const ok = await saveOrSay({ what: `"${item.title}"`, done: watched ? 'marked as unwatched' : 'marked as watched' }, () => api.setPlayed(item.id, !watched))
    if (ok) await onChanged?.() // (busy until the page shows it)
    setSaving(false)
  }
  return (
    <button className="btn btn--grey title__watched" onClick={press} aria-pressed={watched} aria-busy={saving || undefined} title={watched ? 'Mark as unwatched' : 'Mark as watched'}>
      {saving ? <span className="spinner spinner--small spinner--inherit" /> : watched ? <IconCheckCircle size={22} /> : <IconCheck size={22} />} Watched
    </button>
  )
}

const LINK_NAMES: Record<string, string> = { tmdb: 'TMDB', imdb: 'IMDb', tvdb: 'TheTVDB', anilist: 'AniList', mal: 'MyAnimeList' }

/** Everything about it, at the page's end: the whole story at the left, the facts at the right. */
export function AboutTitle({ item, details }: { item: Item; details: ItemDetails | null | undefined }) {
  const t = details?.tmdb
  const audio = known(details?.facts?.audio?.length ? details.facts.audio : item.audioLanguages?.length ? item.audioLanguages : track(item, 'audio').map((s) => s.language))
  const subs = known(details?.facts?.subtitles?.length ? details.facts.subtitles : track(item, 'subtitle').map((s) => s.detectedLanguage || s.language))
  const several = (list: string[] | undefined, one: string) => ((list?.length ?? 0) > 1 ? one + 's' : one)
  const links = Object.entries(details?.links ?? {})
  const facts: [string, ReactNode][] = [
    ['Original title', t?.originalTitle && t.originalTitle !== item.title ? t.originalTitle : ''],
    [several(details?.directors, 'Director'), (details?.directors ?? []).join(', ')],
    [several(details?.writers, 'Writer'), (details?.writers ?? []).join(', ')],
    ['Genres', (item.genres ?? []).join(', ')],
    ['Themes', (t?.keywords ?? []).slice(0, 8).join(', ')],
    [item.type === 'movie' ? 'Released' : 'First aired', formatAirDate(t?.firstAired || item.premiered)],
    ['Status', item.type === 'movie' ? '' : item.status || t?.status || ''],
    ['Length', item.type === 'movie' ? runtimeLabel(item) : ''],
    ['Sound', audio.map(languageName).join(', ')],
    ['Subtitles', subs.map(languageName).join(', ')],
    ['Picture', (details?.facts?.video ?? []).slice(0, 3).join(', ')],
    ['Studio', item.studio || (t?.companies ?? []).slice(0, 3).join(', ')],
    ['Country', (t?.countries ?? []).join(', ')],
    [
      'Elsewhere',
      links.length > 0 &&
        links.map(([k, url], i) => (
          <span key={k}>
            {i > 0 && ', '}
            <a href={url} target="_blank" rel="noreferrer noopener">
              {LINK_NAMES[k] ?? k}
            </a>
          </span>
        )),
    ],
  ]
  const shown = facts.filter(([, v]) => !!v)
  if (shown.length === 0 && !item.overview) return null
  return (
    <section className="row about">
      <div className="row__head">
        <h2 className="row__title">About {item.title}</h2>
      </div>
      <div className="about__in">
        {item.overview && <p className="about__story">{item.overview}</p>}
        <dl>
          {shown.map(([k, v]) => (
            <div key={k}>
              <dt>{k}</dt>
              <dd>{v}</dd>
            </div>
          ))}
        </dl>
      </div>
    </section>
  )
}

/** A title's page before it is read: its art, its words and its buttons in their places. */
export function TitleSkeleton({ kind }: { kind: Kind }) {
  return (
    <div className="page page--phone page--title">
      <TopBar phone="title" />
      <div className={`title__banner title__banner--${kind}`}>
        <PhoneTitleHeader title="" />
        <div className="title__art">
          <div className="bone" />
        </div>
        <div className="title__over">
          <div className="bone" style={{ width: 'min(360px, 70%)', height: 90 }} />
          {['45%', '92%', '88%', '60%'].map((w) => (
            <div key={w} className="bone bone--line" style={{ width: w, marginTop: 14 }} />
          ))}
          <div className="bone" style={{ width: 140, height: 46, marginTop: 24 }} />
        </div>
      </div>
    </div>
  )
}
