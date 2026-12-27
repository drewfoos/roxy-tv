import { describe, expect, it } from 'vitest'
import { classHeight, CONVERSIONS, fileKbps, played, qualityRows, rateLabel, resolutionLabel, smallerThan, standIn, within, type Conversion, type Quality } from './quality'

// What each quality takes of the line, and which are worth offering. The app's rules are the
// same, and so are its tests (QualityTest.kt, QualityClassTest.kt): change both.
//
// Before (2026-12-26) the menu listed 720p and 480p by their size alone: of 1,893 files at
// 1080p, 720p was heavier than the file itself for 1,541, and 480p for 589.

const of = (id: Quality): Conversion => CONVERSIONS.find((c) => c.id === id)!
// (Without Auto, which is always the first: below.)
const menu = (height: number, file: number, playable = true, now: Conversion | null = null) => qualityRows(playable, height, file, now).slice(1).map((r) => `${r.label}: ${r.hint.split(', ')[0]}`)

// A film wider than 16:9 has fewer lines than its size's name says: 3840 x 1604 is 4K. By
// height alone it read as "1604p" and was offered nothing between itself and 1080p.
describe('classHeight', () => {
  it('is the height of a 16:9 picture of that width for wide films', () => {
    expect(classHeight(3840, 1604)).toBe(2160)
    expect(classHeight(1920, 802)).toBe(1080)
    expect(classHeight(1920, 1038)).toBe(1080)
    expect(classHeight(2560, 1072)).toBe(1440)
  })
  it('is the height itself for 16:9 and narrower pictures', () => {
    expect(classHeight(1920, 1080)).toBe(1080)
    expect(classHeight(1440, 1080)).toBe(1080)
    expect(classHeight(960, 720)).toBe(720)
  })
  it('is the height when the width is not known, and 0 when nothing is', () => {
    expect(classHeight(undefined, 1080)).toBe(1080)
    expect(classHeight(0, 720)).toBe(720)
    expect(classHeight(1920, undefined)).toBe(0)
    expect(classHeight(undefined, undefined)).toBe(0)
  })
})

describe('resolutionLabel', () => {
  it('names a size as people do', () => {
    expect(resolutionLabel(2160)).toBe('4K')
    expect(resolutionLabel(4320)).toBe('8K')
    expect(resolutionLabel(1440)).toBe('1440p')
    expect(resolutionLabel(1080)).toBe('1080p')
    expect(resolutionLabel(480)).toBe('480p')
  })
  it('counts a few lines short as that size', () => {
    expect(resolutionLabel(1038)).toBe('1080p')
    expect(resolutionLabel(2076)).toBe('4K')
  })
  it('says the lines for a size with no name, and nothing for none', () => {
    expect(resolutionLabel(240)).toBe('240p')
    expect(resolutionLabel(0)).toBe('')
  })
})

describe('the gear menu', () => {
  it('begins with Auto, which says what it plays', () => {
    const first = (now: Conversion | null, auto: boolean, playable = true) => qualityRows(playable, 1080, 6500, now, auto)[0]
    expect(first(null, false)).toEqual({ id: 'auto', label: 'Auto', hint: 'The best your connection has room for' })
    expect(first(null, true).hint).toBe('Now 1080p (Original)')
    expect(first(of('1080-light'), true).hint).toBe('Now 1080p light')
    expect(first(standIn(1080), true, false).hint).toBe('Now 1080p')
  })
  it('lists each with what it takes', () => {
    expect(menu(1080, 6500)).toEqual(['1080p (Original): 6.5 Mbit/s', '1080p light: Up to 2 Mbit/s', '720p: Up to 1.2 Mbit/s', '480p: Up to 0.6 Mbit/s'])
    expect(menu(2160, 60_000)).toEqual(['4K (Original): 60 Mbit/s', '1440p: Up to 16 Mbit/s', '1080p: Up to 8.3 Mbit/s', '1080p light: Up to 2 Mbit/s', '720p: Up to 1.2 Mbit/s', '480p: Up to 0.6 Mbit/s'])
  })
  it('lists nothing that is not a fifth lighter than the file', () => {
    expect(menu(2160, 9000), 'a 4K film of 9 Mb/s').toEqual(['4K (Original): 9 Mbit/s', '1080p light: Up to 2 Mbit/s', '720p: Up to 1.2 Mbit/s', '480p: Up to 0.6 Mbit/s'])
    expect(menu(1080, 1900), 'a light one is held under the file').toEqual(['1080p (Original): 1.9 Mbit/s', '1080p light: Up to 1.5 Mbit/s', '720p: Up to 1.2 Mbit/s', '480p: Up to 0.6 Mbit/s'])
    expect(menu(1080, 1500), 'and not offered for too little').toEqual(['1080p (Original): 1.5 Mbit/s', '720p: Up to 1.2 Mbit/s', '480p: Up to 0.6 Mbit/s'])
    expect(menu(1080, 500)).toEqual(['1080p (Original): 0.5 Mbit/s'])
  })
  it("names a light one of a small file's own size apart from the file", () => {
    expect(menu(720, 3000)).toEqual(['720p (Original): 3 Mbit/s', '720p light: Up to 1.2 Mbit/s', '480p: Up to 0.6 Mbit/s'])
    expect(menu(480, 2000)).toEqual(['480p (Original): 2 Mbit/s', '480p light: Up to 0.6 Mbit/s'])
    expect(menu(360, 2000), 'smaller than all of them').toEqual(['360p (Original): 2 Mbit/s'])
  })
  it('goes by the size alone for a file of unknown rate, and lists all for one of unknown size', () => {
    expect(menu(1080, 0)).toEqual(['1080p (Original): The file as it is', '1080p light: Up to 2 Mbit/s', '720p: Up to 1.2 Mbit/s', '480p: Up to 0.6 Mbit/s'])
    expect(smallerThan(0, 0).map((c) => c.id)).toEqual([2160, 1440, 1080, '1080-light', 720, 480])
    expect(smallerThan(4320, 0).map((c) => c.id)).toEqual([2160, 1440, 1080, '1080-light', 720, 480])
  })
  it('does not list a size a few lines under the file as a smaller picture', () => {
    expect(smallerThan(1088, 0).map((c) => c.id)).toEqual(['1080-light', 720, 480])
    expect(smallerThan(classHeight(3840, 1604), 0).map((c) => c.id)).toEqual([1440, 1080, '1080-light', 720, 480])
  })
  it('has what plays in it whatever the file, at the rate it has', () => {
    expect(menu(1080, 1000)).toEqual(['1080p (Original): 1 Mbit/s', '480p: Up to 0.6 Mbit/s'])
    expect(menu(1080, 1000, true, of(720))).toEqual(['1080p (Original): 1 Mbit/s', '720p: Up to 1.2 Mbit/s', '480p: Up to 0.6 Mbit/s'])
    expect(menu(1080, 6500, true, { ...of('1080-light'), kbps: 1530 })[1]).toBe('1080p light: Up to 1.5 Mbit/s')
  })
  it('begins with the stand-in where this browser cannot play the file', () => {
    expect(qualityRows(false, 2160, 60_000, standIn(2160)).map((r) => [r.id, r.label])).toEqual([['auto', 'Auto'], ['original', '1440p'], [1080, '1080p'], ['1080-light', '1080p light'], [720, '720p'], [480, '480p']])
    expect(qualityRows(false, 1080, 6500, standIn(1080)).map((r) => r.id)).toEqual(['auto', 'original', '1080-light', 720, 480])
    expect(qualityRows(false, 1080, 6500, standIn(1080))[1].hint).toBe('Converted by the server: this browser cannot play the file itself.')
  })
})

describe('what a conversion is asked for at', () => {
  it('is held under the file, a light one down to seven tenths of its rate', () => {
    expect(played('1080-light', 'now', true, 1080, 6500)?.kbps).toBe(2000)
    expect(played('1080-light', 'now', true, 1080, 1900)?.kbps).toBe(1520)
    expect(played('1080-light', 'now', true, 1080, 0)?.kbps, 'not known').toBe(2000)
    expect(played(1080, 'now', true, 2160, 3000)?.kbps, 'a full one is asked for as it is').toBe(8000)
    expect(within(of('1080-light'), 1300)).toBeNull()
  })
  it('says light for the ones made for a slow line', () => {
    expect(CONVERSIONS.map((c) => [c.id, c.kbps, c.light])).toEqual([[2160, 40000, false], [1440, 16000, false], [1080, 8000, false], ['1080-light', 2000, true], [720, 1200, true], [480, 600, true]])
  })
})

// A quality from Preferences, or picked for an episode before, is for saving data: a file that
// takes no more already plays as it is. ("1080p" once turned every 1080p file into a transcode.)
describe('a choice says "no more than this"', () => {
  const plays = (q: Quality, chosen: 'prefs' | 'before' | 'now', height: number, file: number) => played(q, chosen, true, height, file)?.id ?? 'the file'
  it('plays a file that takes no more as it is', () => {
    expect(plays('1080-light', 'prefs', 1080, 6500)).toBe('1080-light')
    expect(plays('1080-light', 'prefs', 1080, 1900)).toBe('the file')
    expect(plays('1080-light', 'prefs', 1080, 2300), "a little more, for Preferences' round figure").toBe('the file')
    expect(plays('1080-light', 'before', 1080, 2300), 'a pick is held to').toBe('1080-light')
    expect(plays('1080-light', 'before', 1080, 1900)).toBe('the file')
    expect(plays(720, 'prefs', 1080, 1000)).toBe('the file')
  })
  it('plays a pick as picked on the episode it was made on', () => {
    expect(plays('1080-light', 'now', 1080, 1900)).toBe('1080-light')
    expect(plays(720, 'now', 1080, 1000)).toBe(720)
    expect(plays('original', 'now', 1080, 60_000)).toBe('the file')
  })
  it('is of what a file takes, not of its size', () => {
    expect(plays(1080, 'prefs', 2160, 9000), 'a light 4K film').toBe('the file')
    expect(plays(1080, 'prefs', 1080, 9000)).toBe('the file')
    expect(plays(1080, 'prefs', 1080, 20_000), 'a heavy one of the same size').toBe(1080)
    expect(plays(1080, 'prefs', 2160, 60_000)).toBe(1080)
    expect(plays(1440, 'prefs', 2160, 60_000)).toBe(1440)
    expect(plays(2160, 'prefs', 4320, 90_000)).toBe(2160)
  })
  it('goes by the size where the rate is not known', () => {
    expect(plays('1080-light', 'prefs', 1080, 0), 'the same size may be heavy').toBe('1080-light')
    expect(plays('1080-light', 'prefs', 720, 0)).toBe('the file')
    expect(plays(1080, 'prefs', 1080, 0), 'a full one of the same size is not').toBe('the file')
    expect(plays(1080, 'prefs', 1088, 0)).toBe('the file')
    expect(plays(1440, 'prefs', 1080, 0)).toBe('the file')
    expect(plays(1080, 'prefs', 2160, 0)).toBe(1080)
    expect(plays(720, 'prefs', 480, 0)).toBe('the file')
    expect(plays(720, 'prefs', 0, 0)).toBe(720)
  })
  it('takes a quality that is not offered as the file itself', () => {
    expect(plays(900 as Quality, 'prefs', 2160, 60_000)).toBe('the file')
  })
})

// A file the browser has no decoder for (HEVC in a browser without one, 10-bit H.264) is
// played as a conversion of its own size.
describe('a file this browser cannot play', () => {
  it('is converted at its own size, 1440p at most, and not as a light one', () => {
    const height = (h: number) => standIn(h).height
    expect([2160, classHeight(3840, 1604), 1440].map(height)).toEqual([1440, 1440, 1440])
    expect([1080, 1038, classHeight(1920, 802), 0].map(height)).toEqual([1080, 1080, 1080, 1080])
    expect([720, 576, 360].map(height)).toEqual([720, 480, 480])
    expect([1440, 1080, 720, 480].map((h) => [standIn(h).kbps, standIn(h).light])).toEqual([[16000, false], [8000, false], [4000, false], [1500, false]])
  })
  it('opens that conversion in place of "the file itself", and a picked one as picked', () => {
    expect(played('original', 'prefs', false, 2160, 60_000)).toEqual(standIn(2160))
    expect(played(720, 'now', false, 1080, 6500)).toEqual(of(720))
    expect(played('1080-light', 'now', false, 1080, 1900), 'the file is no measure where it cannot play').toEqual(of('1080-light'))
    expect(played(1080, 'prefs', false, 1080, 6500)).toEqual(standIn(1080))
    expect(played(720, 'prefs', false, 1080, 900), 'however little it takes').toEqual(of(720))
  })
})

describe('rates', () => {
  it('are said as people read them', () => {
    expect([40_000, 16_256, 8256, 6480, 2000, 1200, 600, 20].map(rateLabel)).toEqual(['40 Mbit/s', '16 Mbit/s', '8.3 Mbit/s', '6.5 Mbit/s', '2 Mbit/s', '1.2 Mbit/s', '0.6 Mbit/s', '0.1 Mbit/s'])
  })
  it("are a file's size over its length, and nothing where either is not known", () => {
    expect(fileKbps({ size: 750_000_000, durationMs: 1_000_000 })).toBe(6000)
    expect([fileKbps({ size: 5 }), fileKbps({ durationMs: 5 }), fileKbps(undefined), fileKbps({ size: 0, durationMs: 9 })]).toEqual([0, 0, 0, 0])
  })
})
