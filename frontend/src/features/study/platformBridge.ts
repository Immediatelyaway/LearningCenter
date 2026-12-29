export interface PlatformEvent {
  ready?:boolean; positionMs?:number; durationMs?:number; playing?:boolean
  ended?:boolean; rate?:number; volume?:number; error?:string
}

// true means the command was sent. Playback state only comes from the player.
export interface PlatformBridge {
  play():boolean
  pause():boolean
  seek(ms:number):boolean
  rate(value:number):boolean
  volume(value:number):boolean
  destroy():void
}

const BILI='player.bilibili.com', DOUYIN='open.douyin.com'
const YOUTUBE='www.youtube-nocookie.com', VIMEO='player.vimeo.com'
const maxMs=604800000
const number=(n:unknown):n is number=>typeof n==='number' && Number.isFinite(n)
const validTime=(n:unknown):n is number=>number(n) && n>=0 && n<=maxMs
// The study progress endpoint only accepts this range, even if a site offers others.
const validRate=(n:unknown):n is number=>number(n) && n>=0.5 && n<=2

// Rebuild only official embed URLs and approved identity parameters. Never forward
// arbitrary query data (including redirect, API origin or tracking parameters).
function player(raw?:string|null) {
  if (!raw) return
  let url:URL
  try { url=new URL(raw) } catch { return }
  if (url.protocol!=='https:' || url.port || url.username || url.password) return
  const query=url.searchParams
  const clean=new URL(url.origin+url.pathname)
  const copy=(key:string,pattern:RegExp)=>{
    const value=query.get(key)
    if (!value || !pattern.test(value)) return false
    clean.searchParams.set(key,value)
    return true
  }
  switch (url.host) {
    case BILI:
      if (url.pathname!=='/player.html') return
      if (!copy('episodeId',/^[1-9]\d{0,17}$/) && !copy('bvid',/^BV[\da-zA-Z]{10}$/) && !copy('aid',/^[1-9]\d{0,18}$/)) return
      copy('p',/^[1-9]\d{0,4}$/)
      break
    case DOUYIN:
      if (url.pathname!=='/player/video' || !copy('vid',/^\d{10,22}$/)) return
      break
    case YOUTUBE:
      if (!/^\/embed\/[\w-]{11}$/.test(url.pathname)) return
      break
    case VIMEO:
      if (!/^\/video\/[1-9]\d{0,14}$/.test(url.pathname)) return
      if (query.has('h') && !copy('h',/^[a-fA-F\d]{10}$/)) return
      break
    default: return
  }
  return clean
}

export function platformSrc(embedUrl:string|null|undefined,startMs:number,autoplay=false) {
  const url=player(embedUrl)
  if (!url) return ''
  const at=validTime(startMs) ? Math.floor(startMs/1000) : 0
  const query=url.searchParams
  query.set('autoplay',autoplay?'1':'0')
  if (url.host===BILI) {
    query.set('danmaku','0')
    if (at) query.set('t',String(at))
  } else if (url.host===YOUTUBE) {
    query.set('playsinline','1')
    query.set('enablejsapi','1')
    if (/^https?:\/\//.test(window.location.origin)) query.set('origin',window.location.origin)
    if (at) query.set('start',String(at))
  } else if (url.host===VIMEO) {
    query.set('dnt','1')
    if (at) url.hash='t='+at+'s'
  }
  return url.href
}

type Payload=Record<string,unknown>
function record(input:unknown):input is Payload {
  return typeof input==='object' && !!input && !Array.isArray(input)
}

function youtube(data:Payload):PlatformEvent {
  const event:PlatformEvent={}
  if (data.event==='onError') return {error:'此视频暂时无法在内嵌播放器中播放。'}
  const delivery=data.event==='initialDelivery' || data.event==='infoDelivery'
  if (data.event==='onReady' || (delivery && record(data.info))) event.ready=true
  const info=delivery && record(data.info) ? data.info : {}
  const state=data.event==='onStateChange' ? data.info : info.playerState
  if (number(state) && [-1,0,1,2,3,5].includes(state)) {
    event.playing=state===1
    event.ended=state===0
  }
  // An unstarted/cued player reports 0 even when the URL requests a later start.
  if (number(info.currentTime) && state!==-1 && state!==5) event.positionMs=info.currentTime*1000
  if (info.muted===true) event.volume=0
  else if (number(info.volume)) event.volume=info.volume/100
  if (number(info.duration)) event.durationMs=info.duration*1000
  const rate=data.event==='onPlaybackRateChange' ? data.info : info.playbackRate
  if (number(rate)) event.rate=rate
  return event
}

function vimeo(data:Payload):PlatformEvent {
  const info=record(data.data) ? data.data : {}
  const event:PlatformEvent={}
  if (data.event==='ready' || data.method==='ping') event.ready=true
  if (data.event==='error' && (info.method==='ready' || info.name==='PrivacyError' || info.name==='PasswordError')) {
    return {error:'请在原站确认视频的观看权限。'}
  }
  if (data.event==='play' || data.event==='playing') { event.playing=true; event.ended=false }
  if (data.event==='pause' || data.event==='ended') { event.playing=false; event.ended=data.event==='ended' }
  if (data.method==='getPaused' && typeof data.value==='boolean') event.playing=!data.value
  if (number(info.volume)) event.volume=info.muted===true?0:info.volume
  if (number(info.seconds)) event.positionMs=info.seconds*1000
  const duration=data.method==='getDuration' ? data.value : info.duration
  if (number(duration)) event.durationMs=duration*1000
  const rate=data.method==='getPlaybackRate' ? data.value : info.playbackRate
  if (number(rate)) event.rate=rate
  return event
}

const inactive:PlatformBridge={play:()=>false,pause:()=>false,seek:()=>false,rate:()=>false,volume:()=>false,destroy(){}}
let sequence=0

/** Connect on iframe load. Never load third-party scripts into the app document. */
export function connectPlatform(frame:HTMLIFrameElement,notify:(event:PlatformEvent)=>void):PlatformBridge {
  const src=frame.src, url=player(src), child=frame.contentWindow
  if (!url || !child) return inactive
  const {origin}=url, target=child
  const yt=url.host===YOUTUBE, vm=url.host===VIMEO
  // Bilibili and Douyin provide no public browser time API. Only the Windows
  // player's own frame listener can report these events.
  if (!yt && !vm && !(window as Window & {chrome?:{webview?:unknown}}).chrome?.webview) return inactive
  const id=++sequence
  let ready=false, closed=false, attempts=0
  let timer:number|undefined
  function post(payload:Payload) {
    if (closed || frame.src!==src || frame.contentWindow!==target) return false
    try {
      target.postMessage(yt ? JSON.stringify({...payload,id,channel:'widget'}) : payload,origin)
      return true
    } catch { return false }
  }
  const command=(func:string,...args:unknown[])=>post({event:'command',func,args})
  function listen() {
    if (closed || ready) return
    post(yt ? {event:'listening'} : vm ? {method:'ping'} : {linguaPlayer:'v1',cmd:'hello'})
    if (++attempts<12 && !ready && !closed) timer=window.setTimeout(listen,400)
  }
  function receive(message:MessageEvent) {
    if (closed || message.origin!==origin || message.source!==target ||
        frame.src!==src || frame.contentWindow!==target) return
    let data:unknown=message.data
    if (typeof data==='string') {
      if (data.length>262144) return
      try { data=JSON.parse(data) } catch { return }
    }
    if (!record(data)) return
    if (yt && data.id!=null && data.id!==id && data.id!==String(id)) return
    const state=yt ? youtube(data) : vm ? vimeo(data)
      : data.linguaPlayer==='v1' && record(data.state) ? data.state : undefined
    if (!state) return
    const event:PlatformEvent={}
    if (state.ready===true && !ready) {
      ready=true
      window.clearTimeout(timer)
      event.ready=true
      if (yt) {
        for (const name of ['onStateChange','onPlaybackRateChange','onError']) command('addEventListener',name)
      } else if (vm) {
        for (const name of ['play','playing','pause','timeupdate','seeked','ended','playbackratechange','volumechange','error']) {
          post({method:'addEventListener',value:name})
        }
        for (const method of ['getDuration','getPaused','getPlaybackRate']) post({method})
      }
    }
    if (typeof state.error==='string' && state.error) {
      window.clearTimeout(timer)
      event.error=yt || vm ? state.error : '视频暂时无法播放。'
    }
    if (ready) {
      if (typeof state.playing==='boolean') event.playing=state.playing
      if (typeof state.ended==='boolean') event.ended=state.ended
      if (validTime(state.positionMs)) event.positionMs=Math.round(state.positionMs)
      if (validTime(state.durationMs) && state.durationMs>=1) event.durationMs=Math.round(state.durationMs)
      if (number(state.volume) && state.volume>=0 && state.volume<=1) event.volume=state.volume
      if (validRate(state.rate)) event.rate=state.rate
    }
    if (Object.keys(event).length) notify(event)
  }
  window.addEventListener('message',receive)
  listen()
  return {
    play:()=>ready && (yt ? command('playVideo') : vm ? post({method:'play'}) : post({linguaPlayer:'v1',cmd:'play'})),
    pause:()=>ready && (yt ? command('pauseVideo') : vm ? post({method:'pause'}) : post({linguaPlayer:'v1',cmd:'pause'})),
    seek:ms=>ready && validTime(ms) && (yt ? command('seekTo',ms/1000,true) : vm
      ? post({method:'setCurrentTime',value:ms/1000}) : post({linguaPlayer:'v1',cmd:'seek',value:ms})),
    volume(value) {
      if (!ready || !number(value) || value<0 || value>1) return false
      if (yt) {
        if(value>0) command('unMute')
        return command('setVolume',Math.round(value*100))
      }
      if(vm && value>0) post({method:'setMuted',value:false})
      return vm ? post({method:'setVolume',value}) : post({linguaPlayer:'v1',cmd:'volume',value})
    },
    rate:value=>ready && validRate(value) && (yt ? command('setPlaybackRate',value) : vm
      ? post({method:'setPlaybackRate',value}) : post({linguaPlayer:'v1',cmd:'rate',value})),
    destroy() {
      closed=true
      window.clearTimeout(timer)
      window.removeEventListener('message',receive)
    },
  }
}
