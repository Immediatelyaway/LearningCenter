import { onBeforeUnmount, ref, watch, type Ref } from 'vue'
import { api } from '../../api/http'
import { desktopCover, desktopLocalMedia, openLocalMedia, readLocalCover } from '../../app/localMedia'
import { useSession } from '../../stores/session'
import type { Video } from '../../types/model'
import { readWaveform } from './waveform'

export type Playback = { url?: string; coverUrl?: string; downloadUrl?: string; waveform?: number[] }

export function useStudyMedia(video: Ref<Video | undefined>, stopListening: () => void) {
  const session = useSession()
  const playbackProblem = ref('')
  const retryPosition = ref<number>()
  let generation = 0
  const media = ref<Playback>()
  const locatingLocal = ref(false)
  const localHint = ref('')
  async function resolveLocalSource(action: 'playback' | 'find' | 'relink' | 'compatiblePlayback') {
    const resource = video.value
    const account = session.user?.id
    if (!resource?.localFileKey || !account || locatingLocal.value) return
    const request = generation
    locatingLocal.value = true
    localHint.value = action==='compatiblePlayback' ? '正在准备兼容副本，大型视频可能需要较长时间。'
      : action==='playback' && /\.mkv$/i.test(resource.originalFilename) ? '正在准备 MKV 播放…' : ''
    try {
      const url = await openLocalMedia(account,resource,action)
      if (request !== generation) return
      localHint.value = ''
      if (url && media.value) media.value={...media.value,url,waveform:undefined}
      else if (action==='find') localHint.value='未恢复链接。你可以手动选择源文件。'
      if (url && desktopCover && resource.mediaKind!=='AUDIO' && !resource.coverUrl && !media.value?.coverUrl) {
        void readLocalCover(account,resource.localFileKey,resource.sizeBytes).then(cover=>{
          if (request===generation && media.value?.url===url && !media.value.coverUrl) media.value.coverUrl=cover
        }).catch(()=>{ /* Leave playback independent of thumbnail decoding. */ })
      }
    } catch (error) {
      if (request === generation) localHint.value=error instanceof Error ? error.message : '无法打开本地文件。'
    } finally { if (request === generation) locatingLocal.value=false }
  }
  let temporarySource=''
  function releaseSource() {
    if (temporarySource) URL.revokeObjectURL(temporarySource)
    temporarySource=''
  }
  function chooseSource(input:HTMLInputElement) {
    const file=input.files?.[0]
    input.value=''
    const item=video.value
    if(!file || !media.value || !item?.localFileKey || desktopLocalMedia) return
    if(file.size!==Number(item.sizeBytes) || file.name.normalize()!==item.originalFilename.normalize()) {
      localHint.value='名称或大小不一致，请选择原文件「'+item.originalFilename+'」。'
      return
    }
    releaseSource()
    temporarySource=URL.createObjectURL(file)
    media.value={...media.value,url:temporarySource}
    localHint.value='已在当前页面关联，源文件不会上传。'
  }
  function playbackFailed(event:Event) {
    const element=event.currentTarget as HTMLMediaElement
    if (!element.isConnected || element.error?.code===1) return
    stopListening()
    if (video.value?.localFileKey && media.value) {
      const streaming = media.value.url?.endsWith('/index.m3u8')
      media.value={...media.value,url:undefined}
      if (streaming) { void resolveLocalSource('compatiblePlayback'); return }
      localHint.value='本机无法读取或播放此文件。请确认文件位置和媒体格式。'
    } else {
      playbackProblem.value=element.error?.code===2 ? '网络连接中断，请检查连接后重试。'
        : element.error?.code===3 ? '浏览器无法解码这段媒体，请尝试其他浏览器或转换格式。'
        : '当前播放器无法打开媒体。请检查登录状态，或换用其他浏览器。'
    }
  }
  function retryPlayback(element:HTMLMediaElement,position:number) {
    if (!playbackProblem.value) return
    retryPosition.value=position>0?position:undefined
    playbackProblem.value=''
    element.load()
    void element.play().catch((error:unknown)=>{
      if (element.isConnected && !element.error && !(error instanceof DOMException && error.name==='AbortError')) {
        playbackProblem.value='未能开始播放，请检查浏览器的媒体权限后重试。'
      }
    })
  }
  const waveformLoading = ref(false)
  const waveformError = ref('')
  const waveformAttempt = ref(0)
  watch([() => media.value, waveformAttempt], async ([playback,attempt], _, cleanup) => {
    const resource = video.value
    waveformError.value = ''
    waveformLoading.value = false
    if (!resource || resource.mediaKind!=='AUDIO' || !playback?.url || playback.waveform?.length) return
    const controller = new AbortController()
    cleanup(() => controller.abort())
    waveformLoading.value = true
    try {
      const saved = attempt && !resource.localFileKey
        ? (await api<Playback>('/videos/'+resource.id+'/playback',{signal:controller.signal})).waveform : undefined
      const peaks = saved?.length ? saved : await readWaveform(resource,playback.url,session.user?.id,controller.signal)
      if (!peaks.length) throw new Error('未能读取波形。')
      if (media.value===playback && !controller.signal.aborted) playback.waveform = peaks
    } catch (error) {
      if (!controller.signal.aborted) waveformError.value = error instanceof Error && /^[\u4e00-\u9fff]/.test(error.message)
        ? error.message : '暂时无法读取波形，仍可拖动定位。'
    } finally {
      if (!controller.signal.aborted) waveformLoading.value = false
    }
  })

  function resetSource() {
    ++generation
    playbackProblem.value=''
    retryPosition.value=undefined
    localHint.value = ''
    locatingLocal.value = false
    releaseSource()
    media.value = undefined
    waveformAttempt.value = 0
  }

  onBeforeUnmount(resetSource)
  return {
    media, localHint, locatingLocal, resolveLocalSource, chooseSource, playbackFailed, playbackProblem, retryPosition, retryPlayback,
    waveformLoading, waveformError, waveformAttempt, resetSource,
  }
}
