<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { Pause, Play, Search, X } from 'lucide-vue-next'
import Pager from '../../components/Pager.vue'
import UiButton from '../../components/UiButton.vue'
import UiSelect from '../../components/UiSelect.vue'
import { useNotices } from '../../stores/notices'
import { kindOf, localTime, prompt, ratings, reviewApi, type Card, type Rating, type ReviewEvent } from './review'
import { usePage } from './useDaily'

const emit = defineEmits<{updated:[]}>()
const props = defineProps<{paused:boolean;initialDay:string}>()
const sections = [{key:'ACTIVE',label:'复习中'},{key:'PAUSED',label:'已暂停'},{key:'HISTORY',label:'评分记录'}] as const
const tab = ref<typeof sections[number]['key']>(props.initialDay?'HISTORY':props.paused?'PAUSED':'ACTIVE')
const page = ref(1)
const day = ref(props.initialDay)
const rating = ref<Rating|''>('')
const input = ref('')
const term = ref('')
const filtered=computed(()=>term.value || (tab.value==='HISTORY' && (day.value || rating.value)))
const notices = useNotices()
const changing = ref(false)
watch(input,(value,_,cleanup)=>{
  const timer=window.setTimeout(()=>term.value=value.trim(),220)
  cleanup(()=>clearTimeout(timer))
})
watch([tab,term,rating,day],()=>page.value=1)
function reset(){
  input.value=term.value=day.value=rating.value=''
}
const {items,total,error,busy,refresh} = usePage<Card|ReviewEvent>(signal=>tab.value==='HISTORY'
  ? reviewApi.history(page.value,signal,{q:term.value,rating:rating.value,day:day.value})
  : reviewApi.items(tab.value,page.value,signal,term.value), ()=>[tab.value,page.value,term.value,rating.value,day.value])
async function toggle(card:Card) {
  if (changing.value) return
  changing.value=true
  try {
    await reviewApi.status(card,card.status==='ACTIVE'?'PAUSED':'ACTIVE')
    if (items.value.length===1 && page.value>1) page.value--
    notices.show(card.status==='ACTIVE'?'已暂停复习':'已恢复原有复习安排')
    emit('updated')
  } catch (e) { notices.failed(e) }
  finally { changing.value=false; refresh() }
}
</script>
<template>
  <section aria-label="卡片管理">
    <div class="controls">
      <div class="segmented">
        <button v-for="s in sections" :key="s.key" :disabled="changing" :aria-pressed="tab===s.key"
          :class="{selected:tab===s.key}" @click="tab=s.key">{{ s.label }}</button>
      </div>
      <div class="search-bar"><Search :size="16" /><input v-model="input" type="search" aria-label="搜索复习卡" maxlength="200" placeholder="搜索内容、释义或来源…" :disabled="changing" /></div>
      <UiSelect v-if="tab==='HISTORY'" v-model="rating" aria-label="筛选评分">
        <option value="">全部评分</option>
        <option v-for="option in ratings" :key="option.value" :value="option.value">{{ option.label }}</option>
      </UiSelect>
      <UiButton v-if="tab==='HISTORY' && day" size="small" :aria-label="'清除日期 '+day" @click="day=''">{{ day }} <X :size="14" /></UiButton>
    </div>
    <p v-if="busy" role="status">正在读取…</p>
    <p v-else-if="error" class="error-text" role="alert">{{ error }} <UiButton @click="refresh">重试</UiButton></p>
    <p v-else-if="!items.length && filtered">没有匹配的记录。 <UiButton size="small" @click="reset">清除筛选</UiButton></p>
    <p v-else-if="!items.length" class="muted">{{ tab==='PAUSED'?'没有暂停的卡片':tab==='HISTORY'?'复习后，每次评分都会保存在这里。':'从收藏加入第一张复习卡。' }}</p>
    <ul v-else>
      <li v-for="item in items" :key="tab+'-'+item.id">
        <div>
          <details>
            <summary><strong>{{ prompt(item.snapshot) }}</strong></summary>
            <div class="meaning">
              <span v-if="item.snapshot.definition">{{ item.snapshot.definition }}</span>
              <span v-if="item.snapshot.kind==='WORD' && item.snapshot.learningText">{{ item.snapshot.learningText }}</span>
              <span v-if="item.snapshot.nativeText && item.snapshot.learningText">{{ item.snapshot.nativeText }}</span>
              <span v-if="item.snapshot.videoTitle">{{ item.snapshot.videoTitle }}</span>
              <span v-if="!item.snapshot.definition && !item.snapshot.nativeText && !item.snapshot.videoTitle && !item.snapshot.learningText">暂无补充内容</span>
            </div>
          </details>
          <small v-if="'rating' in item">{{ localTime(item.reviewedAt) }} · 排至 {{ localTime(item.nextDueAt) }}</small>
          <small v-else>{{ kindOf(item.snapshot) }} · 已复习 {{ item.state.reviews }} 次 · {{ item.status==='PAUSED'?'已暂停':Date.parse(item.dueAt)<=Date.now()?'现在到期':localTime(item.dueAt) }}</small>
        </div>
        <span v-if="'rating' in item" class="grade" :class="item.rating">{{ ratings.find(r=>r.value===item.rating)?.label }}</span>
        <UiButton v-else size="small" :disabled="changing" @click="toggle(item)">
          <component :is="tab==='ACTIVE'?Pause:Play" :size="14" />{{ tab==='ACTIVE'?'暂停':'恢复' }}
        </UiButton>
      </li>
    </ul>
    <Pager v-if="!error" v-model="page" :total="total" :size="20" />
  </section>
</template>
<style scoped>
.controls { display:flex; gap:10px; flex-wrap:wrap; align-items:center }
.controls .search-bar { flex:1 1 190px; min-width:0 }
.controls .select-trigger { width:auto }
li details { padding:0; border:0; border-radius:0 }
li details[open] { display:block }
summary { cursor:pointer; color:var(--muted) }
summary strong { color:var(--text) }
.meaning { display:grid; gap:4px; font-size:.92rem; margin-top:6px; padding-left:17px }
.grade { display:inline-flex; gap:7px; align-items:center; flex:none; min-width:4.5em; font-size:.85rem }
.grade::before { content:''; width:8px; height:8px; border-radius:2px }
.grade.AGAIN::before { background:var(--review-again) }
.grade.HARD::before { background:var(--review-hard) }
.grade.GOOD::before { background:var(--review-good) }
.grade.EASY::before { background:var(--review-easy) }
.segmented { max-width:100%; flex-wrap:wrap }
.segmented button { height:auto; min-height:34px; padding:7px clamp(6px,2vw,13px) }
ul { padding:0; margin:12px 0; list-style:none }
li { display:flex; align-items:center; gap:14px; justify-content:space-between; border-bottom:1px solid var(--border); padding:14px 0; overflow-wrap:anywhere }
li>div { min-width:0; flex:1 }
li>.ui-button { flex:none }
small,p { display:block; color:var(--muted); margin:6px 0 0 }
small { padding-left:17px }
p { padding-block:26px }
</style>
