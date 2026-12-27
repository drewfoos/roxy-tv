import { describe, expect, it } from 'vitest'
import { chooseStream, CUT_SLACK_SEC, decodeErrorIsCut, isMatroska, MAX_REOPENS, opensAsIs, prefersMp4, RECOVERED_AFTER_SEC, ReopenBudget, reopenAt, resumeFrom, StreamClock, streamEnded, type Mode } from './stream'

const aac = { index: 1, codec: 'aac' }
const ac3 = { index: 1, codec: 'AC3' }
const opus2 = { index: 2, codec: 'opus' }

// A recording in MPEG-TS (the server's "ts": .ts, .m2ts, a DVR's .tp) or FLV is remuxed:
// tried as the file, it failed and went on as a full conversion. MP4, MOV and WebM open
// everywhere, Matroska where MP4 is not preferred; AVI (no presentation times: a remux
// cannot copy it) and the rest are tried as they are, as before.
describe('opensAsIs', () => {
  it('remuxes a recording in MPEG-TS or FLV, for every browser', () => {
    for (const c of ['ts', 'TS', 'flv']) {
      expect(opensAsIs(c, false), c).toBe(false)
      expect(opensAsIs(c, true), c).toBe(false)
      expect(chooseStream('original', [aac], null, opensAsIs(c, false)), c).toBe('remux')
    }
  })
  it('plays the rest as they are, Matroska only where MP4 is not preferred', () => {
    for (const c of ['mp4', 'm4v', 'mov', 'webm', 'avi', 'wmv', 'mpg', 'mxf', '', undefined]) {
      expect(opensAsIs(c, false), String(c)).toBe(true)
      expect(opensAsIs(c, true), String(c)).toBe(true)
    }
    expect(opensAsIs('mkv', false)).toBe(true)
    expect(opensAsIs('mkv', true)).toBe(false)
    expect(chooseStream('original', [aac], null, opensAsIs('mkv', false))).toBe('direct')
  })
})

describe('chooseStream', () => {
  it('plays the file itself when the browser decodes its first audio track', () => {
    expect(chooseStream('original', [aac, opus2], null)).toBe('direct')
    expect(chooseStream('original', [aac, opus2], 1)).toBe('direct')
    expect(chooseStream('original', [], null)).toBe('direct') // no audio at all
  })
  it('remuxes when only the audio is the problem', () => {
    expect(chooseStream('original', [ac3], null)).toBe('remux') // AC3: no browser plays it
    expect(chooseStream('original', [aac, opus2], 2)).toBe('remux') // another track: the browser cannot switch MKV audio
  })
  it('falls back to the first track when the asked one does not exist', () => {
    expect(chooseStream('original', [aac, opus2], 9)).toBe('direct')
  })
  it('transcodes for any quality but the original', () => {
    expect(chooseStream(720, [aac], null)).toBe('transcode')
    expect(chooseStream(1080, [ac3], null)).toBe('transcode')
  })
  it('remuxes a file whose container the browser does not play as it comes', () => {
    expect(chooseStream('original', [aac, opus2], null, false)).toBe('remux')
    expect(chooseStream('original', [], null, false)).toBe('remux')
    expect(chooseStream(720, [aac], null, false)).toBe('transcode')
  })
})

// Firefox (145 and later) waits for the whole of a Matroska file before it plays, and never
// starts a piped one (a remux, a conversion): measured with Firefox 157, a 300 MB file took
// 14.5 s, a pipe nothing in 40 s. Safari plays no Matroska. They are sent fragmented MP4.
describe('prefersMp4', () => {
  // Real user agents, each as its browser sends it.
  const mp4 = {
    firefox: 'Mozilla/5.0 (X11; Linux x86_64; rv:157.0) Gecko/20100101 Firefox/157.0',
    firefoxAndroid: 'Mozilla/5.0 (Android 16; Mobile; rv:157.0) Gecko/157.0 Firefox/157.0',
    safari: 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.1 Safari/605.1.15',
    // Playwright's WebKit, the engine Safari is made of.
    webkit: 'Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/27.2 Safari/605.1.15',
    iphoneSafari: 'Mozilla/5.0 (iPhone; CPU iPhone OS 18_1 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Mobile/15E148 Safari/604.1',
    ipadSafari: 'Mozilla/5.0 (iPad; CPU OS 17_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/17.5 Mobile/15E148 Safari/604.1',
    // Chrome, Firefox and Edge on an iPhone or an iPad are Safari's engine under their own names.
    iphoneChrome: 'Mozilla/5.0 (iPhone; CPU iPhone OS 26_1 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) CriOS/156.0 Mobile/15E148 Safari/604.1',
    ipadChrome: 'Mozilla/5.0 (iPad; CPU OS 17_5 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) CriOS/126.0.6478.153 Mobile/15E148 Safari/604.1',
    iphoneFirefox: 'Mozilla/5.0 (iPhone; CPU iPhone OS 18_1 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) FxiOS/132.0 Mobile/15E148 Safari/605.1.15',
    iphoneEdge: 'Mozilla/5.0 (iPhone; CPU iPhone OS 18_1 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.0 EdgiOS/131.2903.54 Mobile/15E148 Safari/605.1.15',
  }
  const matroska = {
    chrome: 'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/156.0.0.0 Safari/537.36',
    windowsChrome: 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36',
    // Chrome without a window (Playwright's, the CI's): "HeadlessChrome/", which a word
    // boundary before "Chrome/" missed, so CI's Chrome was sent MP4 as if it were Safari.
    headlessChrome: 'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) HeadlessChrome/159.0.0.0 Safari/537.36',
    headlessChromium: 'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) HeadlessChrome/156.0.8078.80 Safari/537.36',
    chromium: 'Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chromium/120.0.6099.224 Chrome/120.0.6099.224 Safari/537.36',
    edge: 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/156.0.0.0 Safari/537.36 Edg/156.0.0.0',
    opera: 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36 OPR/116.0.0.0',
    androidChrome: 'Mozilla/5.0 (Linux; Android 16; SM-S938U) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/156.0.0.0 Mobile Safari/537.36',
    samsungInternet: 'Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) SamsungBrowser/27.0 Chrome/125.0.0.0 Mobile Safari/537.36',
    androidWebView: 'Mozilla/5.0 (Linux; Android 14; Pixel 8 Build/AP2A.240805.005; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/127.0.6533.103 Mobile Safari/537.36',
  }
  it('asks for MP4 in Firefox and in Safari (every browser on an iPhone or an iPad is Safari inside)', () => {
    for (const [name, ua] of Object.entries(mp4)) expect([name, prefersMp4(ua)]).toEqual([name, true])
  })
  it('keeps Matroska in Chromium (headless too), which plays it as it comes', () => {
    for (const [name, ua] of Object.entries(matroska)) expect([name, prefersMp4(ua)]).toEqual([name, false])
  })
  it('knows a Matroska file by the container the server names', () => {
    expect([isMatroska('mkv'), isMatroska('MKV'), isMatroska('webm'), isMatroska('mp4'), isMatroska(undefined)]).toEqual([true, true, false, false, false])
  })
})

// A <video> as the clock sees it.
const video = (currentTime: number, seeking = false, playbackRate = 1) => ({ currentTime, seeking, playbackRate })

// Plays from `from` to `to` in quarter-second time updates, as Chrome sends them.
function play(c: StreamClock, from: number, to: number, server = true, rate = 1) {
  for (let t = from; t <= to + 1e-9; t += 0.25 * rate) expect(c.tick(video(t, false, rate), server)).toBe(true)
}

describe('StreamClock', () => {
  it('follows normal playback', () => {
    const c = new StreamClock()
    play(c, 0, 13)
    expect(c.playedTo).toBeCloseTo(13)
  })

  // The case it exists for: a server stream that ran out at 13 s. Chrome moves the
  // playhead to the header's duration (600 s), pauses, and says it ended.
  it('does not take a cut stream\'s jump to the duration for the viewer\'s position', () => {
    const c = new StreamClock()
    play(c, 0, 13)
    expect(c.tick(video(600), true)).toBe(false) // not shown, not reported
    expect(c.playedTo).toBeCloseTo(13)
    expect(c.pauseIsReal(video(600), true)).toBe(false) // the pause there is not reported either
    expect(reopenAt({ kind: 'server', audio: null, offset: 0 }, c.playedTo, 600, 0)).toBeCloseTo(13)
  })

  // The browser says the time every quarter of a second and once more at the end: two said
  // at the jump made it the viewer's place, and the episode watched.
  it('does not take it said twice for playback either, and one that plays on from a jump it does', () => {
    const c = new StreamClock()
    play(c, 0, 13)
    for (let i = 0; i < 3; i++) expect(c.tick(video(600), true)).toBe(false)
    expect(c.playedTo).toBeCloseTo(13)
    expect(c.pauseIsReal(video(600), true)).toBe(false)
    expect(c.tick(video(600.25), true)).toBe(true) // (a clock that was not read for a while)
    expect(c.playedTo).toBeCloseTo(600.25)
  })

  it('takes a seek (and anything during it) as the new position', () => {
    const c = new StreamClock()
    play(c, 0, 5)
    expect(c.tick(video(300, true), true)).toBe(true) // seeking
    c.reset(video(300)) // seeked
    play(c, 300, 302)
    expect(c.playedTo).toBeCloseTo(302)
  })

  it('starts again at 0 with a new stream', () => {
    const c = new StreamClock()
    play(c, 0, 40)
    c.reset(video(0)) // loadstart: a reopened stream's clock starts again
    play(c, 0, 2)
    expect(c.playedTo).toBeCloseTo(2)
  })

  it('allows the bigger steps of faster playback', () => {
    const c = new StreamClock()
    play(c, 0, 20, true, 4)
    expect(c.playedTo).toBeGreaterThan(19)
  })

  it('never second-guesses direct play', () => {
    const c = new StreamClock()
    play(c, 0, 5, false)
    expect(c.tick(video(500), false)).toBe(true)
    expect(c.playedTo).toBe(500)
    expect(c.pauseIsReal(video(500), false)).toBe(true)
  })

  it('reports a pause where the viewer is', () => {
    const c = new StreamClock()
    play(c, 0, 13)
    expect(c.pauseIsReal(video(13), true)).toBe(true)
  })
})

describe('reopenAt', () => {
  const server: Mode = { kind: 'server', audio: 2, offset: 120 }
  it('reopens a server stream that stopped well before the end, at its absolute time', () => {
    expect(reopenAt(server, 30, 1440, 0)).toBe(150) // offset 120 + 30 s played
  })
  it('lets the real end be the end', () => {
    expect(reopenAt(server, 1312, 1440, 0)).toBeNull() // 8 s from the end
  })
  it('gives up after a few tries in a row', () => {
    expect(reopenAt(server, 30, 1440, MAX_REOPENS - 1)).toBe(150)
    expect(reopenAt(server, 30, 1440, MAX_REOPENS)).toBeNull()
  })
  it('leaves direct play and unknown durations alone', () => {
    expect(reopenAt({ kind: 'direct' }, 30, 1440, 0)).toBeNull()
    expect(reopenAt(server, 30, 0, 0)).toBeNull()
  })
})

// Found by an audit: out of reopenings, a cut stream was taken for the end (marked
// watched at the header's duration, autoplay moved on). It is 'lost' now, never 'end'.
describe('streamEnded', () => {
  const server: Mode = { kind: 'server', audio: 2, offset: 120 }
  it('reopens, then says lost (not the end) when cut too often in a row', () => {
    expect(streamEnded(server, 30, 1440, 0)).toEqual({ kind: 'reopen', at: 150 })
    expect(streamEnded(server, 30, 1440, MAX_REOPENS)).toEqual({ kind: 'lost', at: 150 })
  })
  it('takes the real end for the end, out of reopenings or not', () => {
    expect(streamEnded(server, 1312, 1440, 0)).toEqual({ kind: 'end' })
    expect(streamEnded(server, 1312, 1440, MAX_REOPENS)).toEqual({ kind: 'end' })
    expect(streamEnded({ kind: 'direct' }, 30, 1440, 0)).toEqual({ kind: 'end' })
  })
})

// A fragmented-MP4 stream cut in the middle of a fragment is a decode error to the browser,
// not 'ended' (Chrome: at the end of what came; Firefox: as soon as its demuxer reaches the
// cut). The file's own fault comes back at the same place when reopened; a cut does not.
describe('decodeErrorIsCut', () => {
  const server: Mode = { kind: 'server', audio: 1, offset: 78 }
  it('takes a server stream that played for a cut', () => {
    expect(decodeErrorIsCut(server, 8.78, 86.78, null)).toBe(true)
    expect(decodeErrorIsCut(server, 0.09, 78.09, null)).toBe(true) // Firefox: 7 s buffered past it
  })
  it('not again where the last one stopped a stream: the same packet failed again', () => {
    expect(decodeErrorIsCut(server, 8.78, 86.78, 86.78)).toBe(false)
    expect(decodeErrorIsCut(server, 8.78, 86.78, 86.78 - CUT_SLACK_SEC + 0.1)).toBe(false)
    expect(decodeErrorIsCut(server, 8.78, 86.78, 86.78 + CUT_SLACK_SEC - 0.1)).toBe(false)
    expect(decodeErrorIsCut(server, 8.78, 86.78, 76)).toBe(true) // the last cut, further back
  })
  it('not for a stream that played nothing, or the file itself', () => {
    expect(decodeErrorIsCut(server, 0, 78, null)).toBe(false)
    expect(decodeErrorIsCut({ kind: 'direct' }, 8.78, 8.78, null)).toBe(false)
  })
})

describe('ReopenBudget', () => {
  const server: Mode = { kind: 'server', audio: null, offset: 0 }

  // What Player.tsx does when a server stream stops: ask where to reopen, count it.
  const tryReopen = (b: ReopenBudget, playedTo: number) => {
    const at = reopenAt(server, playedTo, 1440, b.used)
    if (at !== null) b.reopened(at)
    return at
  }

  // Found by a review: the count used to be reset by the browser's 'playing' event, which
  // fires as soon as a reopened stream starts, so a stream dying 2 s after every
  // reopening was reopened for ever. Brief recoveries no longer reset it.
  it('gives up on a stream that keeps dying shortly after each reopening', () => {
    const b = new ReopenBudget()
    let pos = 100
    for (let i = 0; i < MAX_REOPENS; i++) {
      expect(tryReopen(b, pos)).toBe(pos)
      pos += 2 // plays 2 s ('playing' fires), then dies again
      b.progress(pos)
    }
    expect(tryReopen(b, pos)).toBeNull()
  })

  it('counts a stream that played on long enough as recovered', () => {
    const b = new ReopenBudget()
    expect(tryReopen(b, 100)).toBe(100)
    expect(tryReopen(b, 101)).toBe(101)
    b.progress(101 + RECOVERED_AFTER_SEC - 1)
    expect(b.used).toBe(2) // not yet
    b.progress(101 + RECOVERED_AFTER_SEC)
    expect(b.used).toBe(0) // recovered: a later drop gets its full allowance
    for (let i = 0; i < MAX_REOPENS; i++) expect(tryReopen(b, 500 + i)).not.toBeNull()
    expect(tryReopen(b, 510)).toBeNull()
  })

  it('starts afresh for a new title', () => {
    const b = new ReopenBudget()
    for (let i = 0; i < MAX_REOPENS; i++) tryReopen(b, 100 + i)
    expect(tryReopen(b, 200)).toBeNull()
    b.reset()
    expect(tryReopen(b, 10)).toBe(10)
  })
})

describe('resumeFrom', () => {
  it('resumes a saved position, but from the start in the first 5 s, the last 15 s or past the end', () => {
    expect(resumeFrom(600, 1400)).toBe(600)
    expect(resumeFrom(5, 1400)).toBe(0)
    expect(resumeFrom(1385, 1400)).toBe(0)
    expect(resumeFrom(1384.9, 1400)).toBe(1384.9)
    expect(resumeFrom(2000, 1400)).toBe(0) // a file replaced by a shorter one
    expect(resumeFrom(600, 0)).toBe(600) // no length known: as saved
    expect(resumeFrom(Number.NaN, 1400)).toBe(0)
  })
})
