<script setup lang="ts">
import {computed,nextTick,onMounted,onBeforeUnmount,ref,watch} from 'vue'
import type {Editor,ChainedCommands} from '@tiptap/core'
import {TextSelection,Selection} from '@tiptap/pm/state'
import {closeHistory} from '@tiptap/pm/history'
import {DropdownMenuRoot,DropdownMenuTrigger,DropdownMenuPortal,DropdownMenuContent,DropdownMenuItem} from 'reka-ui'
import {GripVertical,ArrowUp,ArrowDown,Merge,Plus} from 'lucide-vue-next'
import {paragraphSeparator} from './import/format'

const props=defineProps<{editor:Editor;revision:number}>()
const holder=ref<HTMLElement>()
const top=ref(0)
const open=ref(false)
const block=computed(()=>{
  void props.revision
  const {doc,selection}=props.editor.state
  const pos=selection.$from.depth ? selection.$from.before(1) : selection.from
  const node=doc.nodeAt(pos)
  if(!node)return
  const previous=doc.resolve(pos).nodeBefore
  const after=pos+node.nodeSize
  return {pos,node,previous,after,next:doc.resolve(after).nodeAfter}
})
function position(){
  const current=block.value, parent=holder.value?.offsetParent
  if(!current || !(parent instanceof HTMLElement))return
  const dom=props.editor.view.nodeDOM(current.pos)
  if(dom instanceof Element)top.value=dom.getBoundingClientRect().top-parent.getBoundingClientRect().top
}
watch(()=>props.revision,position,{flush:'post'})
let observer:ResizeObserver|undefined
onMounted(()=>{
  observer=new ResizeObserver(position)
  observer.observe(props.editor.view.dom)
  void nextTick(position)
})
onBeforeUnmount(()=>observer?.disconnect())

const selectedBreaks=computed(()=>{
  void props.revision
  const {selection,doc}=props.editor.state
  if(!(selection instanceof TextSelection)||selection.empty||selection.$from.depth!==1||selection.$to.depth!==1)return []
  const breaks:number[]=[]
  const start=selection.$from.before(1),end=selection.$to.before(1)
  if(start===end)return []
  for(let pos=start;pos<=end;){
    const node=doc.nodeAt(pos)
    if(node?.type.name!=='paragraph')return []
    if(pos>start && pos+1<selection.to)breaks.push(pos)
    pos+=node.nodeSize
  }
  return breaks
})
function mergeParagraphs(breaks:number[]){
  if(!breaks.length)return
  const {state,view}=props.editor
  const tr=closeHistory(state.tr)
  // Work backwards so each seam still has its original position and inline marks.
  for(const pos of breaks.slice().reverse()){
    const edge=tr.doc.resolve(pos)
    if(edge.nodeBefore?.type.name!=='paragraph'||edge.nodeAfter?.type.name!=='paragraph')return
    const left=edge.nodeBefore.textContent,right=edge.nodeAfter.textContent
    tr.join(pos)
    if(left && right && paragraphSeparator(left,right))tr.insertText(' ',pos-1)
  }
  view.dispatch(tr.scrollIntoView())
  view.focus()
}
let restoreEditor=false
function closeMenu(event:Event){
  if(!restoreEditor)return
  event.preventDefault()
  restoreEditor=false
  props.editor.view.focus()
}
function edit(action:'up'|'down'|'join'|'before'|'after'){
  const current=block.value
  if(!current)return
  const {pos,node,previous,after,next}=current
  const {state,view}=props.editor
  const tr=closeHistory(state.tr)
  let cursor:number
  if(action==='up'||action==='down'){
    if(action==='up'?!previous:!next)return
    const destination=action==='up'?pos-previous!.nodeSize:pos+next!.nodeSize
    tr.delete(pos,after).insert(destination,node)
    cursor=destination+Math.max(1,state.selection.from-pos)
  }else if(action==='join'){
    restoreEditor=true
    mergeParagraphs([pos])
    return
  }else{
    const where=action==='before'?pos:after
    tr.insert(where,state.schema.nodes.paragraph.create())
    cursor=where+1
  }
  tr.setSelection(Selection.near(tr.doc.resolve(cursor))).scrollIntoView()
  restoreEditor=true
  view.dispatch(tr)
  view.focus()
}

const inserts=[
  {label:'一级标题',alias:'h1',run:(chain:ChainedCommands)=>chain.setHeading({level:1})},
  {label:'二级标题',alias:'h2',run:(chain:ChainedCommands)=>chain.setHeading({level:2})},
  {label:'三级标题',alias:'h3',run:(chain:ChainedCommands)=>chain.setHeading({level:3})},
  {label:'无序列表',alias:'ul bullet',run:(chain:ChainedCommands)=>chain.toggleBulletList()},
  {label:'有序列表',alias:'ol numbered',run:(chain:ChainedCommands)=>chain.toggleOrderedList()},
  {label:'引用',alias:'quote',run:(chain:ChainedCommands)=>chain.toggleBlockquote()},
  {label:'代码块',alias:'code',run:(chain:ChainedCommands)=>chain.setCodeBlock()},
  {label:'表格',alias:'table',run:(chain:ChainedCommands)=>chain.insertTable({rows:3,cols:3,withHeaderRow:true})},
]
const query=computed(()=>{
  void props.revision
  const sel=props.editor.state.selection
  if(!(sel instanceof TextSelection)||!sel.empty||sel.$from.depth!==1||sel.$from.parent.type.name!=='paragraph'||
    sel.$from.parentOffset!==sel.$from.parent.content.size)return
  return /^[/／]([\p{L}\d]{0,12})$/u.exec(sel.$from.parent.textContent)?.[1]?.toLowerCase()
})
const dismissed=ref(false),choice=ref(0)
const matches=computed(()=>query.value==null||dismissed.value?[]:inserts.filter(o=>o.label.includes(query.value!)||o.alias.includes(query.value!)))
watch([query,()=>block.value?.pos],()=>{dismissed.value=false;choice.value=0},{flush:'sync'})
function insert(index:number){
  const item=matches.value[index]
  if(!item || query.value==null)return
  const {state,view}=props.editor
  const pos=state.selection.$from.start()
  // Run deletion and formatting on the same transaction so Undo restores the typed command.
  const chain=props.editor.chain().command(({tr})=>{closeHistory(tr);return true}).deleteRange({from:pos,to:state.selection.to})
  item.run(chain).run()
  view.focus()
}
function keydown(event:KeyboardEvent){
  if(event.isComposing||event.keyCode===229||props.editor.view.composing||!matches.value.length)return false
  if(event.key==='ArrowDown'||event.key==='ArrowUp')choice.value=(choice.value+(event.key==='ArrowDown'?1:-1)+matches.value.length)%matches.value.length
  else if(event.key==='Enter' && !event.shiftKey)insert(choice.value)
  else if(event.key==='Escape')dismissed.value=true
  else return false
  event.preventDefault()
  return true
}
defineExpose({keydown,selectedBreaks,mergeSelected:()=>mergeParagraphs(selectedBreaks.value)})
</script>
<template>
  <div v-if="block" ref="holder" class="block-controls" :style="{top:top+'px'}">
    <DropdownMenuRoot v-model:open="open">
      <DropdownMenuTrigger class="block-grip" aria-label="段落操作" title="段落操作"><GripVertical :size="16"/></DropdownMenuTrigger>
      <DropdownMenuPortal><DropdownMenuContent class="block-options" align="start" :side-offset="4" @close-auto-focus="closeMenu">
        <DropdownMenuItem @select="edit('before')"><Plus/>在上方插入段落</DropdownMenuItem>
        <DropdownMenuItem @select="edit('after')"><Plus/>在下方插入段落</DropdownMenuItem>
        <DropdownMenuItem :disabled="!block.previous" @select="edit('up')"><ArrowUp/>上移一块</DropdownMenuItem>
        <DropdownMenuItem :disabled="!block.next" @select="edit('down')"><ArrowDown/>下移一块</DropdownMenuItem>
        <DropdownMenuItem :disabled="block.previous?.type.name!=='paragraph'||block.node.type.name!=='paragraph'" @select="edit('join')"><Merge/>与上一段合并</DropdownMenuItem>
      </DropdownMenuContent></DropdownMenuPortal>
    </DropdownMenuRoot>
    <div v-if="matches.length" class="slash-options block-options" role="listbox" aria-label="插入内容块">
      <button v-for="(item,index) in matches" :key="item.label" type="button" role="option" :aria-selected="choice===index" @mousedown.prevent @click="insert(index)">{{item.label}}</button>
    </div>
  </div>
</template>
<style scoped>
.block-controls{position:absolute;left:0;z-index:3;transform:translateX(-100%);padding-right:2px}
.block-grip{display:grid;place-items:center;width:21px;height:24px;border-radius:5px;color:var(--muted)}
.block-grip:hover,.block-grip[data-state=open]{background:var(--hover);color:var(--text)}
.block-options{z-index:70;min-width:9rem;padding:4px;background:var(--surface);color:var(--text);border:1px solid var(--border);border-radius:9px;box-shadow:var(--shadow)}
.block-options :is([role=menuitem],button){width:100%;display:flex;align-items:center;gap:8px;padding:5px 9px;border-radius:5px;font-size:13px;cursor:pointer}
.block-options [data-disabled]{opacity:.4;cursor:default}
.block-options [data-highlighted],.block-options button:hover,.block-options [aria-selected=true]{background:var(--hover);outline:none}
.block-options svg{width:15px;height:15px}
.slash-options{position:absolute;left:100%;top:1.6em;max-height:min(230px,32dvh);overflow:auto}
</style>
