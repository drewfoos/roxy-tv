import { useState, type ReactNode } from 'react'
import { Link } from 'react-router'
import { api } from '../api/client'
import { useDrawnWidth } from '../hooks/useDrawnWidth'
import { ageLabel, languageName, primarySource, progressFraction, starScore, timeLeftLabel, yearOf } from '../api/items'
import { saveOrSay } from '../app/saving'
import { shownCast } from '../pages/castChoice'
import type { Item, ItemDetails } from '../api/types'
import { isWatched } from './Cards'
import { IconCheck, IconCheckCircle } from './Icons'
import { PhoneTitleHeader } from './PhoneChrome'
import { TopBar } from './TopBar'

/** What only one kind of title says beside its year: a film's length and picture, a series' seasons. */
type Extra = string | null | (string | null)[]

/**
 * The frame every title page shares (films, series, Discover's titles), after Netflix's
 * title pages of 2026 and the app's film page: a rounded card with the art whole at its
 * right, fading into a blur of itself, the logo and the buttons at its lower left; the
 * same blur tints the page behind. Under it a card of glass with the name, the facts and
 * the story, and who is in it. On a phone the art is as wide as the screen and fades into
 * the page, and the logo, the facts and the buttons stand centred under it.
 */
export function TitleBanner({ item, badge, extra, actions, playing }: { item: Item; badge: string | null; extra?: Extra; actions?: ReactNode; playing?: Item | null }) {
  // The art is whole at its own shape: asked for at the width a 16:9 picture as tall as the
  // card has. The logo is drawn inside its box.
  const [hero, w] = useDrawnWidth<HTMLDivElement>(1300, { aspect: 16 / 9 })
  const [logoBox, logoW] = useDrawnWidth<HTMLHeadingElement>(420)
  const url = w == null ? null : (api.imageUrl(item, 'backdrop', w) ?? api.imageUrl(item, 'poster', w))
  // A blur of 80 pixels hides everything but the colours: the smallest picture there is.
  const blur = api.imageUrl(item, 'backdrop', 320) ?? api.imageUrl(item, 'poster', 320)
  const [noLogo, setNoLogo] = useState<string | null>(null) // (the one that did not load: its name stands there)
  const hasLogo = api.imageUrl(item, 'logo') != null && noLogo !== item.id
  const logo = logoW == null ? null : api.imageUrl(item, 'logo', logoW)
  return (
    <>
      {blur && (
        <div className="title__wash" aria-hidden="true">
          <img src={blur} alt="" />
        </div>
      )}
      <PhoneTitleHeader title={item.title} />
      <div className="title__banner">
        <div className="title__hero">
          {blur && (
            <div className="title__back" aria-hidden="true">
              <img src={blur} alt="" />
            </div>
          )}
          <div className="title__art" ref={hero}>
            {url && <img src={url} alt="" />}
          </div>
          <div className="title__over">
            <h1 className={'title__head' + (hasLogo ? '' : ' title__name')} ref={logoBox}>
              {hasLogo ? logo && <img className="title__logo" src={logo} alt={item.title} onError={() => setNoLogo(item.id)} /> : item.title}
            </h1>
            <div className="phone-only">
              <TitleFacts item={item} badge={badge} extra={extra} />
            </div>
            {actions && <div className="title__actions">{actions}</div>}
            {playing && <Left item={playing} />}
          </div>
        </div>
      </div>
    </>
  )
}

/** How far what Play plays has got, in the space kept for it under the buttons (what is read later moves nothing). */
function Left({ item }: { item: Item }) {
  const left = timeLeftLabel(item)
  const f = progressFraction(item)
  if (!left || f == null) return null
  return (
    <div className="title__left">
      <span className="title__bar">
        <i style={{ width: `${f * 100}%` }} />
      </span>
      {left}
    </div>
  )
}

/** "2016 · 2h 10m · PG-13 · Dub | Sub · 1080p · ★ 4.2", then the genres, each a way to its titles. */
export function TitleFacts({ item, badge, extra }: { item: Item; badge: string | null; extra?: Extra }) {
  const genres = (item.genres ?? []).slice(0, 4)
  const year = yearOf(item)
  return (
    <div className="title__facts">
      {year != null && <span>{year}</span>}
      {[extra].flat().map((x) => x && <span key={x}>{x}</span>)}
      {item.officialRating && <span className="age">{ageLabel(item.officialRating)}</span>}
      {badge && <span>{badge}</span>}
      {item.communityRating != null && <span>★ {starScore(item.communityRating)}</span>}
      {genres.length > 0 && (
        <span className="title__genres">
          {genres.map((g, i) => (
            <span key={g}>
              {i > 0 && ', '}
              <Link to={'/browse?c=' + encodeURIComponent('genre:' + g)}>{g}</Link>
            </span>
          ))}
        </span>
      )}
    </div>
  )
}

const known = (list: (string | null | undefined)[] | undefined) => Array.from(new Set((list ?? []).filter((l): l is string => !!l && l !== 'und')))
const track = (item: Item, type: string) => (primarySource(item)?.streams ?? []).filter((s) => s.type === type)

/**
 * The card under the art: the name, the facts and the story at its left, who made it at
 * its right. `details`: the cast and crew (null while they are read: lines in their
 * place); not given, the title's own facts stand there.
 */
export function TitleInfo({ item, badge, extra, details, children }: { item: Item; badge: string | null; extra?: Extra; details?: ItemDetails | null; children?: ReactNode }) {
  const [expanded, setExpanded] = useState(false)
  const long = (item.overview ?? '').length > 320
  const credits: [string, string][] = []
  if (details) {
    const cast = shownCast(details).members.slice(0, 5)
    if (cast.length) credits.push(['Starring', cast.map((c) => c.name).join(', ')])
    if (details.directors?.length) credits.push([details.directors.length > 1 ? 'Directors' : 'Director', details.directors.slice(0, 3).join(', ')])
    if (details.writers?.length) credits.push([details.writers.length > 1 ? 'Writers' : 'Writer', details.writers.slice(0, 3).join(', ')])
  }
  if (item.studio) credits.push(['Studio', item.studio])
  if (details === undefined && item.status) credits.push(['Status', item.status])
  const waiting = details === null
  return (
    <section className={'title__info' + (credits.length || waiting ? '' : ' title__info--one')}>
      <div className="title__top desk-only">
        <h2 className="title__cardname">{item.title}</h2>
        <TitleFacts item={item} badge={badge} extra={extra} />
      </div>
      <div className="title__story">
        {item.overview && <p className={'title__synopsis' + (expanded || !long ? '' : ' title__synopsis--clamped')}>{item.overview}</p>}
        {long && (
          <button className="title__morebtn" aria-expanded={expanded} onClick={() => setExpanded((e) => !e)}>
            {expanded ? 'Less' : 'More'}
          </button>
        )}
        {children}
      </div>
      {(credits.length > 0 || waiting) && (
        <div className="title__credits">
          {waiting && <div className="bone bone--line" data-pending="credits" style={{ width: '85%' }} />}
          {credits.map(([k, v]) => (
            <div key={k}>
              <span>{k}:</span> {v}
            </div>
          ))}
        </div>
      )}
    </section>
  )
}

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
  const label = watched ? 'Mark as unwatched' : 'Mark as watched'
  return (
    <button className={'title__round' + (watched ? ' title__round--on' : '')} onClick={press} aria-label={label} aria-pressed={watched} aria-busy={saving || undefined} title={label}>
      {saving ? <span className="spinner spinner--small spinner--inherit" /> : watched ? <IconCheckCircle size={24} /> : <IconCheck size={24} />}
    </button>
  )
}

const LINK_NAMES: Record<string, string> = { tmdb: 'TMDB', imdb: 'IMDb', tvdb: 'TheTVDB', anilist: 'AniList', mal: 'MyAnimeList' }

/** Everything else about it, in three cards: what it is, how it sounds and looks here, and who made it when. */
export function MoreDetails({ item, details }: { item: Item; details: ItemDetails | null }) {
  const t = details?.tmdb
  const audio = known(details?.facts?.audio?.length ? details.facts.audio : item.audioLanguages?.length ? item.audioLanguages : track(item, 'audio').map((s) => s.language))
  const subs = known(details?.facts?.subtitles?.length ? details.facts.subtitles : track(item, 'subtitle').map((s) => s.detectedLanguage || s.language))
  const names = (list: string[]) => list.map(languageName).join(', ')
  const card = (rows: [string, ReactNode][]) => rows.filter(([, v]) => !!v)
  const cards = [
    card([
      ['Genres', (item.genres ?? []).join(', ')],
      [item.type === 'movie' ? 'This film is about' : 'This show is about', (t?.keywords ?? []).slice(0, 12).join(', ')],
      ['Original title', t?.originalTitle && t.originalTitle !== item.title ? t.originalTitle : ''],
    ]),
    card([
      ['Audio', names(audio)],
      ['Subtitles', names(subs)],
      ['Picture', (details?.facts?.video ?? []).slice(0, 3).join(', ')],
    ]),
    card([
      ['Studio', item.studio || (t?.companies ?? []).slice(0, 3).join(', ')],
      ['Network', (t?.networks ?? []).slice(0, 4).join(', ')],
      [item.type === 'movie' ? 'Released' : 'First aired', t?.firstAired || item.premiered || ''],
      ['Status', item.status || t?.status || ''],
      ['Country', (t?.countries ?? []).join(', ')],
      ['Language', (t?.languages ?? []).join(', ')],
      [
        'Elsewhere',
        Object.keys(details?.links ?? {}).length > 0 &&
          Object.entries(details!.links!).map(([k, url], i) => (
            <span key={k}>
              {i > 0 && ', '}
              <a href={url} target="_blank" rel="noreferrer noopener">
                {LINK_NAMES[k] ?? k}
              </a>
            </span>
          )),
      ],
    ]),
  ].filter((c) => c.length > 0)
  if (cards.length === 0) return null
  return (
    <section className="row tdetails">
      <div className="row__head">
        <h2 className="row__title">More details</h2>
      </div>
      <div className="tdetails__cards">
        {cards.map((rows) => (
          <dl key={rows[0][0]}>
            {rows.map(([k, v]) => (
              <div key={k}>
                <dt>{k}</dt>
                <dd>{v}</dd>
              </div>
            ))}
          </dl>
        ))}
      </div>
    </section>
  )
}

/** A title's page before it is read: its card, its words and its buttons in their places. */
export function TitleSkeleton() {
  return (
    <div className="page page--phone page--title">
      <TopBar phone="title" />
      <PhoneTitleHeader title="" />
      <div className="title__banner">
        <div className="title__hero bone" />
      </div>
      <section className="title__info title__info--one">
        {['40%', '85%', '80%', '60%'].map((w) => (
          <div key={w} className="bone bone--line" style={{ width: w, marginTop: 12 }} />
        ))}
      </section>
    </div>
  )
}
