<script setup lang="ts">
import { computed, defineAsyncComponent, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ArrowLeft, ArrowUpRight, CheckCircle2, Headphones, Mic, Pause, Volume2 } from 'lucide-vue-next'
import UiButton from '../../components/UiButton.vue'
import { canPlayExcerpt, useMediaExcerpt } from '../../components/useMediaExcerpt'
import { ApiError, errorText } from '../../api/http'
import { uniqueId } from '../../app/uniqueId'
import { timestamp } from '../../app/format'
import { useSession } from '../../stores/session'
import { useNotices } from '../../stores/notices'
import { speak } from '../vocabulary/speech'
import { ratings, kindOf, prompt, reviewApi, interval, type Card, type Rating } from './review'

const ShadowingDialog=defineAsyncComponent(()=>import('../study/speaking/ShadowingDialog.vue'))
const props = defineProps<{ limit:number }>()
const emit = defineEmits<{ close:[]; updated:[] }>()
const session = useSession()
const notices = useNotices()
const deck = ref<Card[]>([])
const card = computed(()=>deck.value[0])
const snapshot = computed(()=>card.value?.snapshot)
const revealed = ref(false)
const shadow = ref(false)
const loading = ref(false)
const saving = ref(false)
const error = ref('')
const total = ref(0)
const answered = ref(0)
const paused = ref(0)
const retry = ref<{key:string;rating:Rating}>()
const question = ref<HTMLElement>()
let speech:AbortController|undefined
let active = true
let fetching:AbortController|undefined
const { audio, preview, audioLoading, readyToPlay, stopAudio, playExcerpt, prepareAudio, startAudio, limitAudio,
  audioError, followPlayback, clearCutoff } = useMediaExcerpt(notices.failed)

async function load() {
  fetching?.abort()
  const request = fetching = new AbortController()
  error.value=''
  loading.value=true
  try {
    const result=await reviewApi.due(request.signal)
    if (!active || request.signal.aborted) return
    deck.value=result.items.slice(0,props.limit)
    total.value=deck.value.length
    answered.value=paused.value=0
    retry.value=undefined
    revealed.value=false
  } catch (e) { if (!request.signal.aborted) error.value=errorText(e) }
  finally { if (!request.signal.aborted) loading.value=false }
}

function silence() {
  stopAudio()
  speech?.abort()
}
function toggleShadow(open:boolean) {
  silence()
  shadow.value=open
}
watch(card,async ()=>{
  toggleShadow(false)
  await nextTick()
  question.value?.focus({preventScroll:true})
  question.value?.scrollIntoView({block:'nearest'})
})
async function listen() {
  silence()
  const controller = speech = new AbortController()
  try { await speak(prompt(snapshot.value),snapshot.value.language||'en',undefined,
    String(session.preferences.preferences.pronunciation||'US'),controller.signal) }
  catch(e){ if (!controller.signal.aborted) notices.failed(e) }
}
function play() {
  const {videoId,startMs,endMs} = snapshot.value
  if (!videoId || startMs==null || endMs==null) return
  speech?.abort()
  void playExcerpt({key:card.value.id,videoId,startMs,endMs})
}
async function submit(rating?:Rating) {
  if (!card.value || saving.value || (rating && !revealed.value)) return
  if (retry.value && retry.value.rating!==rating) return
  silence()
  saving.value=true
  error.value=''
  try {
    if (rating) {
      // A lost response may already have committed. Reuse the same key and rating.
      retry.value ??= {rating,key:uniqueId()}
      await reviewApi.answer(card.value,rating,retry.value.key)
      answered.value++
    } else {
      await reviewApi.status(card.value,'PAUSED')
      paused.value++
    }
    if (!active) return
    revealed.value=false
    retry.value=undefined
    deck.value.shift()
    if (!deck.value.length) emit('updated')
  } catch (e) {
    if (!active) return
    if (e instanceof ApiError && [404,409].includes(e.status)) {
      notices.show('卡片已在其他页面更新，已重新读取到期列表')
      emit('updated')
      await load()
    } else error.value=errorText(e)
  } finally { saving.value=false }
}
function keys(e:KeyboardEvent) {
  if (e.defaultPrevented || e.isComposing || e.repeat || e.ctrlKey || e.altKey || e.metaKey || saving.value || shadow.value ||
      !card.value || retry.value || document.querySelector('[role=dialog],.context-menu,.avatar-pop') ||
      (e.target instanceof Element && e.target.closest('button,a,input,textarea,select,[contenteditable]'))) return
  if (e.key===' ' && !revealed.value) {
    e.preventDefault()
    revealed.value=true
  } else if (revealed.value && /^[1-4]$/.test(e.key)) {
    e.preventDefault()
    void submit(ratings[Number(e.key)-1].value)
  }
}
onMounted(()=>{ document.addEventListener('keydown',keys); void load() })
onBeforeUnmount(()=>{ active=false; fetching?.abort(); silence(); document.removeEventListener('keydown',keys) })
</script>

<template>
  <section class="session">
    <header>
      <UiButton variant="ghost" :disabled="saving" @click="emit('close')"><ArrowLeft :size="16" /> 返回今日复习</UiButton>
      <span v-if="total">本轮已复习 {{ answered }} / {{ total }}<template v-if="paused"> · 已暂停 {{ paused }}</template></span>
    </header>
    <progress v-if="total" aria-label="本轮进度" :value="answered+paused" :max="total" />
    <div v-if="loading" class="session-status" role="status">正在准备复习卡…</div>
    <div v-else-if="!card && error" class="session-status" role="alert">{{ error }} <UiButton @click="load">重试</UiButton></div>
    <article v-else-if="card" :key="card.id" class="recall">
      <div class="card-top">
        <span>{{ kindOf(snapshot) }} · {{ card.state.reviews ? '已复习 '+card.state.reviews+' 次' : '新卡' }}</span>
        <UiButton size="small" variant="ghost" :disabled="saving || !!retry" title="可在卡片管理中恢复" @click="submit()"><Pause :size="14" /> 暂停此卡</UiButton>
      </div>
      <h2 ref="question" :lang="snapshot.language" tabindex="-1">{{ prompt(snapshot) }}</h2>
      <div class="audio-row">
        <UiButton variant="ghost" @click="listen"><Volume2 :size="18" /> 朗读</UiButton>
        <UiButton v-if="canPlayExcerpt(card)" variant="ghost" :aria-busy="!!audioLoading" @click="play"><Headphones :size="17" /> {{ readyToPlay ? '点击播放原声' : audioLoading || preview ? '停止原声' : '听原声' }}</UiButton>
        <UiButton v-if="revealed && snapshot.learningText" variant="ghost" :disabled="saving" @click="toggleShadow(true)">
          <Mic :size="17" /> {{ snapshot.kind==='WORD'?'跟读原句':'跟读' }}
        </UiButton>
      </div>
      <div v-if="!revealed" class="reveal">
        <p>先回想它的意思，再核对。</p>
        <UiButton variant="primary" @click="revealed=true">显示答案 <kbd>空格</kbd></UiButton>
      </div>
      <div v-else class="answer">
        <div aria-live="polite">
          <template v-if="snapshot.kind==='WORD'">
            <strong v-if="snapshot.definition">{{ snapshot.definition }}</strong>
            <p v-else>这张卡还没有释义。<RouterLink :to="{path:'/dictionary',query:{q:snapshot.prompt}}">前往词库查询</RouterLink></p>
          </template>
          <p v-if="snapshot.kind==='WORD' && snapshot.learningText" lang="en">{{ snapshot.learningText }}</p>
          <p v-if="snapshot.nativeText && snapshot.learningText">{{ snapshot.nativeText }}</p>
          <p v-else-if="snapshot.kind!=='WORD'">暂无对照翻译，听原声并试着复述这句台词。</p>
          <p v-if="snapshot.kind==='CONTEXT' && snapshot.prompt">{{ snapshot.prompt }} · {{ snapshot.definition }}</p>
          <RouterLink v-if="card.videoAvailable && snapshot.videoId" class="source"
            :to="{ path:'/study/'+snapshot.videoId, query:{at:snapshot.startMs,track:snapshot.trackId,back:'/review'} }">
            <span>{{ snapshot.videoTitle }} · {{ timestamp(snapshot.startMs) }}</span><ArrowUpRight :size="14" />
          </RouterLink>
          <small v-else-if="snapshot.videoTitle">{{ snapshot.videoTitle }}</small>
        </div>
        <p class="rating-hint">这次回想起来怎么样？</p>
        <div class="ratings">
          <button v-for="(rating,i) in ratings" :key="rating.value" :data-rating="rating.value"
            :disabled="saving || (!!retry && retry.rating!==rating.value)" :aria-keyshortcuts="String(i+1)"
            @click="submit(rating.value)">
            <strong>{{ rating.label }} <kbd>{{ i+1 }}</kbd></strong><small>{{ interval(card.intervals[rating.value]) }}后</small>
          </button>
        </div>
      </div>
      <p v-if="error" role="alert" class="error-text">{{ error }}
        <UiButton v-if="retry" size="small" @click="submit(retry.rating)">重试本次评分</UiButton>
      </p>
    </article>
    <div v-else class="session-status" role="status">
      <CheckCircle2 :size="36" />
      <h2>{{ total ? '本轮已完成' : '现在没有到期卡片' }}</h2>
      <p v-if="total">复习了 {{ answered }} 张卡片{{ paused ? '，另有 '+paused+' 张已暂停' : '' }}。</p>
      <UiButton variant="primary" @click="emit('close')">查看今日进度</UiButton>
    </div>
    <ShadowingDialog v-if="shadow && card" :text="snapshot.learningText" :translation="snapshot.nativeText || ''"
      :duration="(snapshot.endMs || 0)-(snapshot.startMs || 0)" :playable="canPlayExcerpt(card)"
      :playing="!!(audioLoading || (preview && !readyToPlay))" @play="play" @stop="silence" @close="toggleShadow(false)" />
    <audio v-if="preview" :key="preview.key" ref="audio" :src="preview.url" preload="auto" hidden
      @loadedmetadata="prepareAudio" @seeked="startAudio" @timeupdate="limitAudio" @ratechange="followPlayback"
      @playing="followPlayback" @pause="clearCutoff" @waiting="clearCutoff" @ended="stopAudio" @error="audioError" />
  </section>
</template>

<style scoped>
.session { max-width:820px; margin-inline:auto }
header,.card-top,.audio-row { display:flex; align-items:center; gap:8px; flex-wrap:wrap; justify-content:space-between; color:var(--muted); font-size:.88rem }
progress { display:block; width:100%; margin:14px 0; height:5px; appearance:none; accent-color:var(--accent-fill); border:0 }
progress::-webkit-progress-bar { background:var(--soft) }
progress::-webkit-progress-value { background:var(--accent-fill) }
.recall { text-align:center; overflow-wrap:anywhere; padding-block:14px 36px }
h2 { font-size:clamp(1.45rem,3vw,2.4rem); font-weight:650; line-height:1.42; text-wrap:balance; margin:clamp(24px,6vh,68px) auto 14px; outline:none }
.audio-row { justify-content:center }
.reveal,.session-status { display:grid; justify-items:center; gap:18px; padding:clamp(24px,5vh,60px) 0; color:var(--muted) }
.session-status h2 { margin:0; color:var(--text) }
.reveal .ui-button { min-width:190px; min-height:44px }
.answer { line-height:1.7; margin-top:28px; border-top:1px solid var(--border); padding-top:22px }
.answer p { margin-top:6px }
.answer strong { font-size:1.1rem }
.source,.answer small,.rating-hint { color:var(--muted); font-size:.86rem }
.source { display:inline-flex; align-items:center; gap:4px; max-width:100%; margin-top:12px; color:var(--accent-ink) }
.source svg { flex:none }
.rating-hint { padding-top:30px }
.ratings { display:grid; grid-template-columns:repeat(4,1fr); gap:10px; margin:12px 0 }
.ratings button { color:var(--text); border:1px solid var(--border); border-radius:12px; display:grid; gap:3px; padding:13px 4px; background:var(--surface); cursor:pointer }
.ratings button:hover:not(:disabled) { background:var(--accent-wash); border-color:var(--accent-fill) }
.ratings button:disabled { opacity:.5 }
.ratings strong { font-size:1rem }
[data-rating=AGAIN] strong { color:var(--danger) }
[data-rating=GOOD] strong,[data-rating=EASY] strong { color:var(--success) }
kbd { font:inherit; font-size:.74rem; opacity:.67; margin-left:4px }
@media (max-width:560px){ .ratings { grid-template-columns:repeat(2,1fr) } }
@media (pointer:coarse){ kbd { display:none } }
@media(prefers-reduced-motion:no-preference){ .answer { animation:ui-fade-in 140ms ease } }
</style>
