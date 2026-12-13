import { createPinia, setActivePinia } from 'pinia'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { useLibrary } from '../../src/stores/library'

const { session, request } = vi.hoisted(()=>({session:{user:{id:'1'}}, request:vi.fn()}))
vi.mock('../../src/api/http',()=>({api:request}))
vi.mock('../../src/stores/session',()=>({useSession:()=>session}))

const files = Array.from({length:200},(_,index)=>({
  index, key:String(index), filename:index+'.mp4', sizeBytes:5_000_000_000,
}))

describe('local file batches',()=>{
  beforeEach(()=>{
    setActivePinia(createPinia())
    session.user = {id:'1'}
    request.mockReset()
  })
  afterEach(()=>vi.unstubAllGlobals())

  it('reads desktop documents as files and keeps only references to media',async()=>{
    const text = '{"台词":"你好"}'
    const postMessage = vi.fn().mockResolvedValue({
      media:[files[0]], skipped:1,
      documents:[{name:'第一课.json',type:'application/json',index:1,base64:Buffer.from(text).toString('base64')}],
    })
    vi.stubGlobal('window',Object.assign(new EventTarget(),{webkit:{messageHandlers:{linguaLocalFiles:{postMessage}}}}))
    const {readDesktopFiles,onDesktopFilePaste} = await import('../../src/app/localMedia')
    const receive = vi.fn().mockReturnValue(true)
    const stop = onDesktopFilePaste(receive)
    const paste = () => window.dispatchEvent(new CustomEvent('lingua-desktop-files',{detail:{token:'t'},cancelable:true}))
    expect(paste()).toBe(false)
    stop()
    expect(paste()).toBe(true)
    expect(receive).toHaveBeenCalledExactlyOnceWith('t')
    const batch = await readDesktopFiles('1','t')
    expect(postMessage).toHaveBeenCalledWith({account:'1',action:'paste',token:'t'})
    expect(batch.media).toEqual([files[0]])
    expect(batch.skipped).toBe(1)
    expect(batch.documents[0]).toMatchObject({name:'第一课.json',type:'application/json',index:1})
    expect(await batch.documents[0].text()).toBe(text)
  })

  it('bounds parallel links, preserves ordering, and records only the failed files for retry',async()=>{
    let active = 0, peak = 0
    request.mockImplementation(async (_url,{body})=>{
      active++
      peak = Math.max(active,peak)
      if (body.key==='0') await new Promise(resolve=>setTimeout(resolve,4))
      active--
      if (body.key==='10') throw new Error('文件不可用')
      return {id:body.key}
    })
    const library = useLibrary()
    const result = await library.linkLocalFiles(files,'17')
    expect(peak).toBeLessThanOrEqual(4)
    expect(request).toHaveBeenCalledTimes(files.length)
    expect(request.mock.calls[0]).toEqual(['/library/local-files',{method:'POST',body:{
      key:'0',folderId:'17',filename:'0.mp4',sizeBytes:5_000_000_000,durationMs:undefined,
    }}])
    expect(result.linked.map(video=>video.id)).toEqual(files.filter(file=>file.index!==10).map(file=>file.key))
    expect(result.failures.map(item=>item.file)).toEqual([files[10]])
    expect(library.version).toBe(1)
  })

  it('stops scheduling immediately when the account changes',async()=>{
    request.mockImplementationOnce(async ()=>{ session.user = {id:'2'} })
    await expect(useLibrary().linkLocalFiles(files,'17')).rejects.toThrow('学习空间已切换')
    expect(request).toHaveBeenCalledTimes(1)
  })
})
