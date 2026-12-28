<script setup lang="ts">
import { ref, shallowRef, watch } from 'vue'
import { ArrowUpRight, Search, Star, Trash2 } from 'lucide-vue-next'
import { api, query, errorText } from '../../api/http'
import { dateTime } from '../../app/format'
import { useNotices } from '../../stores/notices'
import type { Page } from '../../types/model'
import MoreRows from '../../components/MoreRows.vue'
import { appendPage } from '../../components/appendPage'
import UiDialog from '../../components/UiDialog.vue'
import UiButton from '../../components/UiButton.vue'
import { answerLabels, bookmark, questionLabels, recordsChanged, type AnswerStatus, type Material } from './practiceRounds'
import type { PracticeMode } from './practiceQuestions'

interface Item {
  roundId:string; title:string; number:number; material:Material; mode:PracticeMode; english:string
  translation:string; outcome:AnswerStatus|'unanswered'; response?:string; activityAt:string; favorite:boolean
}
const materials={ '':'全部', WORDS:'单词', PHRASES:'短语', LINES:'台词' }
const results={ '':'全部', correct:'正确', incorrect:'错误', revealed:'看过答案', unanswered:'未作答' }
const labels={...answerLabels,unanswered:'未作答'}
const material=ref('')
const result=ref('')
const favorite=ref(false)
const search=ref('')
const page=ref(1)
const reload=ref(0)
const rows=shallowRef<Page<Item>>({items:[],total:0})
const remove=ref<Item>()
const busy=ref(false)
const loading=ref(false)
const failure=ref('')
const notices=useNotices()
const records=ref<HTMLElement>()
watch([material,result,search,favorite],()=>records.value?.scrollTo({top:0}))
function prompt(item:Item) {
  if (item.mode==='listen-line') return '听原声，写出英文台词'
  if (item.mode==='listen-word') return item.material==='PHRASES' ? '听发音，写出短语' : '听发音，写出单词'
  return item.mode==='fill' || item.mode==='zh-en' ? item.translation : item.english
}
const path='/practice/results'
watch([material,result,favorite,search,reload,recordsChanged],()=>{page.value=1})
watch([material,result,favorite,search,page,reload,recordsChanged],(_,previous,cleanup)=>{
  const request=new AbortController()
  loading.value=true
  failure.value=''
  const timer=window.setTimeout(async()=>{
    try {
      const data=await api<Page<Item>>(path+query({material:material.value,result:result.value,
        favorite:favorite.value,q:search.value.trim(),page:page.value}),{signal:request.signal})
      if (request.signal.aborted) return
      rows.value=appendPage(rows.value,data,page.value,item=>item.roundId+':'+item.number)
    } catch(error) { if (!request.signal.aborted) failure.value=errorText(error) }
    finally { if (!request.signal.aborted) loading.value=false }
  },previous?.length && previous[3]!==search.value ? 220 : 0)
  cleanup(()=>{ clearTimeout(timer); request.abort() })
},{immediate:true})

async function change(item:Item,hide=false) {
  if (busy.value) return
  busy.value=true
  try {
    if (hide) {
      await api(path+'/'+item.roundId+'/'+item.number,{method:'DELETE'})
      remove.value=undefined
      notices.show('已从自测情况移除')
    } else await bookmark(item.roundId,item.number,!item.favorite)
    reload.value++
  } catch(error) { notices.failed(error) }
  finally { busy.value=false }
}
</script>

<template>
  <div class="page results-page">
    <header>
      <h1>自测情况</h1>
      <label class="search"><Search :size="16"/><input v-model="search" type="search" maxlength="150"
        aria-label="搜索自测记录" placeholder="搜索英文、释义或自测名称" /></label>
    </header>
    <div class="filters">
      <div role="group" aria-label="材料类型">
        <button v-for="(label,key) in materials" :key="key" :aria-pressed="material===key" @click="material=key">{{label}}</button>
      </div>
      <div role="group" aria-label="答题结果">
        <button v-for="(label,key) in results" :key="key" :aria-pressed="result===key" @click="result=key">{{label}}</button>
      </div>
      <label><input v-model="favorite" type="checkbox"/>仅收藏</label>
      <small role="status" class="muted">{{ loading ? '正在查询…' : '共 '+rows.total+' 条' }}</small>
    </div>
    <div ref="records" class="records" :aria-busy="loading">
      <p v-if="failure" role="alert" class="error-text">{{failure}} <button class="bare-link" @click="reload++">重试</button></p>
      <p v-else-if="!rows.items.length && !loading" class="empty-state">没有符合条件的自测记录。</p>
      <article v-for="item in rows.items" :key="item.roundId+':'+item.number">
        <div class="meta">
          <span class="outcome" :data-status="item.outcome">{{ labels[item.outcome] }}</span>
          <small>{{materials[item.material]}} · {{ item.mode==='listen-word' && item.material==='PHRASES' ? '听短语写短语' : questionLabels[item.mode] }}</small>
        </div>
        <div class="copy">
          <strong v-if="item.outcome==='unanswered' || item.outcome==='submitted'">{{ prompt(item) }}</strong>
          <template v-else>
            <strong lang="en">{{ item.english }}</strong>
            <p v-if="item.translation" class="muted">{{item.translation}}</p>
          </template>
          <p v-if="item.response && item.outcome==='incorrect'" class="error-text">我的答案　{{item.response}}</p>
          <div class="origin">
            <RouterLink target="_blank" rel="noopener" :to="{path:'/practice',query:{round:item.roundId,question:item.number}}">{{item.title}} · 第 {{item.number}} 题<ArrowUpRight :size="14"/></RouterLink>
            <span class="muted">{{ dateTime(item.activityAt) }}</span>
          </div>
        </div>
        <div class="actions">
          <UiButton variant="icon" :disabled="busy" :aria-label="item.favorite ? '取消收藏试题' : '收藏试题'"
            :title="item.favorite ? '取消收藏试题' : '收藏试题'" @click="change(item)">
            <Star :size="17" :class="{gold:item.favorite}" :fill="item.favorite ? 'currentColor':'none'"/>
          </UiButton>
          <UiButton variant="icon" :disabled="busy" aria-label="移除记录" title="移除记录" @click="remove=item"><Trash2 :size="16"/></UiButton>
        </div>
      </article>
      <MoreRows v-if="!failure" :page="page" :size="30" :busy="loading" :total="rows.total" @next="page++"/>
    </div>
    <UiDialog :model-value="!!remove" title="移除这条记录？" :busy="busy" @update:model-value="!$event && (remove=undefined)">
      <p style="overflow-wrap:anywhere">将从自测情况中移除「{{ remove?.title }}」第 {{ remove?.number }} 题。原自测中的答案、成绩和收藏都会保留。</p>
      <template #footer>
        <UiButton :disabled="busy" @click="remove=undefined">取消</UiButton>
        <UiButton variant="danger" :disabled="busy" @click="remove && change(remove,true)">确认移除</UiButton>
      </template>
    </UiDialog>
  </div>
</template>

<style scoped>
.results-page { height:100%; min-height:0; max-width:1500px; display:flex; flex-direction:column; gap:18px; }
header,.filters,.filters label,.origin,.actions { display:flex; flex-wrap:wrap; align-items:center; gap:10px; }
header { justify-content:space-between; }
.search { position:relative; width:min(100%,350px); }
.search svg { position:absolute; top:50%; transform:translateY(-50%); left:12px; color:var(--muted); }
.search input { padding-left:37px; width:100%; }
.filters { gap:10px 16px; font-size:.88rem; }
.filters [role=group] { display:flex; flex-wrap:wrap; padding:3px; gap:2px; background:var(--soft); border-radius:10px; }
.filters button { padding:6px 10px; color:var(--muted); border-radius:7px; }
.filters button:hover { color:var(--text); }
.filters button[aria-pressed=true] { background:var(--surface); box-shadow:0 1px 4px #0002; color:var(--accent-ink); font-weight:620; }
.filters small { margin-inline-start:auto; font-variant-numeric:tabular-nums; }
.records { overflow:auto; flex:1; border-top:1px solid var(--border); }
article { display:grid; grid-template-columns:145px minmax(0,1fr) auto; align-items:start; padding:18px 6px; gap:12px; border-bottom:1px solid var(--border); }
.copy,.meta { display:grid; gap:5px; overflow-wrap:anywhere; }
.copy p { font-size:.92rem; }
.meta { justify-items:start; color:var(--muted); }
.outcome { border-radius:6px; padding:3px 8px; font-weight:600; font-size:.8rem; background:var(--soft); }
.outcome:is([data-status=correct],[data-status=known]) { color:var(--success); background:var(--success-wash); }
.outcome:is([data-status=incorrect],[data-status=unknown]) { color:var(--danger); background:var(--danger-wash); }
.origin { font-size:.8rem; margin-top:4px; }
.origin a { color:var(--accent-ink); }
.origin svg { display:inline; vertical-align:middle; }
.actions { gap:2px; flex-wrap:nowrap; }
.gold { color:#b57c13; }
@media(max-width:880px) {
  .results-page { gap:12px; }
  article { grid-template-columns:minmax(0,1fr) auto; gap:6px; padding:12px 0; }
  .meta { display:flex; align-items:center; flex-wrap:wrap; }
  .actions { grid-row:1; grid-column:2; }
  .copy { grid-column:1/-1; }
  .filters button { padding:6px; }
}
</style>
