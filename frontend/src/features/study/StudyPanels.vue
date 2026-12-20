<script setup lang="ts">
import { computed, nextTick, ref, useId } from 'vue'
import { GripHorizontal, PanelsTopLeft, Rows2 } from 'lucide-vue-next'
import { lite } from '../../app/edition'

const props=defineProps<{ audio:boolean; count:number; agentVisited:boolean; dictationVisited:boolean }>()
const active=defineModel<string>({required:true})
const pinned=defineModel<string>('pinned',{required:true})
const root=ref<HTMLElement>()
const bar=ref<HTMLElement>()
const uid=useId()
const drag=ref('')
const ratio=ref(50)
const tabs=computed(()=>{
  const overview={id:'overview',name:props.audio?'音频详情':'简介'}
  const items=[{id:'captions',name:'字幕'},{id:'dictation',name:'听写'},{id:'transcript',name:'文字稿'}]
  if (props.audio) items.push(overview)
  else items.unshift(overview)
  items.push({id:'vocabulary',name:'词汇'})
  if (!props.audio && !lite) items.push({id:'agent',name:'智能体'})
  return items
})
const top=computed(()=>tabs.value.filter(tab=>tab.id!==pinned.value))
const bottom=computed(()=>tabs.value.find(tab=>tab.id===pinned.value))
const mounted=computed(()=>tabs.value.filter(tab=>{
  if (tab.id==='agent') return props.agentVisited
  if (tab.id==='dictation') return props.dictationVisited
  return ['overview','captions'].includes(tab.id) || tab.id===active.value || tab.id===pinned.value
}))
function split(id:string) {
  drag.value=''
  if (!id || pinned.value===id) return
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
function resize(percent:number) { ratio.value=Math.min(76,Math.max(24,Math.round(percent))) }
function move(event:PointerEvent) {
  if (!(event.currentTarget as HTMLElement).hasPointerCapture(event.pointerId)) return
  const rect=root.value?.getBoundingClientRect()
  if (rect) resize(100*(event.clientY-rect.top-48)/Math.max(1,rect.height-96))
}
</script>

<template>
  <div ref="root" class="caption-column study-sidebar study-panel study-panels" :class="{split:bottom}"
    :style="bottom?{gridTemplateRows:'auto minmax(0,'+ratio+'fr) 9px auto minmax(0,'+(100-ratio)+'fr)'}:{}"
    @dragend="drag=''">
    <div class="panel-bar" :class="{merging:drag && drag===pinned}"
      @dragover="drag && drag===pinned && $event.preventDefault()" @drop.prevent="drag && drag===pinned && merge()">
      <div ref="bar" class="study-sidebar-tabs" role="tablist" :aria-label="audio?'音频工作台页面':'视频工作台页面'">
        <button v-for="(tab,index) in top" :id="uid+'-tab-'+tab.id" :key="tab.id" type="button" role="tab" draggable="true"
          :aria-controls="uid+'-panel-'+tab.id" :data-state="active===tab.id?'active':'inactive'"
          :aria-selected="active===tab.id" :tabindex="active===tab.id?0:-1" title="拖到下方或双击分栏"
          @click="active=tab.id" @dblclick="split(tab.id)" @keydown="navigate($event,index)" @dragstart="begin($event,tab.id)">
          {{ tab.name }}<small v-if="tab.id==='captions' && count">{{ count }}</small>
        </button>
      </div>
      <button class="split-action" type="button" aria-label="分离当前标签" title="将当前标签分到下方" @click="split(active)">
        <Rows2 :size="16"/>
      </button>
    </div>
    <template v-if="bottom">
      <div class="panel-divider" role="separator" aria-label="调整分栏高度" aria-orientation="horizontal"
        tabindex="0" :aria-valuenow="ratio" :aria-valuemin="24" :aria-valuemax="76"
        @pointerdown.prevent="($event.currentTarget as HTMLElement).setPointerCapture($event.pointerId)"
        @pointermove="move" @keydown.up.prevent="resize(ratio-4)" @keydown.down.prevent="resize(ratio+4)"
        @dblclick="ratio=50"><GripHorizontal :size="16"/></div>
      <div class="panel-bar secondary">
        <div class="study-sidebar-tabs" role="tablist" aria-label="独立标签">
          <button :id="uid+'-tab-'+bottom.id" type="button" role="tab" draggable="true" aria-selected="true"
            :aria-controls="uid+'-panel-'+bottom.id" data-state="active" title="拖回上方或双击合并"
            @dragstart="begin($event,bottom.id)" @dblclick="merge">{{ bottom.name }}</button>
        </div>
        <button type="button" class="split-action" aria-label="合并分栏" title="合并分栏" @click="merge">
          <PanelsTopLeft :size="16"/>合并
        </button>
      </div>
    </template>
    <div v-for="tab in mounted" v-show="active===tab.id || pinned===tab.id" :id="uid+'-panel-'+tab.id" :key="tab.id"
      role="tabpanel" :aria-labelledby="uid+'-tab-'+tab.id" tabindex="0"
      class="study-sidebar-page" :class="{'overview-page':['overview','vocabulary'].includes(tab.id),'captions-page':['captions','dictation'].includes(tab.id)}"
      :style="{gridRow:pinned===tab.id?5:2}">
      <slot :name="tab.id" />
    </div>
    <div v-if="drag && drag!==pinned" class="panel-drop" @dragover.prevent @drop.prevent.stop="split(drag)">
      放到这里分栏显示
    </div>
  </div>
</template>

<style scoped>
.study-panels { display:grid; grid-template-columns:minmax(0,1fr); grid-template-rows:auto minmax(0,1fr); position:relative; }
.panel-bar { display:flex; min-width:0; align-items:center; gap:3px; grid-row:1; border-bottom:1px solid var(--border); }
.panel-bar.secondary { grid-row:4; }
.panel-bar.merging { background:var(--accent-wash); outline:1px dashed var(--accent-ink); outline-offset:-3px; }
.panel-bar .study-sidebar-tabs { min-width:0; flex:1; padding-right:0; scrollbar-width:thin; border-bottom:0; }
.panel-bar [role=tab] { cursor:grab; }
.split-action { flex:none; display:flex; align-items:center; justify-content:center; gap:4px; font-size:.8rem; min-height:32px; min-width:32px; margin-right:5px; padding:4px; border-radius:6px; color:var(--muted); }
.split-action:hover { background:var(--hover); color:var(--text); }
.panel-divider { grid-row:3; display:grid; place-content:center; cursor:row-resize; touch-action:none; user-select:none; color:var(--muted); background:var(--border); }
.panel-divider:is(:hover,:focus-visible) { background:var(--accent-wash); color:var(--accent-ink); }
.panel-drop { position:absolute; z-index:10; inset:46% 8px 8px; display:grid; place-content:center; border-radius:9px; border:2px dashed var(--accent-ink); background:color-mix(in srgb,var(--surface) 94%,transparent); color:var(--accent-ink); font-weight:600; pointer-events:auto; }
.study-panels .captions-page :deep(.caption-list) { min-height:90px; }
@media(max-width:720px) { .study-panels.split { min-height:560px; } }
</style>
