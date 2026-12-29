import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { connectPlatform, platformSrc, type PlatformEvent } from '../../src/features/study/platformBridge'

const bilibili='https://player.bilibili.com/player.html?bvid=BV1xx411c7mD&p=2'
const douyin='https://open.douyin.com/player/video?vid=7355012345678901256'
const youtube='https://www.youtube-nocookie.com/embed/abcdef01234'
const vimeo='https://player.vimeo.com/video/2345?h=abcd123456'

let events:EventTarget
beforeEach(()=>{
  vi.useFakeTimers()
  events=Object.assign(new EventTarget(),{location:{origin:'https://study.example'},setTimeout,clearTimeout})
  vi.stubGlobal('window',events)
})
afterEach(()=>{
  vi.useRealTimers()
  vi.unstubAllGlobals()
})

function setup(src:string) {
  const child={postMessage:vi.fn()}
  const frame={src,contentWindow:child}
  const received:PlatformEvent[]=[]
  const origin=new URL(src).origin
  const bridge=connectPlatform(frame as unknown as HTMLIFrameElement,state=>received.push(state))
  function send(data:unknown,from=origin,source:object=child) {
    events.dispatchEvent(Object.assign(new Event('message'),{source,origin:from,data}))
  }
  return {origin,bridge,frame,send,received,post:child.postMessage}
}

describe('platform embed URLs',()=>{
  it('keeps identity, strips other parameters and never forwards our page path',()=>{
    const bili=new URL(platformSrc(bilibili+'&token=secret&t=660',1925,true))
    expect(bili.search).toBe('?bvid=BV1xx411c7mD&p=2&autoplay=1&danmaku=0&t=1')
    expect(platformSrc(douyin+'&t=3',18000)).toBe(douyin+'&autoplay=0')
    expect(platformSrc(vimeo,34567)).toBe(vimeo+'&autoplay=0&dnt=1#t=34s')
    const yt=new URL(platformSrc(youtube+'?origin=https://other.example',3500,true))
    expect(Object.fromEntries(yt.searchParams)).toEqual({
      enablejsapi:'1',playsinline:'1',autoplay:'1',start:'3',origin:'https://study.example',
    })
  })
  it('rejects nonplayer URLs, malformed IDs and similar hosts',()=>{
    for (const url of [null,'not a URL',bilibili.replace('https:','http:'),douyin.replace('com/','com.example/'),
      vimeo.replace('video','admin'),youtube.replace('https://','https://user@'),youtube+'0',vimeo.replace('com/','com:8080/')]) {
      expect(platformSrc(url,0)).toBe('')
    }
  })
})

describe('platform messages',()=>{
  it('checks source, origin and handshake for YouTube and maps seconds to milliseconds',()=>{
    const {post,send,bridge,received,origin}=setup(youtube)
    const [listening,destination]=post.mock.calls[0]
    const {id}=JSON.parse(listening)
    expect(destination).toBe(origin)
    expect(bridge.play()).toBe(false)
    const ready={id,event:'onReady'}
    send(ready,'https://bad.example')
    send(ready,origin,{})
    send({...ready,id:id+1})
    send({linguaPlayer:'v1',state:{ready:true}})
    send('{bad json')
    expect(received).toEqual([])
    send(JSON.stringify({id,event:'initialDelivery',info:{playerState:-1,currentTime:0,duration:120}}))
    send(ready)
    send(JSON.stringify({id,event:'infoDelivery',info:{currentTime:23.4562,playbackRate:1.25,playerState:1}}))
    expect(received).toEqual([{ready:true,playing:false,ended:false,durationMs:120000},
      {playing:true,ended:false,positionMs:23456,rate:1.25}])
    expect(bridge.seek(3500)).toBe(true)
    expect(JSON.parse(post.mock.calls.at(-1)![0])).toMatchObject({event:'command',func:'seekTo',args:[3.5,true]})
    send({event:'onStateChange',info:0})
    expect(received.at(-1)).toEqual({playing:false,ended:true})
    bridge.destroy()
    expect(bridge.seek(500)).toBe(false)
    send({event:'onStateChange',info:1})
    expect(received.length).toBe(3)
  })
  it('subscribes once even when Vimeo responds to both ping and ready',()=>{
    const {post,send,bridge,received,origin}=setup(vimeo)
    expect(post).toHaveBeenCalledWith({method:'ping'},origin)
    send({method:'ping'})
    const count=post.mock.calls.length
    send({event:'ready'})
    vi.advanceTimersByTime(5000)
    expect(post).toHaveBeenCalledTimes(count)
    expect(post).toHaveBeenCalledWith({method:'addEventListener',value:'timeupdate'},origin)
    send({method:'getPaused',value:false})
    send({event:'timeupdate',data:{duration:88,seconds:32.123}})
    send({event:'pause',data:{seconds:33}})
    expect(received).toEqual([{ready:true},{playing:true},{durationMs:88000,positionMs:32123},
      {playing:false,ended:false,positionMs:33000}])
    expect(bridge.pause()).toBe(true)
    expect(bridge.seek(1234)).toBe(true)
    expect(bridge.rate(1.5)).toBe(true)
    expect(post).toHaveBeenCalledWith({method:'pause'},origin)
    expect(post).toHaveBeenCalledWith({method:'setCurrentTime',value:1.234},origin)
    expect(post).toHaveBeenCalledWith({method:'setPlaybackRate',value:1.5},origin)
    bridge.destroy()
  })
  it('keeps Bilibili and Douyin passive in a regular browser',()=>{
    for (const src of [bilibili,douyin]) {
      const {post,send,bridge,received}=setup(src)
      send({linguaPlayer:'v1',state:{ready:true,playing:true}})
      expect(received).toEqual([])
      expect(bridge.play()).toBe(false)
      expect(post).not.toHaveBeenCalled()
    }
  })
  it.each([bilibili,douyin])('limits WebView2 messages to the current frame and validated fields on %s',src=>{
    Object.assign(window,{chrome:{webview:{}}})
    const {post,send,bridge,received,origin,frame}=setup(src)
    vi.advanceTimersByTime(500)
    expect(post).toHaveBeenCalledTimes(2)
    expect(post).toHaveBeenCalledWith({linguaPlayer:'v1',cmd:'hello'},origin)
    send({event:'onReady'})
    send({linguaPlayer:'v1',state:{ready:true,positionMs:12345,playing:true,title:'ignored'}})
    send({linguaPlayer:'v1',state:{positionMs:NaN,durationMs:Infinity,rate:100,playing:'yes'}})
    expect(received).toEqual([{ready:true,positionMs:12345,playing:true}])
    expect(bridge.rate(0.25)).toBe(false)
    expect(bridge.rate(2.5)).toBe(false)
    expect(bridge.seek(-1)).toBe(false)
    expect(bridge.seek(13579)).toBe(true)
    expect(post).toHaveBeenCalledWith({linguaPlayer:'v1',cmd:'seek',value:13579},origin)
    frame.src=vimeo
    send({linguaPlayer:'v1',state:{playing:false}})
    expect(received.length).toBe(1)
    expect(bridge.pause()).toBe(false)
    bridge.destroy()
  })
  it('cancels retries on destruction or a terminal player error',()=>{
    const first=setup(youtube)
    first.bridge.destroy()
    const second=setup(vimeo)
    second.send({event:'error',data:{method:'ready',name:'PrivacyError'}})
    expect(second.received.at(-1)?.error).toBeTruthy()
    vi.advanceTimersByTime(5000)
    expect(first.post).toHaveBeenCalledTimes(1)
    expect(second.post).toHaveBeenCalledTimes(1)
    second.bridge.destroy()
  })
})
