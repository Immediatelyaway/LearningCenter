<script setup lang="ts">
import { computed } from 'vue'
import AgentMarkdownInline from './AgentMarkdownInline'
import { parseAgentMarkdown } from './agentMarkdown'

const props = defineProps<{ text:string }>()
const blocks=computed(()=>parseAgentMarkdown(props.text))
</script>

<template>
  <div class="agent-markdown">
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
  </div>
</template>

<style scoped>
.agent-markdown { line-height:1.76; overflow-wrap:anywhere; }
.agent-markdown > * { margin:0; }
.agent-markdown > * + * { margin-top:.9em; }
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
