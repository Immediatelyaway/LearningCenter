<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { ChevronDown, ChevronUp, X } from 'lucide-vue-next'
import type { Editor } from '@tiptap/vue-3'
import type { Node } from '@tiptap/pm/model'
import { closeHistory } from '@tiptap/pm/history'
import { Plugin, PluginKey } from '@tiptap/pm/state'
import { Decoration, DecorationSet } from '@tiptap/pm/view'

const props=defineProps<{editor:Editor;doc:Node}>()
const emit=defineEmits<{close:[]}>()
const search=ref<HTMLInputElement>()
const query=ref(''),replacement=ref(''),sensitive=ref(false),index=ref(0),message=ref('')
const key=new PluginKey<DecorationSet>('readerFind')
const matches=computed(()=>{
  const result:{from:number;to:number}[]=[]
  if(!query.value)return result
  const literal=query.value.replace(/[.*+?^$(){}|[\]\\]/g,'\\$&')
  const pattern=new RegExp(literal,sensitive.value?'gu':'giu')
  props.doc.descendants((node,pos)=>{
    if(!node.isTextblock)return
    // Allow a match across inline formatting, never across images, formulas or blocks.
    let text='',base=0
    function flush(){
      for(const m of text.matchAll(pattern)){
        const from=base+m.index!
        result.push({from,to:from+m[0].length})
      }
      text=''
    }
    node.forEach((child,offset)=>{
      if(!child.isText){flush();return}
      if(!text)base=pos+1+offset
      text+=child.text
    })
    flush()
    return false
  })
  return result
})
function focus(){search.value?.focus();search.value?.select()}
defineExpose({focus})
function highlight(scroll=false){
  const {editor}=props
  if(editor.isDestroyed || !editor.state.doc.eq(props.doc))return
  const marks=matches.value.map(({from,to},i)=>Decoration.inline(from,to,{class:i===index.value?'found-current':'found-other'}))
  const tr=editor.state.tr.setMeta(key,DecorationSet.create(editor.state.doc,marks))
  editor.view.dispatch(tr)
  if(scroll)editor.view.dom.querySelector('.found-current')?.scrollIntoView({block:'nearest',inline:'nearest'})
}
function step(delta:number){
  if(!matches.value.length)return
  index.value=(index.value+delta+matches.value.length)%matches.value.length
  highlight(true)
}
function replace(all:boolean){
  const {editor}=props
  const list=matches.value
  if(!list.length || !editor.state.doc.eq(props.doc))return
  const tr=closeHistory(editor.state.tr)
  const items=all?list:[list[index.value]]
  for(let i=items.length-1;i>=0;i--){
    const {from,to}=items[i]
    const marks=tr.doc.resolve(from).nodeAfter?.marks
    if(replacement.value)tr.replaceWith(from,to,tr.doc.type.schema.text(replacement.value,marks))
    else tr.delete(from,to)
  }
  editor.view.dispatch(tr)
  editor.view.dispatch(closeHistory(editor.state.tr))
  message.value='已替换 '+items.length+' 处'
  if(!all && matches.value.length){
    const next=matches.value.findIndex(m=>m.from>=items[0].from+replacement.value.length)
    index.value=Math.max(0,next)
  }
}
onMounted(()=>{
  const {editor}=props
  editor.registerPlugin(new Plugin({
    key,
    state:{
      init:()=>DecorationSet.empty,
      apply:(tr,old)=>tr.getMeta(key)??(tr.docChanged?old.map(tr.mapping,tr.doc):old),
    },
    props:{decorations:state=>key.getState(state)},
  }))
  const {from,to}=editor.state.selection
  if(from<to && to-from<=160 && editor.state.doc.resolve(from).sameParent(editor.state.doc.resolve(to))){
    query.value=editor.state.doc.textBetween(from,to,'','')
  }
  focus()
})
watch([query,sensitive],()=>{index.value=0;message.value=''})
watch(matches,list=>{
  if(index.value>=list.length)index.value=0
  highlight(!!list.length && !!search.value?.parentElement?.contains(document.activeElement))
},{flush:'post'})
onBeforeUnmount(()=>{if(!props.editor.isDestroyed)props.editor.unregisterPlugin(key)})
</script>
<template>
  <div class="find-row" role="search" aria-label="查找和替换" @keydown.esc.stop.prevent="emit('close')">
    <input ref="search" aria-label="查找内容" v-model="query" placeholder="查找内容" @keydown.enter.prevent="!$event.isComposing && step($event.shiftKey?-1:1)">
    <small aria-live="polite">{{matches.length?(index+1)+' / '+matches.length:query?'未找到':'—'}}</small>
    <button title="区分大小写" aria-label="区分大小写" :aria-pressed="sensitive" @click="sensitive=!sensitive">Aa</button>
    <button aria-label="上一处" :disabled="!matches.length" @click="step(-1)"><ChevronUp :size="16"/></button>
    <button aria-label="下一处" :disabled="!matches.length" @click="step(1)"><ChevronDown :size="16"/></button>
    <input class="replacement" aria-label="替换内容" v-model="replacement" placeholder="替换为（留空删除）" @keydown.enter.prevent="!$event.isComposing && replace(false)">
    <button :disabled="!matches.length" @click="replace(false)">替换</button>
    <button class="replace-all" :disabled="!matches.length" @click="replace(true)">全部替换</button>
    <small role="status" v-if="message">{{message}}</small>
    <button aria-label="关闭查找" class="close-find" @click="emit('close')"><X :size="16"/></button>
  </div>
</template>
<style scoped>
.find-row{display:flex;align-items:center;flex-wrap:wrap;gap:4px;padding:6px 10px;flex:none;max-height:30dvh;overflow:auto;color:var(--text);font-size:13px;background:var(--surface);border-bottom:1px solid var(--border)}
.find-row input{width:170px;min-width:85px;max-width:260px;flex:1 1 126px;min-height:30px;padding:3px 8px}
.find-row small{color:var(--muted);padding-inline:3px}
.find-row button{display:flex;align-items:center;height:30px;padding-inline:6px;border-radius:6px}
.find-row button:hover,.find-row button[aria-pressed=true]{background:var(--hover)}
.close-find{margin-left:auto}
@container writing (max-width:685px){
  .find-row{display:grid;grid-template-columns:minmax(0,1fr) repeat(5,auto);padding:6px 8px}
  .find-row input{width:100%;max-width:none;min-width:0}
  .find-row small{font-variant-numeric:tabular-nums;text-align:center}
  .find-row button{justify-content:center;min-height:32px}
  .replacement{grid-column:1/3}
  .replace-all{grid-column:4/6}
  .close-find{grid-column:6;grid-row:1}
  .find-row [role=status]{grid-column:1/-1;text-align:start}
}
@media(prefers-reduced-motion:no-preference){
  .find-row{animation:find-in 120ms ease-out}
  @keyframes find-in{from{opacity:0}}
}
:global(.reading-editor .found-current){background:#f7ae44!important;color:#242118!important}
:global(.reading-editor .found-other){background:#fae8a6!important;color:#242118!important}
</style>
