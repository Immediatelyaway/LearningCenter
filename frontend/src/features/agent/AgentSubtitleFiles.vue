<script setup lang="ts">
import { computed, ref } from 'vue'
import { LibraryVideoPicker } from './workspace'
import { ArrowUpRight, Check, CircleAlert, FileText } from 'lucide-vue-next'

interface Row {
  index:number
  name:string
  videoId?:string
  videoTitle?:string
  status:string
  message:string
  segments:number
  overwrite:boolean
}
const props=defineProps<{rows:unknown; editable?:boolean; disabled?:boolean}>()
const emit=defineEmits<{rematch:[decision:string]}>()
const picker=ref<{show:()=>void}>()
const current=ref<Row>()
function choose(row:Row) {
  current.value=row
  picker.value?.show()
}
function rematch(ids:string[]) {
  if (!props.disabled && current.value && ids.length===1) emit('rematch','rematch:'+current.value.index+':'+ids[0])
}
const rows=computed<Row[]>(()=>Array.isArray(props.rows) ? props.rows.filter(row=>row && typeof row.name==='string' && typeof row.status==='string') : [])
const needsReview=(row:Row)=>row.status!=='IMPORTED' && (row.status!=='READY'||row.overwrite)
const flagged=computed(()=>rows.value.filter(needsReview))
const showFlagged=ref(false)
const visible=computed(()=>showFlagged.value ? flagged.value : rows.value)
</script>

<template>
  <div v-if="rows.length" class="subtitle-batch">
    <div v-if="flagged.length && flagged.length<rows.length" class="batch-filters">
      <button type="button" :aria-pressed="!showFlagged" @click="showFlagged=false">全部 {{ rows.length }}</button>
      <button type="button" :aria-pressed="showFlagged" @click="showFlagged=true">需留意 {{ flagged.length }}</button>
    </div>
    <ul aria-label="字幕与资源对应关系" tabindex="0">
      <li v-for="row in visible" :key="row.index" :class="{issue:needsReview(row),saved:row.status==='IMPORTED'}">
        <CircleAlert v-if="needsReview(row)" :size="15" />
        <Check v-else-if="row.status==='IMPORTED'" :size="16" />
        <FileText v-else :size="15" />
        <div>
          <span :title="row.name">{{ row.name }}</span>
          <RouterLink target="_blank" rel="noopener" v-if="row.videoTitle && row.videoId && /^\d+$/.test(row.videoId)" :to="'/study/'+row.videoId" :title="row.videoTitle">
            <span>{{ row.videoTitle }}</span><ArrowUpRight :size="13" />
          </RouterLink>
        </div>
        <small>{{ row.status==='READY' ? row.segments+' 条 · ' : '' }}{{ row.message }}
          <button v-if="editable && ['UNMATCHED','AMBIGUOUS','DUPLICATE'].includes(row.status)" type="button" class="rematch" :disabled="disabled" @click="choose(row)">指定资源</button>
        </small>
      </li>
    </ul>
    <LibraryVideoPicker v-if="editable && LibraryVideoPicker" ref="picker" single :model-value="[]" apply-label="重新匹配"
      :description="'为「'+(current?.name || '')+'」选择一个资源。确认对应关系后才会写入字幕。'" @update:model-value="rematch" />
  </div>
</template>

<style scoped>
.subtitle-batch { margin-block:9px 5px; min-width:0; font-size:.86rem; }
.batch-filters { display:flex; gap:5px; margin-bottom:6px; }
.batch-filters button { border-radius:6px; padding:3px 8px; color:var(--muted); }
.batch-filters button[aria-pressed=true] { background:var(--hover); color:var(--text); font-weight:600; }
ul { list-style:none; margin:0; padding:0; overflow:auto; max-height:min(36dvh,300px); overscroll-behavior:contain; }
li { display:grid; gap:10px; grid-template-columns:16px minmax(0,1fr) auto; align-items:center; padding:8px 6px; line-height:1.45; }
li + li { border-top:1px solid var(--border); }
li > svg,small,a { color:var(--muted); }
small { max-width:22em; font-size:.94em; text-align:end; overflow-wrap:anywhere; }
span { display:block; overflow:hidden; white-space:nowrap; text-overflow:ellipsis; }
a { display:flex; align-items:center; width:fit-content; max-width:100%; gap:3px; font-size:.92em; }
a svg { flex:none; }
a:hover { text-decoration:underline; color:var(--text); }
.issue > svg,.issue small { color:var(--danger); }
.rematch { margin-inline-start:6px; padding:3px 6px; border-radius:5px; background:var(--hover); font-weight:600; white-space:nowrap; color:var(--accent-ink); }
.rematch:hover { text-decoration:underline; }
.saved > svg,.saved small { color:var(--success); }
@media(max-width:670px) {
  li { grid-template-columns:16px minmax(0,1fr); gap:2px 6px; }
  small { grid-column:2; text-align:start; }
}
</style>
