// @vitest-environment jsdom
// One thing sounds at a time: the music, or a podcast or an audiobook.
import { beforeEach, describe, expect, it } from 'vitest'
import { sound } from './sound'

/** A player that does what it is told. */
function fake() {
  const heard = new Set<() => void>()
  let on = false
  const to = (now: boolean) => {
    on = now
    heard.forEach((l) => l())
  }
  return { playing: () => on, pause: () => to(false), subscribe: (l: () => void) => (heard.add(l), () => void heard.delete(l)), play: () => to(true), says: () => heard.forEach((l) => l()) }
}

describe('sound', () => {
  beforeEach(() => {
    localStorage.clear()
    sound.reset()
  })

  it('stops the other when one is started, and knows which was the last', () => {
    const music = fake()
    const listen = fake()
    sound.join('music', music)
    sound.join('listen', listen)
    music.play()
    expect(sound.last()).toBe('music')
    listen.play()
    expect([music.playing(), listen.playing(), sound.last()]).toEqual([false, true, 'listen'])
    music.play()
    expect([music.playing(), listen.playing(), sound.last()]).toEqual([true, false, 'music'])
  })

  it('a pause, or any other word of one that plays, changes nothing for the other', () => {
    const music = fake()
    const listen = fake()
    sound.join('music', music)
    sound.join('listen', listen)
    listen.play()
    let told = 0
    const off = sound.subscribe(() => told++)
    listen.says()
    listen.pause()
    music.says()
    expect(sound.last()).toBe('listen')
    expect(told).toBe(0)
    off()
  })

  it('is remembered by the browser, for the bar after a reload', () => {
    const listen = fake()
    sound.join('listen', listen)
    listen.play()
    expect(localStorage.getItem('roxy.sound')).toBe('listen')
  })

  it('pauses one that has joined, and nothing where there is none', () => {
    const music = fake()
    sound.join('music', music)
    music.play()
    sound.pause('listen')
    expect(music.playing()).toBe(true)
    sound.pause('music')
    expect(music.playing()).toBe(false)
  })
})
