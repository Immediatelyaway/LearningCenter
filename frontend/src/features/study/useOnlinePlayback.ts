import { computed, onMounted, onBeforeUnmount, ref, watch, type Ref } from 'vue'
import type OnlineFrame from './OnlineFrame.vue'
import type { PlatformEvent } from './platformBridge'
import type { Video } from '../../types/model'

// Drive the same study-time sampler as local playback, using confirmed media
// events only. A bookmark, a frozen frame or a hidden tab is not playing time.
export function useOnlinePlayback(video:Ref<Video|undefined>, current:Ref<number>, duration:Ref<number>,
  playing:Ref<boolean>, rate:Ref<number>, volume:Ref<number>, save:()=>void, checkLoop:()=>void) {
  const frame=ref<InstanceType<typeof OnlineFrame>>()
  const openedAt=ref<number>()
  const synced=ref(false)
  const failed=ref('')
  const ended=ref(false)
  const key=ref(0)
  const clock=computed(()=>{
    if(!video.value?.online || video.value.localFileKey) return
    return Object.assign(new EventTarget(),{currentTime:0,playbackRate:1,ended:false,seeking:false,paused:true,readyState:0})
  })
  const open=computed(()=>openedAt.value!=null)
  function stop() {
    if (clock.value && !clock.value.paused) {
      clock.value.paused=true
      clock.value.dispatchEvent(new Event('pause'))
    }
    playing.value=false
  }
  function close() {
    if (!open.value) return
    stop()
    openedAt.value=undefined
    failed.value=''
    synced.value=false
    save()
  }
  function start() {
    if (!video.value?.online?.embedUrl) return
    failed.value=''
    synced.value=false
    stop()
    key.value++
    openedAt.value=ended.value?0:current.value
  }
  function receive(event:PlatformEvent) {
    const media=clock.value
    if (!media || !open.value) return
    if (event.ready) synced.value=true
    if (!synced.value) return
    const wasPlaying=playing.value
    if (event.volume!=null) volume.value=event.volume
    if (event.durationMs) duration.value=event.durationMs
    if (event.positionMs!=null) current.value=Math.min(event.positionMs,duration.value || Infinity)
    if (event.ended!=null) ended.value=event.ended
    if (event.playing!=null) playing.value=event.playing
    if (playing.value) ended.value=false
    media.currentTime=current.value/1000
    media.ended=ended.value
    media.paused=!playing.value
    if (event.rate) rate.value=event.rate
    if (event.rate && media.playbackRate!==event.rate) {
      media.playbackRate=event.rate
      media.dispatchEvent(new Event('ratechange'))
    }
    if (wasPlaying!==playing.value || event.ended) {
      media.dispatchEvent(new Event(event.ended?'ended':playing.value?'playing':'pause'))
      if (!playing.value) save()
    } else if (event.positionMs!=null) media.dispatchEvent(new Event('timeupdate'))
    if (playing.value && event.positionMs!=null) checkLoop()
  }
  function pause(){
    if (!open.value) return
    if (synced.value && frame.value?.pause()) save()
    else close()
  }
  function seek(ms:number) {
    ended.value=false
    return !open.value || !!frame.value?.seek(ms)
  }
  function toggle(){
    if (!open.value) start()
    else if (playing.value) pause()
    else if (synced.value) {
      if (ended.value) seek(0)
      frame.value?.play()
    }
  }
  function error(message:string){
    close()
    failed.value=message
  }
  function visibility(){ if (document.hidden) pause() }
  function reset(){
    openedAt.value=undefined
    ended.value=synced.value=false
    failed.value=''
  }
  watch(()=>video.value?.id,reset,{flush:'sync'})
  onMounted(()=>{
    window.addEventListener('lingua-tab-deactivated',pause)
    document.addEventListener('visibilitychange',visibility)
  })
  onBeforeUnmount(()=>{
    window.removeEventListener('lingua-tab-deactivated',pause)
    document.removeEventListener('visibilitychange',visibility)
  })
  return {frame,openedAt,key,open,clock,synced,ended,failed,start,close,receive,pause,seek,toggle,error}
}
