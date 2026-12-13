import assert from 'node:assert/strict'
import { spawnSync } from 'node:child_process'
import { createHash, randomBytes } from 'node:crypto'
import { mkdtemp, readFile, rm } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { setTimeout as delay } from 'node:timers/promises'

const origin = new URL(process.argv[2] ?? 'http://127.0.0.1:8080')
const run = randomBytes(5).toString('hex')
const password = 'Workspace test password only'
const json = { 'Content-Type': 'application/json' }

class Session {
  cookies = new Map()
  token = null

  async fetch(path, method = 'GET', body, additional = {}, signal) {
    const tokenHeader = this.token && !['GET', 'HEAD'].includes(method)
      ? { [this.token.headerName]: this.token.token }
      : {}
    const cookie = [...this.cookies.values()].join('; ')
    const response = await fetch(new URL(path, origin), {
      method, body, headers: { Cookie: cookie, ...tokenHeader, ...additional }, signal
    })
    for (const entry of response.headers.getSetCookie()) {
      const value = entry.split(';')[0]
      this.cookies.set(value.split('=')[0], value)
    }
    return response
  }

  async refreshToken() {
    this.token = await this.api('/auth/csrf')
  }

  async api(path, method = 'GET', payload, expected = 200, headers = {}) {
    const multipart = payload instanceof FormData
    const body = payload == null || multipart ? payload : JSON.stringify(payload)
    const response = await this.fetch('/api/v1' + path, method, body, {
      ...(!multipart && body != null ? json : {}), ...headers
    })
    const content = await response.text()
    assert.equal(response.status, expected, `${method} ${path}: ${content}`)
    if (!content) return undefined
    const value = JSON.parse(content)
    return expected < 300 ? value.data : value
  }
}

async function account(session, role) {
  const username = `qa-${role}-${run}`
  await session.refreshToken()
  assert.equal((await session.api('/auth/register', 'POST', {
    username, email: username + '@example.test', password
  }, 201)).username, username)
  await session.refreshToken()
  return username
}

async function taskState(session, id, expected) {
  for (let attempt = 0; attempt < 150; attempt++) {
    const state = await session.api('/tasks/' + id)
    if (state.status === expected) return state
    if (['SUCCEEDED', 'FAILED', 'CANCELLED'].includes(state.status)) {
      assert.fail(`Task ${id} stopped as ${state.status}: ${state.errorMessage ?? ''}`)
    }
    await delay(200)
  }
  assert.fail(`Timed out waiting for task ${id} to reach ${expected}`)
}

async function upload(session, bytes, folderId, filename) {
  const fingerprint = createHash('sha256').update(bytes).digest('hex')
  const start = await session.api('/uploads', 'POST', { folderId, filename, sizeBytes: bytes.length, fingerprint }, 201)
  const id = start.uploadId
  assert.equal((await session.api('/uploads/' + id)).expectedSize, bytes.length)
  for (let startByte = 0; startByte < bytes.length; startByte += start.chunkSize) {
    const part = bytes.subarray(startByte, startByte + start.chunkSize)
    const number = startByte / start.chunkSize
    const endpoint = `/api/v1/uploads/${id}/parts/${number}`
    const headers = { 'Content-Type': 'application/octet-stream', 'X-Chunk-SHA256': createHash('sha256').update(part).digest('hex') }
    for (let repeat = 0; repeat < 2; repeat++) {
      const accepted = await session.fetch(endpoint, 'PUT', part, headers)
      assert.equal(accepted.status, 200, await accepted.text())
    }
  }
  assert.equal((await session.api('/uploads/' + id)).confirmedBytes, bytes.length)
  const complete = await session.api('/uploads/' + id + '/complete', 'POST', null, 202)
  assert.equal((await session.api('/uploads/' + id + '/complete', 'POST', null, 202)).taskId, complete.taskId)
  return complete
}

const sample = `1
00:00:00,500 --> 00:00:01,800
A significant result.
一个显著的结果。

2
00:00:02,000 --> 00:00:03,700
Let's take a closer look.
让我们仔细看一看。
`

function subtitle(file = new Blob([sample]), name = 'lesson.srt') {
  const form = new FormData()
  form.append('file', file, name)
  form.append('mode', 'BILINGUAL_LEARNING_FIRST')
  form.append('nativeLanguage', 'zh-CN')
  form.append('learningLanguage', 'en')
  return form
}

async function collectUntil(session, task, terminalType, after) {
  const controller = new AbortController()
  const timer = setTimeout(() => controller.abort(), 12000)
  const events = []
  try {
    const response = await session.fetch(`/api/v1/tasks/${task}/events`, 'GET', undefined,
      { Accept: 'text/event-stream', ...(after ? { 'Last-Event-ID': after } : {}) }, controller.signal)
    assert.equal(response.status, 200)
    let pending = ''
    const decoder = new TextDecoder()
    for await (const chunk of response.body) {
      pending += decoder.decode(chunk, { stream: true }).replaceAll('\r', '')
      let split
      while ((split = pending.indexOf('\n\n')) >= 0) {
        const frame = pending.slice(0, split)
        pending = pending.slice(split + 2)
        const data = frame.split('\n').find(line => line.startsWith('data:'))
        if (!data) continue
        const event = JSON.parse(data.slice(5))
        events.push(event)
        if (terminalType.includes(event.type)) return events
      }
    }
    assert.fail('SSE ended before receiving expected event')
  } finally {
    controller.abort()
    clearTimeout(timer)
  }
}

const temporary = await mkdtemp(join(tmpdir(), 'lingua-acceptance-'))
try {
  const videoPath = join(temporary, 'lesson.mp4')
  const ffmpeg = spawnSync('ffmpeg', ['-v', 'error', '-f', 'lavfi', '-i', 'testsrc2=s=256x144:r=24',
    '-f', 'lavfi', '-i', 'sine=frequency=440:sample_rate=44100', '-t', '4',
    '-c:v', 'libx264', '-pix_fmt', 'yuv420p', '-c:a', 'aac', '-movflags', '+faststart', videoPath])
  assert.equal(ffmpeg.status, 0, ffmpeg.error?.message ?? ffmpeg.stderr?.toString())
  const bytes = await readFile(videoPath)

  const a = new Session()
  const b = new Session()
  assert.equal((await a.api('/users/me', 'GET', null, 401)).code, 'AUTH_REQUIRED')
  const username = await account(a, 'a')
  await account(b, 'b')
  await a.api('/users/me', 'PATCH', { nickname: '验收用户' })
  await a.api('/users/me/preferences', 'PATCH', { theme: 'dark', layout: { ratio: 0.65 }, layoutVersion: 1 })
  await a.api('/auth/logout', 'POST', null, 204)
  await a.refreshToken()
  assert.equal((await a.api('/auth/login', 'POST', { identifier: username, password })).nickname, '验收用户')
  await a.refreshToken()
  assert.equal((await a.api('/users/me/preferences')).theme, 'dark')
  console.log('PASS accounts, Redis sessions, profile and preferences')

  const folders = []
  for (let index = 0; index < 3; index++) folders.push(await a.api('/folders', 'POST', {
    name: `课程 ${index + 1}`, parentId: folders.at(-1)?.id
  }, 201))
  await a.api('/folders/' + folders[0].id, 'PATCH', { parentId: folders[2].id }, 400)
  const fixture = []
  for (let index = 0; index < 3; index++) {
    const uploaded = await upload(a, bytes, folders[index].id, `Lesson ${index + 1}.mp4`)
    await taskState(a, uploaded.taskId, 'SUCCEEDED')
    const video = uploaded.videoId
    const playback = await a.api('/videos/' + video + '/playback')
    assert.ok(playback.coverUrl)
    assert.ok(playback.durationMs >= 3700)
    const range = await a.fetch(playback.url, 'GET', undefined, { Range: 'bytes=0-31' })
    assert.equal(range.status, 206)
    assert.equal((await range.arrayBuffer()).byteLength, 32)
    const preview = await a.api('/videos/' + video + '/subtitles/import-preview', 'POST', subtitle())
    assert.deepEqual(preview.errors, [])
    const track = await a.api('/videos/' + video + '/subtitles/import', 'POST', subtitle(), 201)
    const segments = (await a.api('/subtitle-tracks/' + track.id + '/segments')).items
    assert.equal(segments[0].nativeText, '一个显著的结果。')
    fixture.push({ video, track, segments, playback })
    await b.api('/videos/' + video, 'GET', null, 404)
    assert.equal((await b.fetch(playback.url)).status, 404)
    await b.api('/subtitle-tracks/' + track.id + '/segments', 'GET', null, 404)
  }
  assert.ok((await a.api('/tasks')).items.every(task => task.type !== 'AI_RECOGNITION'))
  console.log('PASS directory cycle protection, duplicate chunks, media, byte range and data isolation')

  const { video, track, segments } = fixture[0]
  await a.api('/videos/' + video + '/study-progress', 'PUT', { positionMs: 2100, playbackRate: 1.25, volume: 0.6, activeTrackId: track.id })
  assert.equal((await a.api('/videos/' + video + '/study-progress')).positionMs, 2100)
  const hit = await a.api('/library/subtitle-search', 'POST', { q: 'significant result', folderId: folders[0].id })
  assert.equal(new Set(hit.items.map(item => item.videoId)).size, 3)
  const translated = await a.api('/library/subtitle-search', 'POST', { q: '显著的结果' })
  assert.equal(translated.total, 3)
  const exported = await a.fetch('/api/v1/subtitle-tracks/' + track.id + '/export?format=JSON')
  assert.equal(exported.status, 200)
  const original = await exported.json()
  const imported = await a.api('/videos/' + video + '/subtitles/import', 'POST',
    subtitle(new Blob([JSON.stringify(original)]), 'roundtrip.json'), 201)
  const roundTrip = (await a.api('/subtitle-tracks/' + imported.id + '/segments')).items
  assert.deepEqual(roundTrip.map(({startMs, endMs, learningText, nativeText}) => [startMs, endMs, learningText, nativeText]),
    segments.map(({startMs, endMs, learningText, nativeText}) => [startMs, endMs, learningText, nativeText]))
  assert.equal((await a.api('/library/subtitle-search', 'POST', { q: 'significant result' })).total, 3)
  await a.api('/videos/' + video + '/corpus-track', 'PUT', { trackId: imported.id }, 204)
  assert.equal((await a.api('/library/subtitle-search', 'POST', { q: 'significant result' })).total, 3)
  const matches = await a.api('/dictionary/search?q=significant')
  const entry = matches.items.find(item => item.lemma === 'significant')
  const word = { lemma: 'significant', language: 'en', entryId: entry?.id, context: {
    videoId: video, trackId: track.id, segmentId: segments[0].id
  } }
  const saved = await a.api('/wordbook', 'POST', word)
  assert.equal((await a.api('/wordbook', 'POST', word)).id, saved.id)
  await a.api('/videos/' + video, 'DELETE', null, 204)
  assert.equal((await a.api('/library/subtitle-search', 'POST', { q: 'significant result' })).total, 2)
  assert.equal((await a.api('/wordbook/' + saved.id)).contexts[0].learningText, 'A significant result.')
  await a.api('/trash/restore', 'POST', { items: [{ type: 'video', id: video }] }, 204)
  console.log('PASS bilingual import/export, persistence, 3-video search, track selection, favorites and trash')

  const provider = await a.api('/ai/providers', 'POST', { name: '验收供应商', providerType: 'CUSTOM',
    apiProtocol: 'OPENAI_COMPATIBLE', baseUrl: 'https://api.example.test/v1', apiKey: 'fixture-secret-not-a-real-key' }, 201)
  assert.equal(provider.hasApiKey, true)
  assert.ok(!JSON.stringify(await a.api('/ai/providers')).includes('fixture-secret'))
  await b.api('/ai/providers/' + provider.id, 'GET', null, 404)
  const model = await a.api(`/ai/providers/${provider.id}/models`, 'POST',
    { modelIdentifier: 'test-text', capabilities: ['TEXT'] }, 201)
  assert.equal((await a.api('/ai/model-bindings', 'PUT', { TRANSLATION: model.id })).TRANSLATION, model.id)
  console.log('PASS persisted AI providers, secret masking, model capability bindings')

  const caps = await a.api('/ai/recognition-capabilities')
  assert.ok(caps.testEngineEnabled, 'Enable AI_TEST_ENGINE in the test instance')
  const endpoint = '/videos/' + video + '/recognitions'
  const unconfirmed = { nativeLanguage: 'zh-CN', learningLanguage: 'en', mode: 'ASR_OCR', startMs: 0, options: { engine: 'TEST' } }
  await a.api(endpoint, 'POST', unconfirmed, 409, { 'Idempotency-Key': 'confirm-imported-' + run })
  const [current] = await a.api('/videos/' + video + '/subtitle-tracks')
  assert.equal(current.id, imported.id)
  const request = { ...unconfirmed, options: { ...unconfirmed.options,
    replaceTrackId: current.id, replaceRevision: String(current.revision) } }
  const headers = { 'Idempotency-Key': 'test-' + run }
  const created = await a.api(endpoint, 'POST', request, 202, headers)
  assert.equal((await a.api(endpoint, 'POST', request, 202, headers)).taskId, created.taskId)
  await a.api(endpoint, 'POST', { ...request, nativeLanguage: 'fr' }, 409, headers)
  assert.equal((await b.fetch(`/api/v1/tasks/${created.taskId}/events`, 'GET', undefined, { Accept: 'text/event-stream' })).status, 404)
  const initial = await collectUntil(a, created.taskId, ['SEGMENT_UPSERT'])
  const last = initial.at(-1).eventId
  const replay = await collectUntil(a, created.taskId, ['TASK_SUCCEEDED'], last)
  assert.ok(replay.every(event => Number(event.eventId) > Number(last)))
  assert.ok(replay.some(event => event.type === 'SEGMENT_UPSERT' && event.payload.status === 'final'))
  const recognized = (await a.api('/subtitle-tracks/' + created.trackId + '/segments')).items
  assert.equal(new Set(recognized.map(item => item.id)).size, 3)
  assert.ok(recognized.every(item => item.status === 'final'))
  assert.equal((await a.api('/videos/' + video + '/subtitle-tracks')).find(item => item.id === created.trackId).status, 'READY')
  await a.api(endpoint, 'POST', unconfirmed, 409, { 'Idempotency-Key': 'confirm-' + run })
  const automatic = (await a.api('/videos/' + video + '/subtitle-tracks')).find(item => item.id === created.trackId)
  const second = await a.api(endpoint, 'POST', { ...request, options: { ...request.options,
    replaceTrackId: automatic.id, replaceRevision: String(automatic.revision) } }, 202, { 'Idempotency-Key': 'cancel-' + run })
  assert.equal(second.trackId, created.trackId)
  await a.api('/tasks/' + second.taskId + '/cancel', 'POST')
  await taskState(a, second.taskId, 'CANCELLED')
  await a.api('/tasks/' + second.taskId + '/retry', 'POST')
  await taskState(a, second.taskId, 'SUCCEEDED')
  console.log('PASS background recognition, explicit test source, SSE resume, idempotency, cancellation and retry')
} finally {
  await rm(temporary, { recursive: true, force: true })
}
