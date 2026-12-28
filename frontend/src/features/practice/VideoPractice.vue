<script setup lang="ts">
import { canPlayExcerpt, useMediaExcerpt } from '../../components/useMediaExcerpt'
import { useNotices } from '../../stores/notices'
import { defineAsyncComponent, computed, onBeforeUnmount, ref, watch } from 'vue'
import UiDialog from '../../components/UiDialog.vue'
import PracticeProgress from './PracticeProgress.vue'
import PracticeLearningDialog from './PracticeLearningDialog.vue'
import { BookOpen, Mic, ArrowUpRight, Check, ChevronRight, List, RefreshCw, X } from 'lucide-vue-next'
import { api, ApiError, errorText } from '../../api/http'
import { timestamp } from '../../app/format'
import { useFavoriteRefresh } from './useFavoriteRefresh'
import { choicesFor, materials, ordered, outcomes, type Example, type Progress, type VideoCard, type VideoDeck } from './videoPractice'
import UiButton from '../../components/UiButton.vue'
import { useSession } from '../../stores/session'

const props=defineProps<{videoId:string}>()
const emit=defineEmits<{close:[]}>()
const session=useSession()
const video=computed(()=>props.videoId)
const wordOpen=ref(false)
const root=computed(()=>'/practice/videos/'+video.value)
const deck=ref<VideoDeck>()
const filter=ref<keyof typeof materials|'ALL'>('ALL')
const mode=ref<'self'|'choice'>('self')
const key=ref(''),problem=ref(''),busy=ref(false),revealed=ref(false),response=ref('')
const pending=ref<{key:string;previous?:string;attempt:string;response:string}>()
const sourceOpen=ref(false)
const list=ref<HTMLDetailsElement>()
const practice=ref<HTMLElement>()
const filtered=computed(()=>(deck.value?.items??[]).filter(c=>filter.value==='ALL'||c.material===filter.value))
const card=computed(()=>filtered.value.find(c=>c.key===key.value))
const word=computed(()=>{
  const current=card.value
  if(!current || current.material==='LINES')return
  return {id:current.key,kind:'word' as const,english:current.prompt,chinese:current.meaning}
})
const options=ref<VideoCard[]>([])
const answered=computed(()=>filtered.value.filter(c=>c.progress).length)
const counts=computed(()=>filtered.value.filter(c=>c.progress && ['unknown','incorrect'].includes(c.progress.outcome)).length)
const picking=computed(()=>mode.value==='choice' && options.value.length>0)
const storageKey=computed(()=>'lingua.video-test.'+session.user?.id+'.'+video.value)
const ShadowingDialog=defineAsyncComponent(()=>import('../study/speaking/ShadowingDialog.vue'))
const shadow=ref<Example>()
const {audio,preview,audioLoading,readyToPlay,stopAudio,playExcerpt,prepareAudio,startAudio,limitAudio,
  audioError,followPlayback,clearCutoff}=useMediaExcerpt(useNotices().failed)
function closeShadow(){stopAudio();shadow.value=undefined}
function play(){
  const ex=shadow.value
  if(ex?.endMs)void playExcerpt({key:key.value,videoId:video.value,startMs:ex.startMs,endMs:ex.endMs})
}
let request:AbortController|undefined,refresh=false,epoch=0
function show(item?:VideoCard) {
  closeShadow()
  key.value=item?.key??''
  response.value=''
  revealed.value=false
  sourceOpen.value=false
  pending.value=undefined
  options.value=item?choicesFor(item,deck.value!.items):[]
}
function switchFilter(value:typeof filter.value) {
  filter.value=value
  show(filtered.value[0])
}
function start(item:VideoCard) {
  show(item)
  practice.value?.scrollIntoView({block:'nearest'})
}
function next(){
  const pos=filtered.value.findIndex(c=>c.key===key.value)
  const remaining=filtered.value.slice(pos+1)
  const rest=remaining.concat(filtered.value.slice(0,pos))
  start(rest.find(c=>!c.progress)??rest[0]??filtered.value[0])
}
function remember(){
  try { sessionStorage.setItem(storageKey.value,JSON.stringify({key:key.value,mode:mode.value})) } catch { /* optional */ }
}
function restore() {
  try {
    const data=JSON.parse(sessionStorage.getItem(storageKey.value) || '{}')
    if (data.mode==='choice') mode.value='choice'
    return data.key
  } catch { return '' }
}
async function load(reset=false) {
  if (busy.value || shadow.value || wordOpen.value) { refresh=true;return }
  if (!/^\d+$/.test(video.value)) return
  request?.abort()
  const ctrl=request=new AbortController()
  if (!pending.value) problem.value=''
  try {
    const data=await api<VideoDeck>(root.value,{signal:ctrl.signal})
    if (ctrl.signal.aborted) return
    const old=card.value
    const updated=data.items.find(c=>c.key===old?.key)
    const preserve=!reset && old && updated && old.progress?.id===updated.progress?.id &&
      old.prompt===updated.prompt && old.meaning===updated.meaning &&
      options.value.every(option=>data.items.some(c=>c.key===option.key && c.meaning===option.meaning))
    const rank=new Map((deck.value?.items??[]).map((c,i)=>[c.key,i]))
    data.items=preserve?data.items.sort((a,b)=>(rank.get(a.key)??-1)-(rank.get(b.key)??-1)):ordered(data.items,Date.now())
    deck.value=data
    if(!filtered.value.length) filter.value='ALL'
    if(!preserve) {
      const prior=reset?restore():undefined
      show(filtered.value.find(c=>c.key===prior && !c.progress)??filtered.value[0])
      problem.value=''
    }
  } catch(e) { if(!ctrl.signal.aborted)problem.value=errorText(e) }
}
async function answer(value:string) {
  const item=card.value
  if (!item || busy.value || response.value) return
  request?.abort()
  const generation=epoch
  busy.value=true
  problem.value=''
  pending.value??={key:item.key,previous:item.progress?.id,response:value,
    attempt:Array.from(crypto.getRandomValues(new Uint32Array(4)),n=>n.toString(16).padStart(8,'0')).join('')}
  try {
    const result=await api<Progress>(root.value+'/answers',{method:'POST',body:pending.value})
    if (generation!==epoch)return
    item.progress=result
    response.value=pending.value.response
    pending.value=undefined
    revealed.value=true
    sourceOpen.value=true
  } catch(e) {
    if(generation!==epoch)return
    if(e instanceof ApiError && (e.status===409 || e.status===404)) {
      pending.value=undefined
      refresh=true
      deck.value=undefined
    }
    problem.value=errorText(e)
  } finally {
    if(generation===epoch){
      busy.value=false
      if(refresh){ refresh=false;void load() }
    }
  }
}
watch(video,()=>{
  epoch++; busy.value=false;refresh=false;deck.value=undefined;filter.value='ALL';mode.value='self';show()
  void load(true)
},{immediate:true})
watch([key,mode],()=>{ if(key.value)remember() })
watch([shadow,wordOpen],([speaking,looking])=>{
  if (!speaking && !looking && refresh && !busy.value){refresh=false;void load()}
})
useFavoriteRefresh(()=>load())
onBeforeUnmount(()=>{epoch++;request?.abort()})
</script>
<template>
  <UiDialog :model-value="true" title="自测" :busy="busy" size="lg" stable @update:model-value="!$event && emit('close')">
    <template #headingActions>
      <UiButton variant="icon" aria-label="刷新收藏" title="刷新收藏" :disabled="busy" @click="load()"><RefreshCw :size="16"/></UiButton>
    </template>
    <div class="video-test">
    <RouterLink v-if="deck" class="muted video" :to="'/study/'+video" target="_blank" rel="noopener" title="在新标签页打开视频">{{ deck.title }} <ArrowUpRight :size="14"/></RouterLink>
    <p v-if="problem" role="alert" class="error-text">{{ problem }}
      <UiButton v-if="pending" @click="answer(pending.response)">重试本次作答</UiButton>
      <UiButton v-else @click="load()">重试</UiButton>
    </p>
    <p v-if="!deck && !problem" class="muted">正在读取本片收藏…</p>
    <div v-else-if="deck && !deck.items.length" class="empty">
      <h2>本片还没有收藏</h2>
      <p class="muted">在字幕中收藏单词、短语或台词，就会自动加入这里。</p>
      <RouterLink target="_blank" rel="noopener" class="ui-button primary" :to="'/study/'+video">打开视频</RouterLink>
    </div>
    <template v-else-if="card && deck">
      <div class="controls">
        <div class="filters" role="group" aria-label="题目来源">
          <button :disabled="busy || !!pending" :aria-pressed="filter==='ALL'" @click="switchFilter('ALL')">全部 {{ deck.items.length }}</button>
          <button v-for="(label,id) in materials" :key="id" :aria-pressed="filter===id" :disabled="busy || !!pending || !deck.items.some(c=>c.material===id)" @click="switchFilter(id)">{{ label }}</button>
        </div>
        <div class="filters" role="group" aria-label="题型">
          <button :disabled="busy || !!pending" :aria-pressed="mode==='self'" @click="mode='self';show(card)">认识判断</button>
          <button :disabled="busy || !!pending" :aria-pressed="mode==='choice'" @click="mode='choice';show(card)">单选题</button>
        </div>
      </div>
      <PracticeProgress :done="answered" :total="filtered.length"><span>需巩固 {{ counts }}</span></PracticeProgress>
      <section ref="practice" class="question" aria-label="当前题目">
        <small class="muted">{{ materials[card.material] }}<template v-if="card.progress"> · {{ response?'本次':'上次' }}{{ outcomes[card.progress.outcome] }}</template></small>
        <h2 lang="en">
          <button v-if="word" class="word-detail" type="button" title="单词详情" :aria-label="'单词详情 · '+card.prompt" @click="wordOpen=true">{{ card.prompt }} <BookOpen :size="18" /></button>
          <template v-else>{{ card.prompt }}</template>
        </h2>
        <p v-if="revealed && !card.meaning" class="muted">{{ card.material==='LINES'?'这句台词还没有译文，可回看原片。':'还没有释义，可在收藏夹补充。' }}</p>
        <p v-if="mode==='choice' && !picking" class="muted">本片同类释义不足，本题使用认识判断。</p>
        <div v-if="picking" class="choices">
          <button v-for="(c,i) in options" :key="c.key" :disabled="busy || !!response || !!pending" :class="{right:response && card.key===c.key,wrong:response===c.key && c.key!==card.key}" @click="answer(c.key)">
            <span>{{ 'ABCD'[i] }}</span>{{ c.meaning }}
          </button>
        </div>
        <UiButton v-else-if="!revealed" @click="revealed=true;sourceOpen=true">查看答案</UiButton>
        <p v-if="revealed && card.meaning && !picking" class="meaning">{{ card.meaning }}</p>
        <details v-if="card.examples.length" class="source" :open="sourceOpen" @toggle="sourceOpen=($event.target as HTMLDetailsElement).open">
          <summary>原句与出处<span v-if="card.examples.length>1"> · {{ card.examples.length }}</span></summary>
          <div v-for="(ex,i) in card.examples" :key="i">
            <p v-if="ex.learningText!==card.prompt" lang="en">{{ ex.learningText }}</p>
            <p v-if="ex.nativeText && (revealed || response) && ex.nativeText!==card.meaning" class="muted">{{ ex.nativeText }}</p>
            <UiButton v-if="revealed && ex.learningText" size="small" variant="ghost" @click="shadow=ex"><Mic :size="15"/>{{ card.material==='LINES'?'跟读':'跟读原句' }}</UiButton>
            <RouterLink target="_blank" rel="noopener" title="在新标签页查看原句" :to="{path:'/study/'+video,query:{at:ex.startMs,track:ex.trackId}}">{{ deck.title }} · {{ timestamp(ex.startMs) }} <ArrowUpRight :size="15"/></RouterLink>
          </div>
        </details>
        <div class="answer-actions">
          <template v-if="!picking && !response">
            <UiButton :disabled="busy || !!pending" @click="answer('unknown')"><X :size="16"/>不认识</UiButton>
            <UiButton variant="primary" :disabled="busy || !!pending" @click="answer('known')"><Check :size="16"/>认识</UiButton>
          </template>
          <UiButton v-else-if="response" variant="primary" @click="next">{{ filtered.length>1?'下一题':'再练一次' }}<ChevronRight :size="16"/></UiButton>
        </div>
      </section>
      <PracticeLearningDialog v-if="word && wordOpen" v-model="wordOpen" :item="word" :word-id="word.id.slice(2)" details />
      <ShadowingDialog v-if="shadow" :text="shadow.learningText" :translation="shadow.nativeText || ''"
        :duration="shadow.endMs?shadow.endMs-shadow.startMs:0" :playable="!!shadow.endMs && canPlayExcerpt(deck)"
        :playing="!!(audioLoading || (preview && !readyToPlay))" @play="play" @stop="stopAudio" @close="closeShadow" />
      <audio v-if="preview" :key="preview.key" ref="audio" :src="preview.url" preload="auto" hidden
        @loadedmetadata="prepareAudio" @seeked="startAudio" @timeupdate="limitAudio" @ratechange="followPlayback"
        @playing="followPlayback" @pause="clearCutoff" @waiting="clearCutoff" @ended="stopAudio" @error="audioError" />
      <details ref="list" class="catalog">
        <summary><List :size="16"/> 题目列表 · {{ filtered.length }}</summary>
        <button v-for="c in filtered" :key="c.key" :disabled="busy || !!pending" :aria-current="key===c.key" @click="start(c)">
          <small class="muted">{{ materials[c.material] }}</small><span>{{ c.prompt }}</span>
          <small>{{ c.progress?outcomes[c.progress.outcome]:'未练习' }}</small>
        </button>
      </details>
    </template>
    </div>
  </UiDialog>
</template>
<style scoped>
.video-test{container-type:inline-size}
.controls,.filters,.answer-actions,.catalog summary,.catalog button,.choices button{display:flex;align-items:center;gap:10px}
.video{display:block;max-width:100%;width:fit-content;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-size:.88rem}
.video svg,.word-detail svg{display:inline;vertical-align:middle;color:var(--muted)}
.video:hover,.word-detail:hover { text-decoration:underline; text-underline-offset:4px }
.word-detail { font:inherit; overflow-wrap:anywhere; max-width:100% }
.controls{margin:18px 0 14px;flex-wrap:wrap;justify-content:space-between}
.filters{background:var(--soft);border-radius:9px;gap:1px;padding:3px;max-width:100%;flex-wrap:wrap}
.filters button{padding:6px 12px;font-size:.9rem;border-radius:7px;color:var(--muted)}
.filters button[aria-pressed=true]{color:var(--text);background:var(--surface);box-shadow:0 1px 4px #1016301c;font-weight:600}
.question,.empty{text-align:center;margin:14px auto;padding:18px 0;display:grid;justify-items:center;gap:18px;max-width:680px;overflow-wrap:anywhere}
.question{grid-template-columns:minmax(0,1fr)}.question h2{font-size:clamp(1.45rem,4cqi,2.05rem);line-height:1.45}
.source{width:100%;text-align:left;background:var(--soft);border-radius:12px;padding:13px 17px}
summary{cursor:pointer;font-weight:600;font-size:.92rem}
.source div{margin-top:11px;line-height:1.7}.source a{font-size:.85rem;color:var(--accent-ink);text-decoration:underline;text-underline-offset:3px}
.source svg{display:inline;vertical-align:middle}.source .muted{font-size:.9rem}
.choices{width:100%;display:grid;gap:9px}
.choices button{border:1px solid var(--border);border-radius:10px;padding:13px;text-align:left}
.choices button span{color:var(--muted)}.choices button:hover:not(:disabled),.catalog button:hover,.catalog button[aria-current=true]{background:var(--soft)}
.choices .right,.choices .wrong{opacity:1;border-color:currentColor}.choices .right{color:var(--success)}.choices .wrong{color:var(--danger)}
.answer-actions .ui-button{min-width:min(108px,39cqi);justify-content:center}
.video-test .catalog{border:none;border-top:1px solid var(--border);border-radius:0;padding:6px 0 0}.video-test details[open]{display:block}.video-test .source{border:none;padding:13px 17px}.catalog summary{padding:8px}
.catalog button{padding:12px;width:100%;text-align:left;border-radius:7px;content-visibility:auto;contain-intrinsic-size:auto 46px}
.catalog span{flex:1;overflow-wrap:anywhere;min-width:0}
@container(max-width:500px){.filters button{font-size:.84rem;padding:6px 8px}.question{margin:14px 0;padding-block:16px}.controls{margin-top:18px}}
</style>
