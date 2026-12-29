import { useCallback, useEffect, useState } from 'react'
import { Link, useNavigate } from 'react-router'
import { api } from '../api/client'
import { useDrawnWidth } from '../hooks/useDrawnWidth'
import { ageLabel, audioBadge, isEpisode, isMovie, playLabel, starScore } from '../api/items'
import type { Item } from '../api/types'
import { IconChevronLeft, IconChevronRight, IconPlay } from './Icons'
import { SaveButton, itemPath } from './Cards'

/**
 * The hero button's words (Crunchyroll's pair): "Continue watching E5" or "Start watching
 * E1"; the season is named only past the first ("S2 E1"). The title pages' "Resume S1 E5"
 * / "Start watching S1 E11" made the button a different width from slide to slide; with
 * these it is about as wide as the row of pills under it, as theirs is (the stylesheet
 * keeps it from being any narrower: .hero__actions .btn--brand).
 */
export function heroPlayLabel(next: Parameters<typeof playLabel>[0]): string {
  return playLabel(next).replace(/^Resume\b/, 'Continue watching').replace(/ S1 (E\d+)$/, ' $1')
}

/** One slide: the series or movie to show, and what Play starts. */
export interface HeroPick {
  title: Item
  play: Item
}

const DWELL_MS = 10000

/**
 * Home's carousel (the rules are beside `.hero` in app.css). Under 800 px it is
 * Crunchyroll's: as wide as the page, 1:1.15, the art a tall poster and the words centred.
 * From 800 px it is a rounded card between the page's gutters, in line with the rows. The
 * art is whole and at its own shape at the card's right, as tall as the card, and fades
 * into a blur of itself under the words: as wide as the page, the many backdrops that are
 * 1920 px or less were stretched up to 2.7 times on a wide monitor. The same blur tints
 * the page behind the card. The logo and the words hang from the card's bottom edge on a
 * 12-column grid; the synopsis shows from 1024 px. The page pills (the current one twice
 * as wide, filling with the brand colour as its ten seconds run) sit under the poster, or
 * in the card under the Play button; arrows in the gutters from 800 px. The timer keeps running under
 * the pointer.
 */
export function Hero({ heroes }: { heroes: HeroPick[] }) {
  const [index, setIndex] = useState(0)
  const [round, setRound] = useState(0)
  const nav = useNavigate()
  const count = heroes.length
  // Every slide is drawn in the same boxes: the first that has a picture (a logo) is
  // measured for all. The art fills its box (cover): wide art by 16:9, the tall art the
  // phone layout shows by 2:3; the logo is drawn inside its box.
  const [bg, wide] = useDrawnWidth<HTMLDivElement>(1800, { aspect: 16 / 9 })
  const [bgTall, tallW] = useDrawnWidth<HTMLDivElement>(800, { aspect: 2 / 3 })
  const [logoBox, logoW] = useDrawnWidth<HTMLAnchorElement>(360)
  const bgBox = useCallback((el: HTMLDivElement | null) => {
    bg(el)
    bgTall(el)
  }, [bg, bgTall])
  const firstArt = heroes.findIndex((h) => heroArt(h, 1) != null)
  const firstLogo = heroes.findIndex((h) => api.imageUrl(h.title, 'logo') != null)

  useEffect(() => {
    if (count < 2) return
    const t = setTimeout(() => setIndex((i) => (i + 1) % count), DWELL_MS)
    return () => clearTimeout(t)
  }, [count, index, round])

  useEffect(() => {
    if (index >= count) setIndex(0)
  }, [count, index])

  if (!count)
    return (
      <div className="hero">
        <div className="hero__cards bone" />
        <div className="hero__pills" />
      </div>
    )

  const pick = (i: number) => {
    setIndex(((i % count) + count) % count)
    setRound((r) => r + 1)
  }

  return (
    <section className="hero">
      {heroes.map((h, i) => (
        <Blur key={h.title.id} className={'hero__glow' + (i === index ? ' hero__glow--on' : '')} hero={h} />
      ))}
      <div className="hero__cards">
        {heroes.map((h, i) => {
          const t = h.title
          const hasArt = heroArt(h, 1) != null
          const art = wide == null ? null : heroArt(h, wide)
          // Under 800 px the art is a tall poster: textless key art, else the poster, else the still.
          const tall = tallW == null ? null : (api.imageUrl(t, 'hero', tallW) ?? api.imageUrl(t, 'poster', tallW) ?? api.imageUrl(h.play, 'thumb', tallW))
          const rating = starScore(t.communityRating)
          const hasLogo = api.imageUrl(t, 'logo') != null
          const logo = logoW == null ? null : api.imageUrl(t, 'logo', logoW)
          const genres = (t.genres ?? []).slice(0, 4).join(', ')
          const badge = audioBadge(h.play) ?? audioBadge(t)
          const label = heroPlayLabel(h.play)
          const playTo = isEpisode(h.play) || isMovie(h.play) ? `/watch/${h.play.id}` : itemPath(h.play)
          return (
            <div key={t.id} className={'hero__slide' + (i === index ? ' hero__slide--on' : '')} aria-hidden={i !== index} inert={i !== index}>
              <Blur className="hero__back" hero={h} />
              {hasArt && (
                <div
                  className="hero__bg"
                  ref={i === firstArt ? bgBox : undefined}
                >
                  {art && (
                    <picture>
                      {tall && <source media="(max-width: 799px)" srcSet={tall} />}
                      <img className="hero__art" src={art} alt="" />
                    </picture>
                  )}
                </div>
              )}
              {/* The whole card goes to the title, under its buttons (its name is the link that is read out). */}
              <Link className="hero__all" to={itemPath(t)} tabIndex={-1} aria-hidden="true" draggable={false} />
              <div className="hero__grid">
                <div className="hero__head">
                  <Link to={itemPath(t)} ref={i === firstLogo ? logoBox : undefined}>
                    {hasLogo ? logo && <img className="hero__logo" src={logo} alt={t.title} /> : <h1 className="hero__title">{t.title}</h1>}
                  </Link>
                </div>
                <div className="hero__body">
                  <div className="hero__meta">
                    {rating && <span className="hero__rating phone-only">★ {rating}</span>}
                    {t.officialRating && <span className="age">{ageLabel(t.officialRating)}</span>}
                    {badge && <span>• {badge}</span>}
                    {genres && <span>• {genres}</span>}
                  </div>
                  {t.overview && <p className="hero__synopsis">{t.overview}</p>}
                  <div className="hero__actions">
                    <button className="btn btn--brand" onClick={() => nav(playTo)}>
                      <IconPlay size={24} /> {label}
                    </button>
                    <SaveButton item={t} />
                  </div>
                </div>
              </div>
            </div>
          )
        })}
      </div>
      {count > 1 && (
        <>
          <button className="hero__arrow hero__arrow--left" onClick={() => pick(index - 1)} aria-label="Previous">
            <IconChevronLeft size={46} />
          </button>
          <button className="hero__arrow hero__arrow--right" onClick={() => pick(index + 1)} aria-label="Next">
            <IconChevronRight size={46} />
          </button>
        </>
      )}
      {/* Always there, so one slide and six leave the first row at the same place. */}
      <div className="hero__pills" style={{ ['--dwell' as string]: `${DWELL_MS}ms` }}>
        {count > 1 &&
          heroes.map((h, i) => (
            <button key={h.title.id + ':' + round} className={'hero__pill' + (i === index ? ' hero__pill--on' : i < index ? ' hero__pill--done' : '')} onClick={() => pick(i)} aria-label={`Slide ${i + 1}`}>
              <i />
            </button>
          ))}
      </div>
    </section>
  )
}

/**
 * A slide's art as a blur (the stylesheet's), so the smallest copy does. Lazy: under 800 px
 * it is not shown, and a lazy picture that is not shown is never fetched.
 */
function Blur({ hero, className }: { hero: HeroPick; className: string }) {
  const src = heroArt(hero, 160)
  return (
    <div className={className} aria-hidden>
      {src && <img src={src} alt="" loading="lazy" />}
    </div>
  )
}

/** A slide's wide art at `w` device pixels: the backdrop, the key art, the episode's still, the poster. */
function heroArt(h: HeroPick, w: number): string | null {
  // Wide art first: the phone's "hero" is tall key art and crops badly at desktop width.
  return api.imageUrl(h.title, 'backdrop', w) ?? api.imageUrl(h.title, 'hero', w) ?? api.imageUrl(h.play, 'thumb', w) ?? api.imageUrl(h.title, 'poster', w)
}
