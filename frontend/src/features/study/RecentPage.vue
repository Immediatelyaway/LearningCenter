<script setup lang="ts">
import { useRoute, useRouter } from 'vue-router'
import { computed, defineAsyncComponent, onUnmounted, ref, watch } from 'vue'
import { ClipboardCheck, Clock3, LayoutGrid, List, Play } from 'lucide-vue-next'
import { api, errorText, query } from '../../api/http'
import { lite } from '../../app/edition'
import { dateTime, timestamp } from '../../app/format'
import { useSession } from '../../stores/session'
import type { Page, StudyProgress } from '../../types/model'
import EmptyState from '../../components/EmptyState.vue'
import MediaThumbnail from '../../components/MediaThumbnail.vue'
import MoreRows from '../../components/MoreRows.vue'
import { appendPage } from '../../components/appendPage'
import { recentGroup, rememberView, viewPreference } from './recent'
import { useFavoriteRefresh } from '../practice/useFavoriteRefresh'

const VideoPractice=defineAsyncComponent(()=>import('../practice/VideoPractice.vue'))
const route=useRoute(), router=useRouter()
const testVideo=ref<string>()
watch(()=>route.query.test,id=>{
  testVideo.value=!lite && typeof id==='string' && /^\d+$/.test(id) ? id : undefined
},{immediate:true})
function closePractice(){
  testVideo.value=undefined
  if(route.query.test)void router.replace({path:'/recent',query:{...route.query,test:undefined}})
}
const key='lingua.recent.'+useSession().user?.id
const view=ref(viewPreference(key))
watch(view,next=>rememberView(key,next))
const page=ref(1)
const busy=ref(false)
const size=24
const result=ref<Page<StudyProgress>>({items:[],total:0})
const now=ref(new Date())
const loaded=ref(false)
const problem=ref('')
const groups=computed(()=>{
  const data=new Map<string,StudyProgress[]>()
  for (const item of result.value.items) {
    const title=recentGroup(item.lastStudiedAt,now.value)
    if (!data.has(title)) data.set(title,[])
    data.get(title)!.push(item)
  }
  return [...data]
})
const target=(item:StudyProgress)=>({path:'/study/'+item.videoId,query:{back:'/recent'}})
let pending: AbortController | undefined
async function load() {
  busy.value=true
  pending?.abort()
  const request=pending=new AbortController()
  now.value=new Date()
  problem.value=''
  try {
    const next=await api<Page<StudyProgress>>('/study/recent'+query({page:page.value,size}),{signal:request.signal})
    if (request.signal.aborted) return
    result.value=appendPage(result.value,next,page.value,item=>item.videoId)
  } catch (e) { if (!request.signal.aborted) problem.value=errorText(e) }
  finally { if (!request.signal.aborted) {loaded.value=true; busy.value=false} }
}
useFavoriteRefresh(()=>{if(page.value===1)void load();else page.value=1})
watch(page,load,{immediate:true})
const timer=setInterval(()=>{now.value=new Date()},60000)
onUnmounted(()=>{pending?.abort();clearInterval(timer)})
</script>
<template>
  <div class="page recent-page">
    <div class="page-heading">
      <h1>最近学习</h1>
      <div role="group" class="view-switch" aria-label="查看方式">
        <button title="卡片" aria-label="卡片" :aria-pressed="view==='grid'" @click="view='grid'"><LayoutGrid :size="17"/></button>
        <button title="列表" aria-label="列表" :aria-pressed="view==='list'" @click="view='list'"><List :size="18"/></button>
      </div>
    </div>
    <p v-if="problem" class="error-text" role="alert">{{ problem }} <button class="bare-link" @click="load">重试</button></p>
    <div v-else-if="!loaded" class="loading-label muted">正在读取学习记录…</div>
    <EmptyState v-else-if="!result.items.length" :icon="Clock3" title="还没有学习记录"><RouterLink to="/library" class="ui-button primary">打开资料库</RouterLink></EmptyState>
    <section v-for="[group,items] of groups" :key="group" :aria-label="group">
      <h2>{{ group }}</h2>
      <div :class="view==='grid'?'cards':'rows'">
        <article v-for="item in items" :key="item.videoId">
          <RouterLink class="preview" :to="target(item)" :aria-label="'继续播放 '+item.title">
            <MediaThumbnail :item="item" :duration="timestamp(item.positionMs)+(item.durationMs?' / '+timestamp(item.durationMs):'')" />
            <progress v-if="item.durationMs" :value="item.positionMs" :max="item.durationMs" :aria-label="item.title+' 学习进度'" />
          </RouterLink>
          <RouterLink class="name" :to="target(item)" :title="item.title">
            <strong>{{ item.title }}</strong>
            <small class="muted">{{ dateTime(item.lastStudiedAt) }}</small>
          </RouterLink>
          <div v-if="!lite || view==='list'" class="actions">
            <button v-if="!lite" type="button" class="test-link" aria-haspopup="dialog" @click="testVideo=item.videoId"
              :title="item.practiceCount?'从视频收藏继续自测':'查看如何加入收藏'">
              <ClipboardCheck :size="16"/>自测<span v-if="item.practiceCount">{{ item.practiceCount }} 题</span>
            </button>
            <RouterLink v-if="view==='list'" class="ui-button primary" :to="target(item)"><Play :size="14"/>继续播放</RouterLink>
          </div>
        </article>
      </div>
    </section>
    <VideoPractice v-if="testVideo" :key="testVideo" :video-id="testVideo" @close="closePractice" />
    <MoreRows v-if="!problem" :page="page" :total="result.total" :size="size" :busy="busy" @next="page++"/>
  </div>
</template>
<style scoped>
.recent-page { container-type:inline-size }
.page-heading { display:flex;align-items:center;justify-content:space-between;flex-direction:row;gap:8px }
.view-switch,.actions,.test-link,.view-switch button { display:flex;align-items:center }
.view-switch { border-radius:9px;padding:3px;gap:2px;background:var(--soft) }
.view-switch button { padding:7px 10px;color:var(--muted);border-radius:6px }
.view-switch button[aria-pressed=true] { background:var(--surface);color:var(--text);box-shadow:0 1px 4px #0002 }
h2 { font-size:1rem;margin:20px 0 11px }
.cards { display:grid;grid-template-columns:repeat(auto-fill,minmax(min(100%,252px),1fr));gap:16px }
article { display:grid;min-width:0;align-items:center }
.cards article { border:1px solid var(--border);border-radius:13px;grid-template-columns:minmax(0,1fr);overflow:hidden }
.cards article:hover { border-color:var(--muted) }
.preview { display:block;position:relative;overflow:hidden;min-width:0 }
.preview :deep(.file-thumbnail) { width:100%;aspect-ratio:16 / 9 }
.preview progress { position:absolute;bottom:0;left:0;width:100%;height:4px;border-radius:0 }
.name { display:grid;min-width:0;gap:4px }
.name strong { overflow:hidden;white-space:nowrap;text-overflow:ellipsis;font-size:1rem }
.name small { font-size:.82rem }
.cards .name { padding:11px 13px 3px }
.cards .name:last-child { padding-bottom:12px }
.cards .actions { padding:0 5px 5px }
.test-link { font-size:.87rem;gap:6px;padding:7px 9px;border-radius:7px;color:var(--accent-ink) }
.test-link span { font-variant-numeric:tabular-nums;color:var(--muted) }
.test-link:hover { background:var(--accent-wash) }
.rows article { grid-template-columns:156px minmax(0,1fr) auto;gap:18px;padding:14px 0;border-bottom:1px solid var(--border) }
.rows .preview { border-radius:8px }
.actions { gap:12px;flex-wrap:wrap }
@container (max-width:700px) {
  .rows article { grid-template-columns:minmax(85px,25%) minmax(0,1fr);gap:10px }
  .rows .actions { grid-column:1/-1;justify-content:flex-end;gap:5px }
  .rows .preview :deep(.thumb-duration) { display:none }
  .rows .name strong { white-space:normal;overflow-wrap:anywhere }
}
</style>
