import type { MangaSeries } from '../api/manga'

/** The shape of what fills the top of a page: a banner is some 4.75 times as wide as tall, a cover stands. */
export const bannerShape = (s: Pick<MangaSeries, 'banner'>) => (s.banner ? 4.75 : 2 / 3)
