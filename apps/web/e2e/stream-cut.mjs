// Web player, in real Google Chrome against a real server: a remux stream cut part-way
// (its ffmpeg killed, as the server's stall limit, a restart or a crash would) must be
// reopened where it got to and play on, not count as the end of the film (which marked
// it watched and stopped). Playwright's own Chromium has no H.264/AAC: Chrome is needed.
//
// Env: BASE (the server), ROXY_USER / ROXY_PASS (an admin), CUT_CMD (a shell command that
// kills the running remux's ffmpeg), CHROME (optional: Chrome's path), MP4 (optional: 1 =
// the page is told it runs in Firefox, so the player asks for fragmented MP4, Firefox's
// and Safari's way, where Chrome itself is sent Matroska). The server must serve one film,
// Matroska with audio the browser cannot play (AC3). Chrome's own network emulation slows
// the page to a home network's pace (8 Mbit/s): over loopback a remux arrives whole in
// seconds, and cutting it then would prove nothing. Each run starts the film unwatched
// from its start, so the two ways can run one after the other against one server.
import { execSync } from 'node:child_process'
import { chromium } from 'playwright-core'

const base = process.env.BASE ?? 'http://127.0.0.1:18097'
const fail = (msg) => {
  console.error('FAIL:', msg)
  process.exit(1)
}
const api = async (path, opts = {}, tok) => {
  const r = await fetch(base + path, { ...opts, headers: { 'Content-Type': 'application/json', ...(tok ? { Authorization: 'Bearer ' + tok } : {}) } })
  const t = await r.text()
  try {
    return JSON.parse(t)
  } catch {
    return t
  }
}

const login = await api('/v1/auth/login', { method: 'POST', body: JSON.stringify({ username: process.env.ROXY_USER, password: process.env.ROXY_PASS, client: 'roxy-web', deviceId: 'e2e-browser', device: 'e2e' }) })
const tok = login.token ?? fail('login: ' + JSON.stringify(login))
const legal = await api('/v1/legal/status', {}, tok)
await api('/v1/legal/accept', { method: 'POST', body: JSON.stringify({ version: legal.version }) }, tok)
const prof = (await api('/v1/me/profiles', {}, tok)).profiles[0]
let item
for (let i = 0; i < 120 && !item; i++) {
  item = (await api('/v1/items?type=movie', {}, tok)).items?.[0]
  if (!item) await new Promise((r) => setTimeout(r, 1000))
}
if (!item) fail('no film in the library')
// From the start, unwatched (a run before this one left a position, or marked it watched).
await api('/v1/me/played/' + item.id, { method: 'DELETE' }, tok)
const mp4 = process.env.MP4 === '1'
// Firefox as Playwright's sends it: the player asks for MP4 (prefersMp4).
const FIREFOX = 'Mozilla/5.0 (X11; Linux x86_64; rv:157.0) Gecko/20100101 Firefox/157.0'
console.log(`streams asked for as ${mp4 ? 'fragmented MP4 (the page is told it is Firefox)' : 'Matroska (Chrome as it is)'}`)

const browser = await chromium.launch({ channel: process.env.CHROME ? undefined : 'chrome', executablePath: process.env.CHROME, args: ['--autoplay-policy=no-user-gesture-required'] })
try {
  const page = await (await browser.newContext(mp4 ? { userAgent: FIREFOX } : {})).newPage()
  const cdp = await page.context().newCDPSession(page)
  await cdp.send('Network.enable')
  await cdp.send('Network.emulateNetworkConditions', { offline: false, latency: 10, downloadThroughput: 1_000_000, uploadThroughput: 1_000_000 })
  const remux = []
  // Every stream the player asked for (remuxes and conversions), as path + query.
  const streams = []
  // The page's warnings and errors, printed when a check fails (CI cannot be watched).
  const pageLog = []
  page.on('console', (m) => { if (m.type() === 'warning' || m.type() === 'error') pageLog.push(`${m.type()}: ${m.text().slice(0, 200)}`) })
  page.on('request', (r) => {
    if (/\/(remux|transcode)\?/.test(r.url())) streams.push(r.url().replace(base, '').replace(/[?&]mt=[^&]*/, ''))
    // One entry per stream: Chrome sometimes asks for the same stream twice, which counted
    // as a reopening, and the next cut found no new stream running.
    if (!r.url().includes('/remux') || r.url().includes('/remux/start')) return // the keyframe question is not a stream
    const start = Number(new URL(r.url()).searchParams.get('start'))
    if (remux.length === 0 || remux[remux.length - 1] !== start) remux.push(start)
  })
  await page.goto(base + '/')
  await page.evaluate((s) => localStorage.setItem('roxy.session', JSON.stringify(s)), {
    token: tok, userId: login.user.id, userName: login.user.name, isAdmin: true, profileId: prof.id, profileName: prof.name, profileHasAvatar: false, profileAvatarKey: '',
  })
  await page.goto(base + '/watch/' + item.id)
  const state = () => page.evaluate(() => {
    const v = document.querySelector('video')
    return v ? { t: v.currentTime, ended: v.ended, paused: v.paused, buffered: v.buffered.length ? v.buffered.end(v.buffered.length - 1) : 0 } : null
  })
  for (let i = 0; i < 120 && !remux.length; i++) await page.waitForTimeout(250)
  if (!remux.length) fail('the player never asked for a remux (is the film\'s audio AC3?)')
  // The way asked for: Chrome is sent Matroska (it once took "HeadlessChrome" for Safari
  // and was sent MP4), Firefox fragmented MP4.
  if (streams.some((u) => u.includes('container=mp4') !== mp4)) fail(`streams asked for in the wrong container: ${streams.join(' ')}`)
  await page.waitForTimeout(3000)
  execSync(process.env.CUT_CMD ?? fail('CUT_CMD is not set'), { stdio: 'inherit' })
  const cut = await state()
  console.log(`cut: at ${cut.t.toFixed(1)} s, ${cut.buffered.toFixed(1)} s buffered of ${item.runtimeMs / 1000 || '?'} s`)
  if (item.runtimeMs && cut.buffered > item.runtimeMs / 1000 - 30) fail('the whole film arrived before the cut (the network was not slowed)')
  // Play out what was buffered quickly; a reopened stream plays at the player's rate.
  await page.evaluate(() => { document.querySelector('video').playbackRate = 4 })
  let reopened = false
  for (let i = 0; i < 240 && !reopened; i++) {
    await page.waitForTimeout(500)
    const s = await state()
    if (s.ended) fail(`the cut stream counted as the end (at ${s.t.toFixed(1)} s)`)
    reopened = remux.length >= 2
  }
  if (!reopened) fail('the stream was never reopened')
  await page.waitForTimeout(4000)
  const after = await state()
  const played = (await api('/v1/items/' + item.id, {}, tok)).userData?.played
  console.log(`reopened at ${remux[1].toFixed(1)} s; now ${after.t.toFixed(1)} s into the new stream, paused=${after.paused}, marked watched=${played}`)
  if (remux[1] < 2) fail('reopened from the start, not where the stream got to')
  if (after.paused || after.ended) fail('not playing after reopening')
  if (played) fail('the film was marked watched')
  console.log('OK: the cut stream was reopened and plays on')

  // Cut every reopened stream too, in a row, until the player stops reopening (it gives up
  // after a few in a row). Found by an audit: the cut after that counted as the end, so the
  // film was marked watched at the stream header's duration and autoplay moved on. It must
  // say the connection keeps dropping, save where it got to, and stay on the film.
  const url = page.url()
  // From here every stream is cut short, the same way each time: the browser serves each
  // remux from the server truncated after its first 3 MB, so every reopened stream ends early
  // too. (Killing ffmpeg at the right moment for each reopening was a race CI kept losing:
  // a remux there could be gone, or not started, when the cut came.)
  await page.route(/\/remux/, async (route) => {
    // Every stream is downloaded here to its end, the ones the player has left behind too
    // (a browser stops those; this stand-in does not). The server ends a device's oldest
    // once it holds more than its share, and a stream ended that way is one the player
    // no longer wants: nothing to hand on.
    const resp = await route.fetch().catch(() => null)
    const body = resp && (await resp.body().catch(() => null))
    if (!resp || !body) return route.abort().catch(() => {})
    const headers = { ...resp.headers() }
    delete headers['content-length']
    await route.fulfill({ status: resp.status(), headers, body: body.subarray(0, 3_000_000) })
  })
  // A seek past what is buffered opens a new stream (cut, like all from now on).
  const streamsBefore = remux.length
  const askedBefore = streams.length
  for (let i = 0; i < 6; i++) {
    await page.keyboard.press('ArrowRight')
    await page.waitForTimeout(100)
  }
  // Set only once every assertion about the given-up state has passed: the player
  // reopening without end must fail, not pass unchecked.
  let verifiedFailureState = false
  let shown = 0
  for (let i = 0; i < 240 && !shown; i++) {
    await page.waitForTimeout(500)
    await page.evaluate(() => { const v = document.querySelector('video'); if (v) v.playbackRate = 4 })
    shown = await page.locator('text=keeps dropping').count()
  }
  const watched = (await api('/v1/items/' + item.id, {}, tok)).userData
  const cutStreams = remux.length - streamsBefore
  // A cut stream taken for the browser failing on the picture goes on as a conversion,
  // which this test does not cut: it plays to the end and the film is marked watched.
  // (Fragmented MP4 cut in the middle of a fragment fails as a decode error in Chrome.)
  const converted = streams.slice(askedBefore).filter((u) => u.includes('/transcode'))
  if (converted.length) fail(`a cut stream was taken for the picture failing: the player went on as a conversion (${converted[0]}); error shown=${shown > 0}, marked watched=${watched?.played}`)
  console.log(`cut streams: ${cutStreams}, error shown=${shown > 0}, marked watched=${watched?.played}, position ${watched?.positionMs} ms`)
  if (!shown) {
    const v = await page.evaluate(() => { const e = document.querySelector('video'); return e && { t: e.currentTime, paused: e.paused, ended: e.ended, readyState: e.readyState, networkState: e.networkState, error: e.error?.code ?? null, src: e.currentSrc.replace(/[?&]mt=[^&]*/, '') } })
    console.log('video:', JSON.stringify(v), 'stream starts:', remux.map((x) => x.toFixed(1)).join(' '))
    pageLog.slice(-15).forEach((l) => console.log('page', l))
    fail(`the player never said the connection keeps dropping after ${cutStreams} cut streams`)
  }
  if (cutStreams < 2) fail(`the player gave up without reopening (${cutStreams} cut streams)`)
  if (watched?.played) fail('a stream cut too often in a row counted as the end: the film was marked watched')
  if (page.url() !== url) fail('the player moved on (autoplay) after a cut stream')
  if (!(watched?.positionMs > 0) || watched.positionMs > (item.runtimeMs ?? Infinity) * 0.5) fail(`the saved position is not where the stream got to: ${watched?.positionMs} ms`)
  console.log('OK: cut too often in a row, the player says so and keeps the film unwatched')
  verifiedFailureState = true
  if (!verifiedFailureState) fail('the given-up state was never checked')
} finally {
  await browser.close()
}
