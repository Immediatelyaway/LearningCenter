<script setup lang="ts">
import { computed,onBeforeUnmount,ref } from 'vue'
import { Bookmark } from 'lucide-vue-next'
import { favoriteDocument } from './favoriteDocument'
import { useNotices } from '../../stores/notices'
import { lite } from '../../app/edition'
import AgentMarkdownInline from './AgentMarkdownInline'
import { parseAgentMarkdown } from './agentMarkdown'

const props = defineProps<{ text:string; collectible?:boolean }>()
const blocks=computed(()=>parseAgentMarkdown(props.text))
const content=ref<HTMLElement>()
const excerpt=ref<{text:string;left:number;top:number}>()
const saving=ref(false)
let frame=0
function track() {
  if (!props.collectible || lite) return
  document.addEventListener('selectionchange',update)
  update()
}
function stop() {
  document.removeEventListener('selectionchange',update)
  cancelAnimationFrame(frame)
  excerpt.value=undefined
}
function update() {
  cancelAnimationFrame(frame)
  frame=requestAnimationFrame(()=>{
    const selected=window.getSelection()
    const root=content.value
    if (!root || !selected?.rangeCount || selected.isCollapsed || !root.contains(selected.anchorNode)
        || !root.contains(selected.focusNode) || !selected.toString().trim()) {
      if (root?.querySelector('.save-excerpt:focus')) return
      stop()
      return
    }
    const rects=selected.getRangeAt(0).getClientRects()
    const last=rects[rects.length-1]
    if (!last) return
    const bounds=root.getBoundingClientRect()
    excerpt.value={text:selected.toString().trim(),left:Math.max(0,Math.min(bounds.width-126,last.left-bounds.left)),
      top:(last.bottom+46<window.innerHeight ? last.bottom+4 : last.top-40)-bounds.top}
  })
}
async function save() {
  if (saving.value || !excerpt.value) return
  const notices=useNotices()
  const text=excerpt.value.text
  saving.value=true
  try {
    const doc=await favoriteDocument(text)
    notices.show('已追加到「'+doc.title+'」')
    if (excerpt.value?.text===text) {
      window.getSelection()?.removeAllRanges()
      stop()
    }
  } catch(e) { notices.failed(e) }
  finally { saving.value=false }
}
onBeforeUnmount(stop)
</script>

<template>
  <div ref="content" class="agent-markdown" :class="{collectible}" @mouseup="track" @keyup="track" @touchend="track" @selectstart="track">
    <template v-for="(block,index) in blocks" :key="index">
      <hr v-if="block.kind==='rule'" />
      <pre v-else-if="block.kind==='code'"><code>{{ block.content }}</code></pre>
      <div v-else-if="block.kind==='table'" class="agent-table-scroll">
        <table>
          <thead><tr>
            <th v-for="(cell,column) in block.head" :key="column" scope="col" :style="{textAlign:block.alignment[column]}">
              <AgentMarkdownInline :text="cell" />
            </th>
          </tr></thead>
          <tbody><tr v-for="(row,number) in block.rows" :key="number">
            <td v-for="(cell,column) in row" :key="column" :style="{textAlign:block.alignment[column]}">
              <AgentMarkdownInline :text="cell" />
            </td>
          </tr></tbody>
        </table>
      </div>
      <component :is="block.start!==undefined ? 'ol' : 'ul'" v-else-if="block.kind==='list'" :start="block.start">
        <li v-for="(item,number) in block.items" :key="number"><AgentMarkdownInline :text="item" /></li>
      </component>
      <component :is="block.kind==='heading' ? 'h'+block.level : block.kind==='quote' ? 'blockquote' : 'p'" v-else>
        <AgentMarkdownInline :text="block.content" />
      </component>
    </template>
    <button v-if="excerpt" type="button" class="save-excerpt" :disabled="saving"
      :style="{left:excerpt.left+'px',top:excerpt.top+'px'}" @pointerdown.prevent @mousedown.prevent @click.stop="save">
      <Bookmark :size="15"/>{{ saving?'收藏中…':'收藏选段' }}
    </button>
  </div>
</template>

<style scoped>
.agent-markdown { line-height:1.76; overflow-wrap:anywhere; }
.agent-markdown > * { margin:0; }
.agent-markdown > * + * { margin-top:.9em; }
.agent-markdown.collectible { position:relative; }
.agent-markdown .save-excerpt { position:absolute; z-index:9; display:flex; align-items:center; gap:5px; white-space:nowrap; padding:6px 11px; border-radius:8px; margin:0; color:var(--text); font-weight:600; background:var(--surface); border:1px solid var(--border); box-shadow:var(--shadow); font-size:.85rem; user-select:none; }
.agent-markdown .save-excerpt:hover { background:var(--soft); }
.agent-markdown hr { height:0; border:0; border-block-start:1px solid var(--border); margin-block:1.25em; }
.agent-markdown :deep(strong) { font-weight:700; }
.agent-markdown :is(h2,h3,h4) { font-weight:720; line-height:1.4; }
.agent-markdown h2 { font-size:1.2em; }
.agent-markdown h3 { font-size:1.08em; }
.agent-markdown h4 { font-size:1em; }
.agent-markdown p { white-space:pre-wrap; }
.agent-markdown :is(ol,ul) { padding-inline-start:1.35em; }
.agent-markdown ul { list-style:disc; }
.agent-markdown ol { list-style:decimal; }
.agent-markdown li + li { margin-top:.22em; }
.agent-markdown :deep(a) { color:var(--accent-ink); text-decoration:underline; text-underline-offset:.16em; }
.agent-markdown blockquote { border-inline-start:2px solid var(--border); color:var(--muted); padding-inline-start:.9em; white-space:pre-wrap; }
.agent-markdown pre { padding:.75em 1em; max-width:100%; overflow:auto; border-radius:8px; background:var(--soft); white-space:pre; }
.agent-markdown :deep(:not(pre) > code) { padding:.1em .25em; border-radius:3px; background:var(--soft); }
.agent-table-scroll { max-width:100%; overflow-x:auto; }
.agent-table-scroll table { width:100%; border-collapse:collapse; text-align:start; }
.agent-table-scroll :is(th,td) { padding:.45em .7em; border-bottom:1px solid var(--border); text-align:start; }
.agent-table-scroll th { background:var(--soft); }
</style>
