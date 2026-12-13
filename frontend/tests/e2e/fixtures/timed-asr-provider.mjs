import { createServer } from 'node:http'
const write = (response, status, body) => response.writeHead(status, { 'Content-Type':'application/json' }).end(JSON.stringify(body))
createServer(async (request, response) => {
  if (request.method !== 'POST' || request.url !== '/v1/audio/transcriptions' ||
      request.headers.authorization !== 'Bearer audio-fixture-only') return write(response, 403, {})
  const buffers = []
  for await (const data of request) buffers.push(data)
  const body = Buffer.concat(buffers)
  const raw = body.toString('latin1')
  const riff = body.indexOf('RIFF')
  if (riff < 0 || !raw.includes('timed-audio-model') || !raw.includes('verbose_json') ||
      !raw.includes('timestamp_granularities[]') || body.readUInt32LE(riff + 24) !== 16000) {
    return write(response, 422, {})
  }
  const data = body.indexOf('data', riff + 12)
  const bytes = body.readUInt32LE(data + 4)
  if (raw.includes('connection-test.wav') && bytes === 32000) return write(response, 200, { segments:[] })
  if (raw.includes('filename="audio.wav"') && bytes === 64000) {
    return write(response, 200, { segments:[{start:0.25,end:1.5,text:'Timed model fixture caption.'}] })
  }
  return write(response, 422, {})
}).listen(18181, '0.0.0.0')
