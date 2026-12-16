import type { Wrapped } from '../api/music'

/**
 * The picture of a year in music to keep or share (Roxy Wrapped's summary): drawn here, in
 * the browser, into a PNG of 1080 by 1920. It holds pixels and nothing else: no address of
 * the server, no link, no token. The top artist's picture is drawn into it when it could be
 * read (it comes from this server, the same origin, so the canvas stays readable).
 */

export const CARD_W = 1080
export const CARD_H = 1920

/** The canvas's drawing, as much of it as the card uses (a test hands in one that notes). */
export interface Pen {
  fillStyle: string | CanvasGradient | CanvasPattern
  font: string
  textBaseline: CanvasTextBaseline
  createLinearGradient(x0: number, y0: number, x1: number, y1: number): CanvasGradient
  fillRect(x: number, y: number, w: number, h: number): void
  fillText(text: string, x: number, y: number): void
  measureText(text: string): { width: number }
  beginPath(): void
  arc(x: number, y: number, r: number, a0: number, a1: number): void
  roundRect?(x: number, y: number, w: number, h: number, r: number): void
  fill(): void
  save(): void
  restore(): void
  clip(): void
  drawImage(img: CanvasImageSource, x: number, y: number, w: number, h: number): void
}

/** text cut to fit maxWidth, with an ellipsis where it was cut. */
export function fitText(pen: Pick<Pen, 'measureText'>, text: string, maxWidth: number): string {
  if (pen.measureText(text).width <= maxWidth) return text
  let cut = text
  while (cut.length > 1 && pen.measureText(cut + '…').width > maxWidth) cut = cut.slice(0, -1)
  return cut.trimEnd() + '…'
}

const FONT = 'system-ui, -apple-system, "Segoe UI", Roboto, sans-serif'

/** Draws the card. picture: the top artist's, or null. */
export function drawCard(pen: Pen, w: Wrapped, picture: CanvasImageSource | null): void {
  const bg = pen.createLinearGradient(0, 0, CARD_W, CARD_H)
  bg.addColorStop(0, '#4a1d96')
  bg.addColorStop(1, '#e0457b')
  pen.fillStyle = bg
  pen.fillRect(0, 0, CARD_W, CARD_H)
  pen.textBaseline = 'alphabetic'
  const left = 96
  const width = CARD_W - left * 2
  const text = (s: string, x: number, y: number, size: number, weight: number, alpha = 1, max = width) => {
    pen.font = `${weight} ${size}px ${FONT}`
    pen.fillStyle = `rgba(255,255,255,${alpha})`
    pen.fillText(fitText(pen, s, max), x, y)
  }
  text('ROXY WRAPPED', left, 200, 34, 700, 0.8)
  text(`Your ${w.year} in music`, left, 290, 76, 900)

  const top = w.topArtists[0]
  let y = 420
  if (top) {
    const r = 120
    pen.save()
    pen.beginPath()
    pen.arc(left + r, y + r, r, 0, Math.PI * 2)
    pen.clip()
    pen.fillStyle = 'rgba(0,0,0,0.3)'
    pen.fillRect(left, y, r * 2, r * 2)
    if (picture) pen.drawImage(picture, left, y, r * 2, r * 2)
    pen.restore()
    text('Top artist', left + r * 2 + 48, y + 100, 38, 500, 0.75, width - r * 2 - 48)
    text(top.name, left + r * 2 + 48, y + 170, 64, 900, 1, width - r * 2 - 48)
    y += r * 2 + 120
  }
  const column = (title: string, names: string[], x: number) => {
    text(title, x, y, 38, 500, 0.75, width / 2 - 24)
    names.forEach((name, i) => text(`${i + 1}  ${name}`, x, y + 76 + i * 66, 42, 700, 1, width / 2 - 24))
  }
  column('Top artists', w.topArtists.slice(0, 5).map((a) => a.name), left)
  column('Top songs', w.topSongs.slice(0, 5).map((s) => s.title), left + width / 2 + 24)
  y += 76 + 5 * 66 + 90
  text('Minutes listened', left, y, 38, 500, 0.75, width / 2 - 24)
  text(w.minutes.toLocaleString(), left, y + 90, 80, 900, 1, width / 2 - 24)
  if (w.topGenres[0]) {
    text('Top genre', left + width / 2 + 24, y, 38, 500, 0.75, width / 2 - 24)
    text(w.topGenres[0].name, left + width / 2 + 24, y + 90, 64, 900, 1, width / 2 - 24)
  }
  text(`${w.listens.toLocaleString()} songs played on ${w.days.toLocaleString()} days`, left, CARD_H - 150, 36, 500, 0.8)
}

/** The card as a PNG file, drawn in a canvas of this page. */
export async function cardFile(w: Wrapped, pictureUrl: string | null): Promise<File> {
  const canvas = document.createElement('canvas')
  canvas.width = CARD_W
  canvas.height = CARD_H
  const pen = canvas.getContext('2d')
  if (!pen) throw new Error('This browser cannot draw the picture.')
  let picture: HTMLImageElement | null = null
  if (pictureUrl) {
    picture = await new Promise<HTMLImageElement | null>((resolve) => {
      const img = new Image()
      img.onload = () => resolve(img)
      img.onerror = () => resolve(null)
      img.src = pictureUrl
    })
  }
  drawCard(pen, w, picture)
  const blob = await new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, 'image/png'))
  if (!blob) throw new Error('The picture could not be made.')
  return new File([blob], `roxy-wrapped-${w.year}.png`, { type: 'image/png' })
}

/** Keeps the file in the browser's downloads. */
export function keepFile(file: File): void {
  const address = URL.createObjectURL(file)
  const link = document.createElement('a')
  link.href = address
  link.download = file.name
  link.style.display = 'none'
  document.body.appendChild(link)
  link.click()
  link.remove()
  setTimeout(() => URL.revokeObjectURL(address), 10_000)
}

/** Whether this browser can hand the file to another app (a phone's share sheet; not over plain http). */
export function canShareFile(file: File): boolean {
  const nav = navigator as Navigator & { canShare?: (d: { files: File[] }) => boolean }
  return typeof nav.share === 'function' && typeof nav.canShare === 'function' && nav.canShare({ files: [file] })
}
