// For tests only: the server the Player asks (see playerWorld.tsx), which answers when a
// test says so, and the subtitle renderer's stand-in. It imports nothing of the app, so a
// module mocked with it can be loaded in any order.

export const DURATION = 1400
/** The film's keyframes: one every ten seconds. What a remux from `at` begins at. */
export const keyframe = (at: number) => Math.floor(at / 10) * 10

/** The server: what it is asked, and whether (and when) it answers. */
export const server = {
  up: true,
  /** Answers at once; else each question waits for answer(). */
  quick: true,
  /** What a look at a stream says (its status). */
  status: 200,
  waiting: [] as { what: string; go: () => void }[],
  saved: [] as { item: string; ms: number; state?: string; audio?: number }[],
  tokens: 0,
  reset() {
    this.up = true
    this.quick = true
    this.status = 200
    this.waiting = []
    this.saved = []
    this.tokens = 0
  },
}
const gone = () => Object.assign(new Error("Can't reach the server."), { status: 0, name: 'NoAnswer' })
function ask<T>(what: string, value: () => T): Promise<T> {
  return new Promise((ok, no) => {
    const go = () => (server.up ? ok(value()) : no(gone()))
    if (server.quick) go()
    else server.waiting.push({ what, go })
  })
}
export const api = {
  mediaToken: (id: string) => ask('token ' + id, () => ({ token: 'tok' + ++server.tokens })),
  streamUrl: (id: string, mt: string) => `/v1/stream/${id}?mt=${mt}`,
  remuxUrl: (id: string, audio: number | null, start: number, mt: string) => `/v1/sources/${id}/remux?start=${start}&audio=${audio}&mt=${mt}`,
  transcodeUrl: (id: string, height: number, _kbps: number, audio: number | null, start: number, mt: string) => `/v1/sources/${id}/transcode?height=${height}&start=${start}&audio=${audio}&mt=${mt}`,
  remuxStart: (_id: string, start: number) => ask('zero ' + start, () => keyframe(start)),
  progress: (item: string, ms: number, audio?: number, _sub?: number, _age?: number, _source?: string, _length?: number, state?: string) =>
    server.up ? (server.saved.push({ item, ms, state, audio }), Promise.resolve()) : Promise.reject(gone()),
  playState: () => (server.up ? Promise.resolve() : Promise.reject(gone())),
  trickplay: async () => null,
  trickplaySheetUrl: () => '',
}
export const client = { api, ApiError: class extends Error {} }
/** What the subtitle renderer was told. */
export const subs = { offset: 0 }
export const subtitles = {
  createSubtitleRenderer: () => ({ setTrack: async () => undefined, setOffset: (s: number) => void (subs.offset = s), setDelay: () => undefined, destroy: () => undefined }),
}
