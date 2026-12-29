import type { DiscoverItem } from '../api/types'
import { Row } from './Cards'
import { DiscoverCard } from './DiscoverBits'

/** The titles like this one, as a row (a grid on the phone). `items` null: still being read. */
export function MoreLikeThis({ items, failed, onRetry }: { items: DiscoverItem[] | null; failed: boolean; onRetry: () => void }) {
  if (failed)
    return (
      <section className="row">
        <div className="row__head">
          <h2 className="row__title">More like this</h2>
        </div>
        <div className="notice notice--error notice--action title__notice" role="alert">
          <span>Couldn't load the titles like this one.</span>
          <button className="btn btn--grey" onClick={onRetry}>
            Try again
          </button>
        </div>
      </section>
    )
  if (items?.length === 0) return null
  return (
    <div className="alike">
      <Row title="More like this">
        {items
          ? items.map((c) => <DiscoverCard key={`${c.type}:${c.tmdbId}`} item={c} />)
          : Array.from({ length: 8 }).map((_, i) => <div key={i} className="bone" style={{ aspectRatio: '2 / 3', borderRadius: 12 }} />)}
      </Row>
    </div>
  )
}
