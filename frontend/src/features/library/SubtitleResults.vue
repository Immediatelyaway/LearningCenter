<script setup lang="ts">
import ClipButton from '../../components/ClipButton.vue'
import { computed } from 'vue'
import { Captions, ChevronRight } from 'lucide-vue-next'
import { timestamp } from '../../app/format'
import EmptyState from '../../components/EmptyState.vue'
import type { Page, SubtitleHit } from '../../types/model'

const props=defineProps<{
  results:Page<SubtitleHit>
  folderName:(id:string)=>string
  page:number
  size:number
}>()
const start=computed(()=>(props.page-1)*props.size)
const numbers=new Intl.NumberFormat('zh-CN')

// Match offsets come from the same UTF-16 string in Java. Keep user text out of HTML.
function parts(hit:SubtitleHit,field:'learningText'|'nativeText') {
  const text=hit[field] || ''
  const result:{value:string;match:boolean}[]=[]
  let cursor=0
  for(const range of hit.matches || []) {
    if (range.field!==field || range.start<cursor || range.end<=range.start || range.end>text.length) continue
    if (cursor<range.start) result.push({value:text.slice(cursor,range.start),match:false})
    result.push({value:text.slice(range.start,range.end),match:true})
    cursor=range.end
  }
  if(cursor<text.length) result.push({value:text.slice(cursor),match:false})
  return result
}
const rows=computed(()=>props.results.items.map(hit=>({
  hit, path:hit.folderPath || props.folderName(hit.folderId),
  original:parts(hit,'learningText'), translation:parts(hit,'nativeText')
})))
</script>
<template>
  <EmptyState v-if="!rows.length" :icon="Captions" title="没有匹配的字幕" message="试试其他关键词或扩大检索范围。" />
  <section v-else class="search-results" aria-label="字幕搜索结果">
    <p role="status">共 {{ numbers.format(results.total) }} 条字幕<template v-if="results.total>size"> · 第 {{ numbers.format(start+1) }}–{{ numbers.format(start+rows.length) }} 条</template></p>
    <div class="subtitle-results">
      <div v-for="{hit,original,translation,path} in rows" :key="hit.trackId+':'+hit.segmentId" class="result-row">
      <RouterLink target="_blank" rel="noopener" class="subtitle-result" :to="{path:'/study/'+hit.videoId,query:{at:hit.startMs,track:hit.trackId,back:$route.fullPath}}">
        <span class="time-button">{{ timestamp(hit.startMs) }}</span>
        <span class="result-text">
          <small>{{ hit.title }}<template v-if="path"> · {{ path }}</template></small>
          <strong v-if="original.length"><template v-for="(part,i) in original" :key="i"><mark v-if="part.match">{{ part.value }}</mark><template v-else>{{ part.value }}</template></template></strong>
          <span v-if="translation.length"><template v-for="(part,i) in translation" :key="i"><mark v-if="part.match">{{ part.value }}</mark><template v-else>{{ part.value }}</template></template></span>
        </span>
        <ChevronRight :size="17" />
      </RouterLink>
      <ClipButton :source="hit" :text="hit.learningText" :translation="hit.nativeText"/>
      </div>
    </div>
  </section>
</template>
<style scoped>
.search-results { min-width:0; flex:none }
p { color:var(--muted); font-size:.87rem; margin-bottom:10px }
.subtitle-results { border-block:1px solid var(--border) }
.result-row { display:flex; gap:6px; align-items:center; border-bottom:1px solid var(--border) }
.subtitle-result { display:flex; min-width:0; align-items:center; text-align:left; gap:13px; width:100%; padding:14px 10px; color:var(--text); background:var(--surface) }
.subtitle-result:hover,.subtitle-result:focus-visible { background:var(--hover) }
.result-row:last-child { border-bottom:0 }
.subtitle-result>svg { flex:none; color:var(--muted) }
.result-text { display:grid; gap:4px; min-width:0; flex:1; overflow-wrap:anywhere; line-height:1.5 }
.result-text span, .result-text small { color:var(--muted) }
mark { background:color-mix(in srgb,#f7bc44 34%,var(--surface)); color:var(--text); border-radius:3px }
@media(max-width:540px) {
  .subtitle-result { gap:9px; padding:12px 0; align-items:flex-start }
  .subtitle-result>svg { display:none }
}
</style>
