// Tiles of the music's pages that are more than a cover: a mix (covers fanned out of a
// ground of their own colours), a genre, a song with its place in the ten played most, and
// the whole library as a wall of covers.
import { useState } from 'react'
import { Link } from 'react-router'
import { music, type MusicGenre, type MusicMix, type MusicTrack } from '../api/music'
import { useGrowing } from '../hooks/useGrowing'
import { SongsMenu } from './Menus'
import { Cover, PageTile, TrackTile } from './Parts'
import { player } from './player'
import { useCurrentTrackId, usePlaying } from './usePlayer'

/** A mix's cover: its pictures fanned out before a blur of the first. */
export function MixCover({ mix, className = '' }: { mix: MusicMix; className?: string }) {
  const back = music.artUrl(mix.art[0], 160)
  return (
    <span className={'mmix mmix--' + mix.kind + (className ? ' ' + className : '')}>
      <span className="mmix__back">{back && <img src={back} alt="" loading="lazy" decoding="async" draggable={false} />}</span>
      <span className={'mmix__fan mmix__fan--' + Math.min(3, mix.art.length)}>
        {/* The first is the one in front: the last drawn. */}
        {mix.art
          .slice(0, 3)
          .map((a, i) => <Cover key={a} art={a} size={130} className={'mmix__card mmix__card--' + i} />)
          .reverse()}
      </span>
      <span className="mmix__name">{mix.name}</span>
    </span>
  )
}

export function MixTile({ mix }: { mix: MusicMix }) {
  return (
    <PageTile
      to={'/music/mix/' + encodeURIComponent(mix.id)}
      name={mix.name}
      label={mix.name}
      art={mix.art[0]}
      cover={<MixCover mix={mix} />}
      load={() => music.mix(mix.id).then((r) => r.tracks)}
      from={{ kind: 'mix', id: mix.id }}
      sub={mix.note}
    />
  )
}

/**
 * For each genre the pictures it shows: ones no genre before it shows where it has such
 * (an album is of several genres, and a wall of tiles was the same three covers).
 */
export function genrePictures(genres: MusicGenre[]): string[][] {
  const used = new Set<string>()
  return genres.map((g) => {
    const art = g.art ?? []
    const own = art.filter((a) => !used.has(a))
    const show = [...own, ...art.filter((a) => used.has(a))].slice(0, 2)
    show.forEach((a) => used.add(a))
    return show
  })
}

/** A genre as a tile in the colours of its covers. */
export function GenreTile({ genre, art, to }: { genre: MusicGenre; art: string[]; to: string }) {
  const back = music.artUrl(art[0], 160)
  return (
    <Link to={to} className="mgenre">
      <span className="mgenre__back" aria-hidden="true">
        {back && <img src={back} alt="" loading="lazy" decoding="async" draggable={false} />}
      </span>
      <span className="mgenre__pics" aria-hidden="true">
        {art[1] && <Cover art={art[1]} size={90} className="mgenre__pic mgenre__pic--two" />}
        {art[0] && <Cover art={art[0]} size={110} className="mgenre__pic" />}
      </span>
      <span className="mgenre__name">{genre.name}</span>
      <span className="mgenre__count">
        {genre.trackCount.toLocaleString()} {genre.trackCount === 1 ? 'song' : 'songs'}
      </span>
    </Link>
  )
}

/** A song and its place in the ten played most, the number standing behind the cover. */
export function RankTile({ track, list, index }: { track: MusicTrack; list: MusicTrack[]; index: number }) {
  return (
    <div className="mrank">
      <span className={'mrank__n' + (index > 8 ? ' mrank__n--two' : '')} aria-label={`Number ${index + 1}`}>
        {index + 1}
      </span>
      <TrackTile track={track} list={list} index={index} />
    </div>
  )
}

/** Songs as a wall of covers: a press plays the wall from there, the right button is the song's menu. */
export function CoverWall({ tracks }: { tracks: MusicTrack[] }) {
  const current = useCurrentTrackId()
  const playing = usePlaying()
  const grow = useGrowing(tracks, tracks.length, 120)
  const [menu, setMenu] = useState<{ track: MusicTrack; at: { x: number; y: number } } | null>(null)
  return (
    <div className="mbricks">
      {tracks.slice(0, grow.shown).map((t, i) => (
        <button
          key={t.id}
          type="button"
          className={'mbrick' + (t.id === current ? ' mbrick--current' : '')}
          aria-label={(t.id === current && playing ? 'Pause ' : 'Play ') + t.title + ' by ' + t.artist}
          onClick={() => (t.id === current ? player.toggle() : player.playTracks(tracks, i, { shuffle: false }))}
          onContextMenu={(e) => {
            e.preventDefault()
            setMenu({ track: t, at: { x: e.clientX, y: e.clientY } })
          }}
        >
          <Cover art={t.art} size={130} />
          <span className="mbrick__words">
            <b>{t.title}</b>
            <span>{t.artist}</span>
          </span>
        </button>
      ))}
      {grow.rest}
      {menu && <SongsMenu at={menu.at} onClose={() => setMenu(null)} tracks={async () => [menu.track]} single={menu.track} />}
    </div>
  )
}
