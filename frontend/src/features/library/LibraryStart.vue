<script setup lang="ts">
import { defineAsyncComponent, onBeforeUnmount, ref, watch } from 'vue'
import { ArrowRight, BookOpen, ChevronDown, ChevronUp, FilePenLine, Headphones, Link2, Mic, Plus, Upload, Volume2 } from 'lucide-vue-next'
import { useRouter } from 'vue-router'
import { api, errorText } from '../../api/http'
import { desktopLocalMedia } from '../../app/localMedia'
import { lite } from '../../app/edition'
import UiButton from '../../components/UiButton.vue'
import { useNotices } from '../../stores/notices'
import { reviewApi } from '../review/review'
import { speak, pronunciationBusy } from '../vocabulary/speech'
import { resourceAccept } from './resourceFiles'

defineProps<{ busy:boolean; writing:boolean }>()
const emit=defineEmits<{ link:[]; upload:[files:File[]]; online:[]; document:[] }>()
const router=useRouter()
const notices=useNotices()
const ShadowingDialog=defineAsyncComponent(()=>import('../study/speaking/ShadowingDialog.vue'))
const allowOnline=import.meta.env.MODE!=='apple'
const upload=ref<HTMLInputElement>()
const expanded=ref(false)
const reveal=ref(false)
const sample=ref<HTMLElement>()
watch([expanded,reveal],()=>sample.value?.scrollIntoView({block:'nearest'}),{flush:'post'})
const shadow=ref(false)
const adding=ref(false)
const problem=ref('')
const example="Let's make room for one more chair."
const translation='咱们再腾个位置，放一把椅子吧。'
const lemma='make room for'
const definition='给……腾出空间'
let playback:AbortController|undefined
let saved:string|undefined

function pick(event:Event) {
  const input=event.currentTarget as HTMLInputElement
  if (input.files?.length) emit('upload',Array.from(input.files))
  input.value=''
}
async function listen() {
  playback?.abort()
  const current=playback=new AbortController()
  try { await speak(example,'en',undefined,'US',current.signal) }
  catch (e) { if (!current.signal.aborted) notices.failed(e) }
}
function toggle() {
  playback?.abort()
  expanded.value=!expanded.value
}
async function add() {
  if (adding.value) return
  problem.value=''
  adding.value=true
  try {
    if (!saved) {
      const word=await api<{id:string}>('/wordbook',{method:'POST',body:{lemma,language:'en',customDefinition:definition}})
      saved=word.id
    }
    const {added}=await reviewApi.enroll('PHRASE',[saved])
    notices.show(added?'短语已收藏并加入复习':'短语已收藏，保留已有复习进度')
    if (router.currentRoute.value.path==='/library') await router.push('/review')
  } catch(e) {
    problem.value=(saved?'短语已收藏，加入复习未完成。':'')+errorText(e)
  } finally { adding.value=false }
}
onBeforeUnmount(()=>playback?.abort())
</script>

<template>
  <section class="first-steps" aria-label="开始学习">
    <div class="badge"><Headphones :size="25" /><BookOpen :size="15" /></div>
    <h2>从一份喜欢的素材开始</h2>
    <p>{{ desktopLocalMedia ? '拖入本地文件就能开始学习，原文件留在原处。' :
      lite ? '添加音视频，听原声、看字幕、收藏喜欢的表达。' : '添加音视频或文档，边学边收藏，再按记忆情况复习。' }}</p>
    <div class="start-actions">
      <UiButton variant="primary" :disabled="busy" @click="desktopLocalMedia ? emit('link') : upload?.click()">
        <Upload :size="16" /> {{ desktopLocalMedia?'选择本地文件':'选择资源' }}
      </UiButton>
      <input v-if="!desktopLocalMedia" ref="upload" hidden type="file" :accept="resourceAccept" multiple aria-label="选择资源" @change="pick" />
      <UiButton v-if="allowOnline" @click="emit('online')"><Link2 :size="16" /> 粘贴视频链接</UiButton>
      <UiButton v-if="!lite" :disabled="writing" @click="emit('document')"><FilePenLine :size="16" /> 写一篇文档</UiButton>
    </div>
    <button class="sample-toggle" type="button" :aria-expanded="expanded" @click="toggle">
      {{ expanded?'收起示例':'还没有素材？试学一句' }} <component :is="expanded?ChevronUp:ChevronDown" :size="15" />
    </button>
    <div v-if="expanded" ref="sample" class="sample">
      <div class="sentence">
        <strong lang="en">Let's <mark>make room for</mark> one more chair.</strong>
        <UiButton variant="icon" :disabled="pronunciationBusy" aria-label="朗读例句" title="朗读例句" @click="listen"><Volume2 :size="18" /></UiButton>
      </div>
      <div v-if="reveal" class="meaning">
        <p>{{ translation }}</p>
        <p><b lang="en">{{ lemma }}</b> · {{ definition }}。也可以用来表示腾出时间。</p>
      </div>
      <p v-else>试着猜一猜，高亮的短语是什么意思？</p>
      <div class="sample-actions">
        <UiButton v-if="!reveal" size="small" @click="reveal=true">看释义 <ArrowRight :size="15" /></UiButton>
        <UiButton v-else size="small" :disabled="adding" @click="add"><Plus :size="15" /> {{ saved && problem?'重试加入复习':'收藏并加入复习' }}</UiButton>
        <UiButton size="small" variant="ghost" @click="playback?.abort();shadow=true"><Mic :size="15" /> 试跟读</UiButton>
      </div>
      <p v-if="problem" role="alert" class="error-text">{{ problem }}</p>
    </div>
    <ShadowingDialog v-if="shadow" :text="example" :translation="translation" :duration="0" :playable="false" :playing="false" @close="shadow=false" />
  </section>
</template>

<style scoped>
.first-steps { display:flex; flex-direction:column; align-items:center; flex:none; gap:12px; margin:clamp(38px,11vh,115px) auto 28px; width:min(100%,570px); text-align:center }
.badge { position:relative; display:grid; place-items:center; width:56px; height:56px; border-radius:19px; background:var(--accent-wash); color:var(--accent-ink); margin-bottom:5px }
.badge svg:last-child { position:absolute; bottom:5px; right:5px; padding:2px; background:var(--surface); border-radius:4px }
h2 { font-size:clamp(1.2rem,2vw,1.48rem); letter-spacing:.01em }
p,.sample-toggle { color:var(--muted); font-size:.94rem; line-height:1.65 }
.start-actions,.sentence,.sample-toggle,.sample-actions { display:flex; align-items:center; gap:9px }
.start-actions,.sample-actions { flex-wrap:wrap }
.start-actions { margin-top:9px; justify-content:center }
.sample-toggle { margin-top:6px; padding:6px; gap:4px; background:none; font-size:.87rem }
.sample-toggle:hover { color:var(--text) }
.sample { width:min(100%,470px); text-align:left; padding:20px 22px; border-radius:16px; background:var(--soft); display:grid; gap:12px; scroll-margin-bottom:12px }
.sentence { justify-content:space-between; font-size:1.12rem; line-height:1.65; overflow-wrap:anywhere }
.sentence .ui-button { flex:none }
.meaning p:first-child { color:var(--text); margin-bottom:5px }
mark { color:var(--text); background:color-mix(in srgb,#e9ba50 33%,transparent); border-radius:4px }
@media(max-width:550px) {
  .first-steps { margin:26px auto 14px; gap:9px }
  .start-actions { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); width:min(100%,340px) }
  .start-actions > :first-child { grid-column:1/-1 }
  .start-actions .ui-button { padding-inline:6px; font-size:.89rem }
  .sample { padding:16px }
}
@media(max-width:355px) { .start-actions { grid-template-columns:minmax(0,1fr) } }
@media(max-height:500px) { .badge { display:none } .first-steps { margin-block:10px } }
@media(prefers-reduced-motion:no-preference) { .sample { animation:ui-fade-in 150ms ease } }
</style>
