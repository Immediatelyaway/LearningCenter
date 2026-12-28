<script setup lang="ts">
import { computed, nextTick, ref, useId, watch, onMounted, onBeforeUnmount } from 'vue'
import { GripHorizontal, PanelsTopLeft, GripVertical } from 'lucide-vue-next'
import { lite } from '../../app/edition'

const props=defineProps<{ audio:boolean; count:number; agentVisited:boolean }>()
const active=defineModel<string>({required:true})
const pinned=defineModel<string>('pinned',{required:true})
const root=ref<HTMLElement>()
const bar=ref<HTMLElement>()
const uid=useId()
const drag=ref('')
const ratio=ref(50)
const tabs=computed(()=>{
  const overview={id:'overview',name:props.audio?'音频详情':'简介'}
  const items=[{id:'captions',name:'字幕'}]
  if (props.audio) items.push(overview)
  else items.unshift(overview)
  items.push({id:'vocabulary',name:'词汇'})
  if (!props.audio && !lite) items.push({id:'agent',name:'智能体'})
  return items
})
const top=computed(()=>tabs.value.filter(tab=>tab.id!==pinned.value))
const bottom=computed(()=>tabs.value.find(tab=>tab.id===pinned.value))
const overviewVisited=ref(false)
watch([active,pinned],tabs=>{ if(tabs.includes('overview'))overviewVisited.value=true },{immediate:true})
const mounted=computed(()=>tabs.value.filter(tab=>{
  if (tab.id==='agent') return props.agentVisited
  if(tab.id==='overview')return overviewVisited.value
  return tab.id==='captions' || tab.id===active.value || tab.id===pinned.value
}))
const narrow=ref(false)
const preferRight=ref(false)
const right=computed(()=>preferRight.value && !narrow.value)
let observer:ResizeObserver|undefined
onMounted(()=>{
  const board=root.value?.parentElement
  if(!board)return
  observer=new ResizeObserver(([entry])=>{narrow.value=entry.contentRect.width<850})
  observer.observe(board)
})
onBeforeUnmount(()=>observer?.disconnect())
function split(id:string, beside=false) {
  drag.value=''
  if (!id) return
  preferRight.value=beside
  ratio.value=50
  pinned.value=id
  if (id===active.value) active.value=id==='captions' ? 'overview' : 'captions'
}
function merge() {
  drag.value=''
  const id=pinned.value
  if (id) active.value=id
  pinned.value=''
}
function begin(event:DragEvent,id:string) {
  if (!event.dataTransfer) return
  event.dataTransfer.effectAllowed='move'
  event.dataTransfer.setData('text/plain',id)
  drag.value=id
}
function navigate(event:KeyboardEvent,index:number) {
  if (!['ArrowLeft','ArrowRight','Home','End'].includes(event.key)) return
  event.preventDefault()
  const n=top.value.length
  const next=event.key==='Home'?0:event.key==='End'?n-1:(index+(event.key==='ArrowLeft'?-1:1)+n)%n
  active.value=top.value[next].id
  void nextTick(()=>bar.value?.querySelectorAll('button')[next]?.focus())
}
function resize(percent:number) {
  const limit=right.value ? Math.min(48,Math.max(24,Math.ceil(23000 / Math.max(1, (root.value?.clientWidth || 0)-9)))) : 24
  ratio.value=Math.min(100-limit,Math.max(limit,Math.round(percent)))
}
function move(event:PointerEvent) {
  if (!(event.currentTarget as HTMLElement).hasPointerCapture(event.pointerId)) return
  const rect=root.value?.getBoundingClientRect()
  if(rect && right.value) resize(100*(event.clientX-rect.left)/rect.width)
  else if (rect) resize(100*(event.clientY-rect.top-48)/Math.max(1,rect.height-96))
}
</script>

<template>
  <div ref="root" class="caption-column study-sidebar study-panel study-panels" :class="{split:bottom,beside:bottom && right}"
    :style="bottom && right ? {gridTemplateColumns:'minmax(0,'+ratio+'fr) 9px minmax(0,'+(100-ratio)+'fr)'} : bottom?{gridTemplateRows:'auto minmax(0,'+ratio+'fr) 9px auto minmax(0,'+(100-ratio)+'fr)'}:{}"
    @dragend="drag=''">
    <div class="panel-bar" :class="{merging:drag && drag===pinned}"
      @dragover="drag && drag===pinned && $event.preventDefault()" @drop.prevent="drag && drag===pinned && merge()">
      <div ref="bar" class="study-sidebar-tabs" role="tablist" :aria-label="audio?'音频工作台页面':'视频工作台页面'">
        <button v-for="(tab,index) in top" :id="uid+'-tab-'+tab.id" :key="tab.id" type="button" role="tab" draggable="true"
          :aria-controls="uid+'-panel-'+tab.id" :data-state="active===tab.id?'active':'inactive'"
          :aria-selected="active===tab.id" :tabindex="active===tab.id?0:-1" title="拖到右侧或下方分栏，双击上下分栏"
          @click="active=tab.id" @dblclick="split(tab.id)" @keydown.shift.enter.prevent="split(tab.id,!narrow)" @keydown="navigate($event,index)" @dragstart="begin($event,tab.id)">
          {{ tab.name }}<small v-if="tab.id==='captions' && count">{{ count }}</small>
        </button>
      </div>
    </div>
    <template v-if="bottom">
      <div class="panel-divider" role="separator" :aria-label="right?'调整分栏宽度':'调整分栏高度'" :aria-orientation="right?'vertical':'horizontal'"
        tabindex="0" :aria-valuenow="ratio" :aria-valuemin="24" :aria-valuemax="76"
        @pointerdown.prevent="($event.currentTarget as HTMLElement).setPointerCapture($event.pointerId)"
        @pointermove="move" @keydown.left.prevent="resize(ratio-4)" @keydown.right.prevent="resize(ratio+4)" @keydown.up.prevent="resize(ratio-4)" @keydown.down.prevent="resize(ratio+4)"
        @dblclick="ratio=50"><component :is="right?GripVertical:GripHorizontal" :size="16"/></div>
      <div class="panel-bar secondary">
        <div class="study-sidebar-tabs" role="tablist" aria-label="独立标签">
          <button :id="uid+'-tab-'+bottom.id" type="button" role="tab" draggable="true" aria-selected="true"
            :aria-controls="uid+'-panel-'+bottom.id" data-state="active" title="拖回主标签栏或双击合并"
            @dragstart="begin($event,bottom.id)" @dblclick="merge">{{ bottom.name }}</button>
        </div>
        <button type="button" class="split-action" aria-label="合并分栏" title="合并分栏" @click="merge">
          <PanelsTopLeft :size="16"/>合并
        </button>
      </div>
    </template>
    <div v-for="tab in mounted" v-show="active===tab.id || pinned===tab.id" :id="uid+'-panel-'+tab.id" :key="tab.id"
      role="tabpanel" :aria-labelledby="uid+'-tab-'+tab.id" tabindex="0"
      class="study-sidebar-page" :class="{'overview-page':['overview','vocabulary'].includes(tab.id),'captions-page':tab.id==='captions'}"
      :style="{gridRow:pinned===tab.id && !right?5:2, gridColumn:pinned===tab.id && right?3:1}">
      <slot :name="tab.id" />
    </div>
    <div v-if="drag" class="panel-drop below" @dragover.prevent @drop.prevent.stop="split(drag)">
      下方分栏
    </div>
    <div v-if="drag && !narrow" class="panel-drop to-right" @dragover.prevent @drop.prevent.stop="split(drag,true)">右侧分栏</div>
  </div>
</template>

<style scoped>
.study-panels { display:grid; grid-template-columns:minmax(0,1fr); grid-template-rows:auto minmax(0,1fr); position:relative; }
.panel-bar { display:flex; min-width:0; align-items:center; gap:3px; grid-row:1; border-bottom:1px solid var(--border); }
.panel-bar.secondary { grid-row:4; }
.panel-bar.merging { background:var(--accent-wash); outline:1px dashed var(--accent-ink); outline-offset:-3px; }
.panel-bar .study-sidebar-tabs { min-width:0; flex:1; padding-right:0; scrollbar-width:thin; border-bottom:0; }
.panel-bar [role=tab] { cursor:grab; flex:none }
.split-action { flex:none; display:flex; align-items:center; justify-content:center; gap:4px; font-size:.8rem; min-height:32px; min-width:32px; margin-right:5px; padding:4px; border-radius:6px; color:var(--muted); }
.split-action:hover { background:var(--hover); color:var(--text); }
.panel-divider { grid-row:3; display:grid; place-content:center; cursor:row-resize; touch-action:none; user-select:none; color:var(--muted); background:var(--border); }
.panel-divider:is(:hover,:focus-visible) { background:var(--accent-wash); color:var(--accent-ink); }
.panel-drop { position:absolute; z-index:10; inset:50px 8px 8px; display:grid; place-content:center; border-radius:9px; border:2px dashed var(--accent-ink); background:color-mix(in srgb,var(--surface) 94%,transparent); color:var(--accent-ink); font-weight:600; pointer-events:auto; }
.to-right { left:40%; bottom:43% }
.below { top:60% }
.panel-drop:hover { background:var(--accent-wash) }
.beside .panel-divider { grid-area:1 / 2 / 3 / 3; cursor:col-resize }
.beside .panel-bar.secondary { grid-area:1 / 3 }
.study-panels .captions-page :deep(.caption-list) { min-height:90px; }
@media(max-width:720px) { .study-panels.split { min-height:560px; } }
</style>
