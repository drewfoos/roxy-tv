import { Link } from 'react-router'
import { api } from '../api/client'
import { runtimeLabel } from '../api/items'
import type { Item } from '../api/types'
import { Art, Row } from './Cards'
import { IconPlay } from './Icons'

const KIND: Record<string, string> = {
  trailer: 'Trailer',
  featurette: 'Featurette',
  behindthescenes: 'Behind the scenes',
  deleted: 'Deleted scene',
  interview: 'Interview',
  scene: 'Scene',
  short: 'Short',
  clip: 'Clip',
  theme: 'Theme video',
}

/** A film's or show's extras (trailers, featurettes, deleted scenes...), each opening the player. Nothing when it has none. */
export function ExtrasRow({ items }: { items: Item[] }) {
  if (items.length === 0) return null
  return (
    <Row title={items.some((x) => x.extraType === 'trailer') ? 'Trailers and more' : 'Extras'} thumbs>
      {items.map((x) => (
        <div key={x.id} className="card">
          <Link to={`/watch/${x.id}`} className="card__art card__art--thumb">
            <Art pick={(w) => api.imageUrl(x, 'thumb', w)} hint={420} title={x.title} />
            <div className="play-ring">
              <IconPlay size={28} />
            </div>
            {runtimeLabel(x) && <span className="badge badge--br">{runtimeLabel(x)}</span>}
          </Link>
          {KIND[x.extraType ?? ''] && <div className="extra__kind">{KIND[x.extraType ?? '']}</div>}
          <div className="card__name">{x.title}</div>
        </div>
      ))}
    </Row>
  )
}
