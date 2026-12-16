import { afterEach, expect, it, vi } from 'vitest'

afterEach(() => {
  vi.unstubAllGlobals()
  vi.doUnmock('../../src/app/edition')
  vi.resetModules()
})

async function setup(embedded: boolean) {
  vi.doMock('../../src/app/edition', () => ({ embedded }))
  const requests: { id: string; action: string }[] = []
  let receive: (event: { data: unknown }) => void
  const webview = {
    addEventListener: (_: string, handler: typeof receive) => { receive = handler },
    postMessage: (request: typeof requests[number]) => requests.push(request),
  }
  vi.stubGlobal('window', { chrome: { webview } })
  const media = await import('../../src/app/localMedia')
  const reply = (index: number, result: unknown, error?: string) =>
    receive({ data: { id: requests[index].id, result, error } })
  return { media, requests, reply }
}

it('keeps the Windows bridge out of browser builds', async () => {
  const {media, requests} = await setup(false)
  expect(media.desktopLocalMedia).toBe(false)
  expect(await media.pickLocalMedia('1')).toBeUndefined()
  expect(requests).toHaveLength(0)
})

it('matches concurrent native replies and restricts playback to granted URLs', async () => {
  const {media, requests, reply} = await setup(true)
  expect(media.desktopLocalMedia && media.desktopAudioExcerpt).toBe(true)
  const video = {localFileKey:crypto.randomUUID(),originalFilename:'课程.mp4',sizeBytes:6_000_000_000}
  const playback = media.openLocalMedia('1',video,'playback')
  const picker = media.pickLocalMedia('1')
  expect(requests.map(r=>r.action)).toEqual(['playback','pick'])
  reply(1,null)
  expect(await picker).toBeNull()
  const url = '/api/v1/desktop-media/' + crypto.randomUUID()
  reply(0,url)
  expect(await playback).toBe(url)
  const invalid = media.openLocalMedia('1',video,'find')
  reply(2,'file:///C:/docs/source.mp4')
  expect(await invalid).toBeUndefined()
  const relink = media.openLocalMedia('1',video,'relink')
  reply(3,null,'名称或大小不一致')
  await expect(relink).rejects.toThrow('名称或大小不一致')
})
