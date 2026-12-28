<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { Mic, Square, Trash2, Volume2 } from 'lucide-vue-next'
import MediaExcerpt from '../../../components/MediaExcerpt.vue'
import { hasClip, type ClipSource } from '../../../components/useMediaExcerpt'
import UiDialog from '../../../components/UiDialog.vue'
import UiButton from '../../../components/UiButton.vue'
import { api, errorText } from '../../../api/http'
import { speak } from '../../vocabulary/speech'
import { compareSpeech, convertRecording } from './alignment'
import { useRecording } from './useRecording'

const props=defineProps<{text:string; translation:string; source?:ClipSource}>()
const emit=defineEmits<{close:[]}>()
const {supported,recording,take,url,unavailable,elapsed,pending,busy,record,stop,discard}=useRecording()
const clip=ref<InstanceType<typeof MediaExcerpt>>()
const playback=ref<HTMLAudioElement>()
const processing=ref(false)
const failure=ref('')
const transcript=ref('')
const result=ref<ReturnType<typeof compareSpeech>>()
const caps=ref<{available:boolean;onDevice:boolean}>()
const localService=['127.0.0.1','localhost','[::1]'].includes(location.hostname)
const lifetime=new AbortController()
let listen:AbortController|undefined
let assessment:AbortController|undefined
const statuses={correct:'相符',missed:'可能漏读',extra:'额外识别',different:'识别不同'}
const differences=computed(()=>result.value?.diff.filter(d=>d.state!=='correct') || [])
const availableEnglish=computed(()=>/[a-z]/i.test(props.text) && !/[\u4e00-\u9fff]{3,}/.test(props.text))
const convertible=typeof OfflineAudioContext!=='undefined'
void api<{available:boolean;onDevice:boolean}>('/speaking/capabilities',{signal:lifetime.signal})
  .then(info=>caps.value=info).catch(()=>{ caps.value={available:false,onDevice:false} })

function pauseSource() {
  clip.value?.stop()
  listen?.abort()
}
async function sample() {
  playback.value?.pause()
  listen?.abort()
  listen=new AbortController()
  try { await speak(props.text,'en',undefined,'US',listen.signal) }
  catch (e) { if (!lifetime.signal.aborted) failure.value=errorText(e) }
}
function begin() {
  playback.value?.pause()
  pauseSource()
  failure.value=''
  void record()
}
watch(take,()=>{ transcript.value=''; result.value=undefined; failure.value='' })
async function assess() {
  const source=take.value
  if (!source || processing.value || busy.value) return
  processing.value=true
  failure.value=''
  const request=assessment=new AbortController()
  const timeout=window.setTimeout(()=>request.abort(),55000)
  try {
    const wav=await convertRecording(source)
    request.signal.throwIfAborted()
    if (source!==take.value) return
    const data=await api<{text:string}>('/speaking/assess',{method:'POST',body:wav,signal:request.signal})
    if (request.signal.aborted || source!==take.value) return
    transcript.value=data.text
    result.value=compareSpeech(props.text,data.text)
  } catch(e) {
    if (!lifetime.signal.aborted) failure.value=request.signal.aborted?'对照超时，录音仍可回放。':errorText(e)
  } finally { clearTimeout(timeout); processing.value=false }
}
onBeforeUnmount(()=>{
  lifetime.abort()
  assessment?.abort()
  listen?.abort()
  playback.value?.pause()
})
</script>
<template>
  <UiDialog :model-value="true" title="台词跟读" size="lg" @update:model-value="!$event && emit('close')">
    <div class="shadowing">
      <section class="original">
        <p lang="en">{{ text }}</p>
        <span v-if="translation">{{ translation }}</span>
      </section>
      <MediaExcerpt ref="clip" :source="hasClip(source)?source:undefined" :disabled="busy" @start="playback?.pause()">
        <template #fallback>
          <UiButton variant="ghost" :disabled="busy" @click="sample"><Volume2 :size="17" /> 朗读示范</UiButton>
        </template>
        <div v-if="supported" class="actions">
          <UiButton v-if="recording" variant="danger" @click="stop"><Square :size="16" /> 停止录音 · {{ Math.floor(elapsed) }} 秒</UiButton>
          <UiButton v-else variant="primary" :disabled="busy||processing" title="录音最长 45 秒，关闭后清除" @click="begin">
            <Mic :size="16" /> {{ pending?'等待麦克风授权…':take?'重新录音':'开始录音' }}
          </UiButton>
          <small v-if="recording || take">{{ recording?'最长 45 秒':'关闭后清除本次录音。' }}</small>
        </div>
      </MediaExcerpt>
      <div v-if="supported && (recording || take)" class="recorder">
        <progress v-if="recording" aria-label="录音时长" :value="elapsed" max="45" />
        <template v-if="take && !busy">
          <div class="recorded">
            <audio controls ref="playback" :src="url" aria-label="我的跟读录音" @play="pauseSource" />
            <UiButton variant="icon" title="清除录音" aria-label="清除录音" :disabled="processing" @click="discard"><Trash2 :size="17" /></UiButton>
          </div>
          <div v-if="caps?.available && availableEnglish && convertible" class="actions">
            <UiButton v-if="!result" :disabled="processing" @click="assess">{{ processing?'正在识别…':'对照台词' }}</UiButton>
            <small v-if="caps.onDevice">{{ localService?'在这台设备上识别。':'点击对照会把本次录音发送到提供映语服务的电脑上识别。' }}</small>
            <small v-else>点击对照会把本次录音发送到映语服务及其配置的 Whisper 识别服务。</small>
          </div>
        </template>
      </div>
      <div v-if="!supported" class="muted" role="status">
        当前环境无法录音，可在桌面版或 HTTPS 网页跟读。
      </div>
      <p v-if="unavailable || failure" role="alert" class="error-text">{{ unavailable || failure }}</p>
      <section v-if="result && !busy" class="comparison" aria-live="polite">
        <strong>对上 {{ result.matched }} / {{ result.count }} 个词{{ result.extra?'，另有 '+result.extra+' 个额外识别词':'' }}</strong>
        <p lang="en">{{ transcript }}</p>
        <div v-if="differences.length" class="changes">
          <span v-for="(d,i) in differences" :key="i">{{ statuses[d.state] }} · {{ d.expected || d.heard }}{{ d.state==='different'?' → '+d.heard:'' }}</span>
        </div>
        <small>按识别文本对照，合并了部分常用缩写。识别可能有误，结果不代表发音得分。</small>
      </section>
    </div>
  </UiDialog>
</template>
<style scoped>
.shadowing,.recorder,.comparison { display:grid; grid-template-columns:minmax(0,1fr); gap:16px; overflow-wrap:anywhere; min-width:0 }
.shadowing>* { min-width:0 }
.original { display:grid; grid-template-columns:minmax(0,1fr); justify-items:start; gap:10px }
.original p { font-size:1.16rem; line-height:1.55; font-weight:600 }
.original span,small { color:var(--muted); line-height:1.55 }

.actions,.changes { display:flex; min-width:0; max-width:100%; flex-wrap:wrap; align-items:center; gap:10px }
.recorder .actions small { flex:1 1 165px }
.recorded { display:grid; min-width:0; grid-template-columns:minmax(0,1fr) auto; gap:8px; align-items:center }
audio { min-width:0; width:100%; height:40px }
@media(max-width:460px) { .recorder .actions { gap:7px } .shadowing,.recorder { gap:12px } }
progress { width:100%; height:5px; accent-color:var(--danger) }
.comparison { gap:10px; border-top:1px solid var(--border); padding-top:16px }
.changes span { font-size:.85rem; border-radius:6px; color:var(--danger); background:var(--danger-wash); padding:4px 8px }
</style>
