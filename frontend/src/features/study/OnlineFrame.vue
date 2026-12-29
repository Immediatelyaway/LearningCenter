<script setup lang="ts">
import { onBeforeUnmount, ref, watch } from 'vue'
import type { OnlineVideo } from '../../types/model'
import { connectPlatform, platformSrc, type PlatformBridge, type PlatformEvent } from './platformBridge'

const props=defineProps<{source:OnlineVideo; title:string; startMs:number; endMs?:number; initialRate?:number}>()
const emit=defineEmits<{state:[event:PlatformEvent]; ended:[]; error:[message:string]; fallback:[]}>()
const frame=ref<HTMLIFrameElement>()
const url=ref('')
let bridge:PlatformBridge|undefined
let ready=false, finished=false, pending:number|undefined, waitUntil=0
let timeout:number|undefined
const delayed=()=>{ clearTimeout(timeout); timeout=window.setTimeout(()=>{if(!ready) emit('fallback')},7500) }
function unload(){
  clearTimeout(timeout)
  bridge?.destroy()
  bridge=undefined
  ready=false
}
function load(ms:number) {
  unload()
  finished=false
  pending=ms
  url.value=platformSrc(props.source.embedUrl,ms,true)
  if (!url.value) emit('error','此链接需要在原站打开。')
  else delayed()
}
function seek(ms:number) {
  if (ready && bridge?.seek(ms)) {
    pending=ms
    waitUntil=performance.now()+1800
    return true
  }
  if (props.source.platform==='抖音') {
    pending=ms
    return false
  }
  const next=platformSrc(props.source.embedUrl,ms,true)
  if (url.value!==next) load(ms)
  else pending=ms
  return true
}
function receive(update:PlatformEvent) {
  if (finished) return
  if (update.error) {
    clearTimeout(timeout)
    emit('error',update.error)
    return
  }
  if (update.ready) {
    clearTimeout(timeout)
    ready=true
    if (pending && (update.positionMs==null || Math.abs(update.positionMs-pending)>180)) {
      seek(pending)
    } else pending=undefined
    if (props.initialRate && props.initialRate!==1) bridge?.rate(props.initialRate)
  }
  if (update.positionMs!=null && pending!=null) {
    // Some players announce a stale position while a seek is in flight.
    if (Math.abs(update.positionMs-pending)>700 && performance.now()<waitUntil) {
      delete update.positionMs
      delete update.ended
    } else pending=undefined
  }
  if (props.endMs!=null && (update.ended || (update.positionMs!=null && update.positionMs>=props.endMs))) {
    finished=true
    bridge?.pause()
    emit('ended')
    return
  }
  emit('state',update)
}
function connect(){
  if (!frame.value) return
  bridge?.destroy()
  bridge=connectPlatform(frame.value,receive)
}
watch([()=>props.source.embedUrl,()=>props.startMs],()=>load(props.startMs),{immediate:true})
onBeforeUnmount(unload)
defineExpose({seek,volume:(n:number)=>bridge?.volume(n),play:()=>bridge?.play(),pause:()=>bridge?.pause(),rate:(n:number)=>bridge?.rate(n)})
</script>
<template>
  <iframe v-if="url" ref="frame" :key="url" :src="url" class="online-frame" :title="title+' · '+source.platform"
    sandbox="allow-scripts allow-same-origin allow-presentation" allow="autoplay; fullscreen; picture-in-picture; encrypted-media"
    allowfullscreen referrerpolicy="strict-origin-when-cross-origin" @load="connect" />
</template>
<style scoped>
.online-frame {display:block;width:100%;height:100%;border:0}
</style>
