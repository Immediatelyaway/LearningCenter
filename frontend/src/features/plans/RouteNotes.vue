<script setup lang="ts">
import { nextTick,ref } from 'vue'
import { GripHorizontal,X } from 'lucide-vue-next'
import type { Point } from './routeLayout'

interface Note extends Point { plain?:boolean; id:string; text:string; width:number; height:number }
const props=defineProps<{storage:string;scale:number;locked:boolean}>()
const emit=defineEmits<{error:[message:string]}>()
const key=props.storage+'/annotations'
function read():Note[] {
  try {
    const data=JSON.parse(localStorage.getItem(key)||'[]')
    return Array.isArray(data)?data:[]
  } catch {return []}
}
const notes=ref(read())
const inputs=new Map<string,HTMLTextAreaElement>()
function save() {
  try {localStorage.setItem(key,JSON.stringify(notes.value))}
  catch {emit('error','标注未能保存到此设备')}
}
function add(point:Point,plain:boolean) {
  if(props.locked) return
  const id=crypto.randomUUID?.() || String(Date.now())
  const note={...point,id,plain,text:'',width:202,height:plain?70:106}
  while(notes.value.some(n=>Math.abs(n.x-note.x)<10 && Math.abs(n.y-note.y)<10)) {
    note.x+=24
    note.y+=24
  }
  notes.value.push(note)
  save()
  nextTick(()=>inputs.get(id)?.focus())
}
defineExpose({add})
function remove(id:string) {
  notes.value=notes.value.filter(n=>n.id!==id)
  save()
}
let drag:{pid:number;start:Note;dx:number;dy:number;resize:boolean}|undefined
function begin(e:PointerEvent,n:Note,resize=false) {
  if(e.button!==0 || props.locked) return
  const target=e.currentTarget as HTMLElement
  target.setPointerCapture(e.pointerId)
  drag={pid:e.pointerId,start:{...n},dx:e.clientX,dy:e.clientY,resize}
}
function move(e:PointerEvent,n:Note) {
  if(!drag || drag.pid!==e.pointerId) return
  const dx=(e.clientX-drag.dx)/props.scale, dy=(e.clientY-drag.dy)/props.scale
  const {start,resize}=drag
  if(resize) {
    n.width=Math.max(120,start.width+dx)
    n.height=Math.max(70,start.height+dy)
  } else {
    n.x=start.x+dx
    n.y=start.y+dy
  }
}
function end(e:PointerEvent,n:Note) {
  if(!drag || drag.pid!==e.pointerId) return
  if(e.type==='pointercancel') Object.assign(n,drag.start)
  drag=undefined
  save()
}
</script>
<template>
  <div v-for="n in notes" :key="n.id" class="route-note" :class="{plain:n.plain}"
    :style="{left:n.x+'px',top:n.y+'px',width:n.width+'px',height:n.height+'px'}"
    @pointerdown.stop @dblclick.stop @wheel.stop @pointermove="move($event,n)" @pointerup="end($event,n)" @pointercancel="end($event,n)">
    <header @pointerdown="begin($event,n)" title="拖动标注">
      <GripHorizontal :size="16"/>
      <button v-if="!locked" type="button" aria-label="删除标注" @pointerdown.stop @click="remove(n.id)"><X :size="14"/></button>
    </header>
    <textarea v-model="n.text" :ref="el=>el?inputs.set(n.id,el as HTMLTextAreaElement):inputs.delete(n.id)"
      :readonly="locked" :aria-label="n.plain?'路线标注':'路线便利贴'" :placeholder="n.plain?'输入文字…':'写下便利贴…'" @input="nextTick(save)" />
    <span v-if="!locked" class="note-size" title="调整标注大小" @pointerdown="begin($event,n,true)"></span>
  </div>
</template>
<style scoped>
.route-note { position:absolute; z-index:3; display:flex; flex-direction:column; color:var(--text); background:color-mix(in srgb,var(--surface) 86%,#ffc439); border:1px solid color-mix(in srgb,var(--border) 66%,#ffa500); box-shadow:0 2px 6px #0001; border-radius:8px; }
.route-note:focus-within { z-index:4; border-color:var(--accent); }
header { display:flex; position:relative; align-items:center; justify-content:center; height:26px; flex:none; color:var(--muted); cursor:grab; touch-action:none; }
button { display:grid; place-items:center; position:absolute; right:0; width:28px; height:26px; }
button:hover { color:var(--danger); }
textarea { min-height:0; flex:1; resize:none; background:none; width:100%; padding:0 10px 9px; border:0; outline:none; color:inherit; font-size:14px; line-height:1.5; user-select:text; -webkit-user-select:text; }
.note-size { position:absolute; right:0; bottom:0; width:20px; height:20px; cursor:nwse-resize; touch-action:none; }
.note-size::after { content:""; position:absolute; inset:8px 4px 4px 8px; border:solid var(--muted); border-width:0 2px 2px 0; }
.route-note.plain,.plain textarea { background:transparent; border:none; box-shadow:none; outline:none; }
.plain textarea { font:inherit; padding-inline:4px; }
.plain:not(:hover):not(:focus-within) :is(header,.note-size) { opacity:0; }
</style>
