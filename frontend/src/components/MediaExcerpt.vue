<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { Headphones, Pause } from 'lucide-vue-next'
import { hasClip, clipEnd, resolveClip, type ClipSource } from './useMediaExcerpt'
import UiButton from './UiButton.vue'

// Previews are independent of the study player and never write playback progress.
const props=defineProps<{ source?:ClipSource; autoplay?:boolean; disabled?:boolean }>()
const emit=defineEmits<{start:[];done:[];failed:[message:string]}>()
const player=ref<HTMLVideoElement>()
const src=ref('')
const picture=ref(false)
const active=ref(false)
const waiting=ref(false)
const failure=ref('')
let request:AbortController|undefined
let timer:ReturnType<typeof setTimeout>|undefined
let from=0, to=0
let prepared=false
function clearTimer(){ clearTimeout(timer) }
function stop(){
  clearTimer()
  active.value=false
  player.value?.pause()
}
function finish(){
  stop()
  emit('done')
}
function fail(message='片段暂不可用，请检查来源文件。'){
  stop()
  waiting.value=false
  failure.value=message
  src.value=''
  picture.value=false
  emit('failed',message)
}
async function load(play:boolean){
  request?.abort()
  stop()
  const ctrl=request=new AbortController()
  src.value=''
  picture.value=prepared=false
  failure.value=''
  active.value=play
  waiting.value=true
  const source=props.source
  if (!source){ waiting.value=false; return }
  if (!hasClip(source))return fail('缺少有效的片段时间。')
  from=source.startMs!/1000
  try {
    const end=await clipEnd(source,ctrl.signal)
    if(ctrl.signal.aborted)return
    to=end/1000
    const url=source.url || await resolveClip(source.videoId!,ctrl.signal)
    if(ctrl.signal.aborted)return
    if(!url)return fail('请在原视频页面播放这段内容。')
    src.value=url
  } catch(e) {
    if(!ctrl.signal.aborted)fail(e instanceof Error?e.message:undefined)
  }
}
function prepare(){
  const el=player.value
  if(!el)return
  if(el.duration<=from)return fail('原句已超出视频时长。')
  if(Number.isFinite(el.duration))to=Math.min(to,el.duration)
  picture.value=el.videoWidth>0
  prepared=true
  el.currentTime=from
  if(!el.seeking)void ready()
}
async function ready(){
  const el=player.value
  if(!el || !prepared || el.seeking)return
  waiting.value=false
  if(!active.value || props.disabled)return
  try { await el.play() }
  catch(error) {
    if(el!==player.value || !active.value)return
    if(error instanceof DOMException && error.name==='NotAllowedError')stop()
    else fail()
  }
}
function toggle(){
  const el=player.value
  if(props.disabled)return
  if(active.value)return finish()
  emit('start')
  if(failure.value)return void load(true)
  active.value=true
  if(!el || !prepared || el.seeking)return
  el.currentTime=from
  if(!el.seeking)void ready()
}
function bound(){
  clearTimer()
  const el=player.value
  if(!el || el.paused)return
  if(!active.value){el.pause();return}
  const left=(to-el.currentTime)*1000/el.playbackRate
  if(left<=12)return finish()
  timer=setTimeout(bound,left)
}
function pause(){
  if(player.value?.ended || !player.value?.paused)return
  if(active.value && !player.value?.seeking)finish()
}
function hide(){ if(document.hidden && active.value)finish() }
function deactivate(){ if(active.value)finish() }
onMounted(()=>{
  document.addEventListener('visibilitychange',hide)
  window.addEventListener('lingua-tab-deactivated',deactivate)
})
watch([()=>props.source?.videoId,()=>props.source?.startMs,()=>props.source?.endMs,()=>props.source?.url,()=>props.source?.trackId,()=>props.source?.segmentId],
  ()=>load(!!props.autoplay),{immediate:true})
watch(()=>props.disabled,disabled=>{if(disabled)stop()})
onBeforeUnmount(()=>{
  request?.abort()
  stop()
  document.removeEventListener('visibilitychange',hide)
  window.removeEventListener('lingua-tab-deactivated',deactivate)
})
defineExpose({stop})
</script>
<template>
  <div class="media-excerpt">
    <video v-if="src" v-show="picture" ref="player" :key="src" :src="src" playsinline preload="auto"
      aria-label="原声片段" disablepictureinpicture :class="{interactive:!disabled}" @click="toggle"
      @loadedmetadata="prepare" @seeked="ready" @playing="bound" @timeupdate="bound"
      @waiting="clearTimer" @pause="pause" @ended="finish" @error="fail()" />
    <small v-if="failure" role="status">{{ failure }}</small>
    <div v-if="!autoplay || (!active && !failure)" class="excerpt-controls">
      <UiButton v-if="source" variant="ghost" :disabled="disabled" :aria-busy="waiting" @click="toggle">
        <component :is="active ? Pause : Headphones" :size="16" />
        {{ failure?'重试原声':active?'停止原声':'听原声' }}
      </UiButton>
      <slot v-else name="fallback"/>
      <slot/>
    </div>
  </div>
</template>
<style scoped>
.media-excerpt { width:100%; min-width:0; display:grid; grid-template-columns:minmax(0,1fr); justify-items:start; gap:8px }
video { display:block; width:100%; max-height:min(48dvh,410px); aspect-ratio:16/9; object-fit:contain; background:#090a0c; border-radius:10px }
.interactive { cursor:pointer }
small { color:var(--muted); overflow-wrap:anywhere }
.excerpt-controls { width:100%; min-width:0; display:flex; justify-content:space-between; align-items:center; flex-wrap:wrap; gap:8px }
.excerpt-controls:empty { display:none }
.excerpt-controls > .ui-button:first-child { margin-inline-start:-10px }
</style>
