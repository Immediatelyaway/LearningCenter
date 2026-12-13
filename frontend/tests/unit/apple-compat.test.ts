import { afterEach, expect, it, vi } from 'vitest'
import { uniqueId } from '../../src/app/uniqueId'
import { webcrypto } from 'node:crypto'

afterEach(() => vi.unstubAllGlobals())
it('generates valid UUIDs when an HTTP origin lacks randomUUID',()=>{
  vi.stubGlobal('crypto',{ getRandomValues:webcrypto.getRandomValues.bind(webcrypto) })
  const ids = new Set(Array.from({length:50},uniqueId))
  expect(ids.size).toBe(50)
  for(const id of ids) expect(id).toMatch(/^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/)
})

it('computes the same upload checksum without Web Crypto on a LAN origin',async()=>{
  const worker={ onmessage: vi.fn(), postMessage:vi.fn() }
  vi.stubGlobal('self',worker)
  vi.stubGlobal('crypto',{})
  await import('../../src/features/library/upload-hash.worker')
  await worker.onmessage({data:{id:7,blob:new Blob(['abc'])}})
  expect(worker.postMessage).toHaveBeenCalledWith({id:7,hex:'ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad'})
})
