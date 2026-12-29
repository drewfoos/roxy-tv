import { Link, useNavigate, useParams } from 'react-router'
import { audioBadge, isPlayable, primarySource, runtimeLabel } from '../api/items'
import type { Item } from '../api/types'
import { useReloadOnFocus } from '../hooks/useAsync'
import { useTitlePage } from '../hooks/useTitlePage'
import { Row, SaveButton, TitleCard, isWatched } from '../components/Cards'
import { IconPlay } from '../components/Icons'
import { MoreDetails, TitleBanner, TitleInfo, TitleSkeleton, WatchedButton } from '../components/TitlePage'
import { LoadError } from '../components/Connection'
import { TopBar } from '../components/TopBar'
import { Footer } from '../components/Footer'
import { CastRow } from '../components/CastRow'
import { ExtrasRow } from '../components/Extras'
import { MoreLikeThis } from '../components/MoreLikeThis'
import { classHeight, resolutionLabel } from '../player/quality'

/** Play's words, as the apps say them: a film begun goes on, one watched is watched again. */
function playWords(film: Item): string {
  if (!isPlayable(film)) return film.availability === 'unaired' ? 'Not out yet' : 'Not available'
  if ((film.userData?.positionMs ?? 0) > 0) return 'Resume'
  return isWatched(film) ? 'Watch again' : 'Play'
}

/** "1080p", of the film's file; null until it is known. */
function pictureLabel(film: Item): string | null {
  const v = primarySource(film)?.streams?.find((s) => s.type === 'video')
  return resolutionLabel(classHeight(v?.width ?? undefined, v?.height ?? undefined)) || null
}

/** A film: the title page's frame, then its extras, its cast, everything about it, and what is like it. */
export function Movie() {
  const { id = '' } = useParams()
  const nav = useNavigate()
  const { page, error, loading, reload, similar, similarFailed, retrySimilar, details } = useTitlePage(id)

  useReloadOnFocus(reload)

  if (loading && !page) return <TitleSkeleton />
  if (!page) return <div className="page"><TopBar /><LoadError error={error ?? 'Not found'} onRetry={() => reload()} /></div>

  const movie = page.item
  const playable = isPlayable(movie)
  const partOf = page.partOf ?? []
  const related = (page.related ?? []).map((r) => r.item).filter((x): x is Item => !!x)
  const badge = audioBadge(movie)
  const extra = [runtimeLabel(movie), pictureLabel(movie)]

  return (
    <div className="page page--phone page--title">
      <TopBar phone="title" />
      <TitleBanner
        item={movie}
        badge={badge}
        extra={extra}
        playing={movie}
        actions={
          <>
            <button className="btn btn--brand" disabled={!playable} onClick={() => nav(`/watch/${movie.id}`)}>
              <IconPlay size={24} /> {playWords(movie)}
            </button>
            <SaveButton item={movie} onChanged={() => reload(true)} />
            {playable && <WatchedButton item={movie} onChanged={() => reload(true)} />}
          </>
        }
      />
      <TitleInfo item={movie} badge={badge} extra={extra} details={details}>
        {partOf.length > 0 && (
          <div className="partof">
            Part of{' '}
            {partOf.map((p, i) => (
              <span key={p.id}>
                {i > 0 && ', '}
                <Link className="link link--plain" to={`/series/${p.id}`}>
                  {p.title}
                </Link>
              </span>
            ))}
          </div>
        )}
      </TitleInfo>
      <ExtrasRow items={page.extras ?? []} />
      {related.length > 0 && (
        <Row title="Related">
          {related.map((it) => (
            <TitleCard key={it.id} item={it} />
          ))}
        </Row>
      )}
      <CastRow key={movie.id} details={details ?? null} />
      <MoreDetails item={movie} details={details ?? null} />
      <MoreLikeThis items={similar} failed={similarFailed} onRetry={retrySimilar} />
      <Footer />
    </div>
  )
}
