/**
 * The widths the server keeps copies of pictures at (server/internal/imaging/widths.go,
 * `Widths`; a request between two is sent the larger). Pictures are asked for at these
 * widths, so everything that is sent the same copy asks the same address and the browser
 * keeps it once: a card's poster (220 px) and a list's (320 px) were the server's one
 * 320 px copy under two addresses. imageWidths.test.ts holds the list to the server's.
 */
export const SERVER_IMAGE_WIDTHS: readonly number[] = [160, 320, 480, 640, 960, 1080, 1280, 1440, 1600, 1920, 2560, 3840]

/** [px] as the server's width at or above it. */
export function serverWidth(px: number): number {
  return SERVER_IMAGE_WIDTHS.find((w) => px <= w) ?? SERVER_IMAGE_WIDTHS[SERVER_IMAGE_WIDTHS.length - 1]
}

/** Pixel width for the server's `?w=` resizing: CSS size times the device pixel ratio (at most 3). */
export function px(cssWidth: number): number {
  return Math.round(cssWidth * Math.min(window.devicePixelRatio || 1, 3))
}
