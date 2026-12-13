<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef } from 'vue'
import { Minus, Plus, Type } from 'lucide-vue-next'
import { api,errorText } from '../../api/http'
import { useSession } from '../../stores/session'
import type { LearningPlan,VideoDrag } from './plans'
import RouteNotes from './RouteNotes.vue'
import { arrow, placement, placedPositions, routeLanes, zoomOrigin,
  type Box, type Lane, type Point, type RouteNode } from './routeLayout'

const props=defineProps<{plan:LearningPlan;branches:Record<string,LearningPlan[]>;back:string;busy:boolean}>()
const emit=defineEmits<{refresh:[]}>()
const storage='plan-layout-v1/'+useSession().user?.id+'/'+props.plan.id
function read():Record<string,Box> {
  try { return JSON.parse(localStorage.getItem(storage)||'{}')||{} } catch { return {} }
}
const positions=shallowRef(read())
const status=ref(''), saving=ref(false), viewport=ref<HTMLElement>()
const lanes=computed(()=>routeLanes(props.plan,props.branches,positions.value))
const preview=shallowRef<ReturnType<typeof placement>>()
const display=computed(()=>lanes.value.map(lane=>{
  const drag=preview.value?.lane===lane ? preview.value : undefined
  const nodes=lane.nodes.map(n=>drag?.node===n ? {...n,x:drag.x,y:drag.y,width:drag.width,height:drag.height} : n)
  const index=new Map(nodes.map(n=>[n.id,n]))
  const paths=(lane.plan.dependencies||[]).flatMap(({from,to})=>{
    const a=index.get(from),b=index.get(to)
    if(!a || !b || (from===drag?.anchor?.id && to===drag.node.id)) return []
    return [{key:from+'/'+to,d:arrow(a,b)}]
  })
  return {lane,nodes,paths,drag}
}))

let timer:ReturnType<typeof setTimeout>
function notify(message:string) {
  status.value=message
  clearTimeout(timer)
  timer=setTimeout(()=>status.value='',4000)
}
async function commit(drop:ReturnType<typeof placement>) {
  const {lane,node,anchor}=drop
  if(saving.value || props.busy || !lanes.value.includes(lane)) return
  positions.value={...positions.value,...placedPositions(drop)}
  try { localStorage.setItem(storage,JSON.stringify(positions.value)) } catch { notify('此设备无法保存布局') }
  const edges=lane.plan.dependencies||[]
  if(!anchor || edges.some(e=>e.from===anchor.id && e.to===node.id)) return
  saving.value=true
  try {
    await api('/learning-plans/'+lane.plan.id,{method:'PATCH',body:{dependencies:[...edges,{from:anchor.id,to:node.id}]}})
    emit('refresh')
  } catch(e) { notify(errorText(e)) } finally { saving.value=false }
}

const origin=ref({x:0,y:0}), scale=ref(1)
const minZoom=.25,maxZoom=3
function local(e:{clientX:number;clientY:number}) {
  const box=viewport.value!.getBoundingClientRect()
  return {x:e.clientX-box.left,y:e.clientY-box.top}
}
function zoom(value:number,focus?:Point,target?:Point) {
  const view=viewport.value!
  // Keep a visible card in frame when the toolbar zooms a sparse map.
  if(!focus) {
    const center={x:view.clientWidth/2,y:view.clientHeight/2}
    let best=Infinity
    for(const lane of lanes.value) for(const n of lane.nodes) {
      const x=origin.value.x+(n.x+n.width/2)*scale.value
      const y=origin.value.y+(lane.top+n.y+n.height/2)*scale.value
      if(x<0 || x>view.clientWidth || y<0 || y>view.clientHeight) continue
      const distance=Math.hypot(x-center.x,y-center.y)
      if(distance<best) { focus={x,y}; best=distance }
    }
    focus ||= center
  }
  const next=Math.min(maxZoom,Math.max(minZoom,value))
  origin.value=zoomOrigin(origin.value,next/scale.value,focus,target)
  scale.value=next
}
function reset() {
  scale.value=1
  origin.value={x:0,y:0}
}
const notes=ref<InstanceType<typeof RouteNotes>>()
const tip=ref<{text:string;x:number;y:number}>()
const tooltip=ref<HTMLElement>()
async function showTitle(e:Event,title:string) {
  const card=e.currentTarget as HTMLElement
  const label=card.querySelector('strong')!
  if(gesture || pinch || (label.scrollWidth<=label.clientWidth && label.scrollHeight<=label.clientHeight)) return
  const box=card.getBoundingClientRect(), view=viewport.value!.getBoundingClientRect()
  tip.value={text:title,x:0,y:0}
  await nextTick()
  if(!tip.value || !tooltip.value) return
  const {offsetHeight:h,offsetWidth:w}=tooltip.value
  tip.value.x=Math.max(5,Math.min(box.left-view.left,view.width-w-5))
  tip.value.y=Math.max(4,Math.min(view.height-h-4,box.top-view.top>h+8 ? box.top-view.top-h-6 : box.bottom-view.top+6))
}
function addNote(e?:MouseEvent) {
  if(e && (e.target as Element).closest('.card,.route-note')) return
  const view=viewport.value!
  const pt=e?local(e):{x:view.clientWidth/2,y:view.clientHeight/2}
  const z=scale.value
  const x=Math.max(0,Math.min(view.clientWidth-202*z,pt.x-101*z))
  const y=Math.max(0,Math.min(view.clientHeight-106*z,pt.y-26*z))
  notes.value?.add({x:(x-origin.value.x)/z,y:(y-origin.value.y)/z})
}
function wheel(e:WheelEvent) {
  tip.value=undefined
  if(gesture || pinch || safariScale) return
  const delta=e.deltaY*(e.deltaMode===1?16:e.deltaMode===2?300:1)
  zoom(scale.value*Math.exp(-Math.max(-.4,Math.min(.4,delta*(e.ctrlKey ? .01 : .002)))),local(e))
}
let safariScale=0
function safariGesture(e:Event) {
  e.preventDefault()
  if(e.type==='gestureend') { safariScale=0; return }
  if(pinch || gesture) return
  if(e.type==='gesturestart') safariScale=scale.value
  const event=e as MouseEvent & {scale:number}
  if(safariScale && event.scale) zoom(safariScale*event.scale,local(event))
}

type Drag={id:number;start:Point;origin:Point;lane?:Lane;node?:RouteNode;external:boolean;moved:boolean;resize:boolean}
let gesture:Drag|undefined
const touches=new Map<number,Point>()
function fingers() {
  const [a,b]=[...touches.values()]
  return {distance:Math.max(1,Math.hypot(a.x-b.x,a.y-b.y)),center:{x:(a.x+b.x)/2,y:(a.y+b.y)/2}}
}
let pinch:ReturnType<typeof fingers>|undefined
const ghost=ref<{title:string;point:Point}>()
function startVideo({event,planId,videoId}:VideoDrag) {
  const lane=lanes.value.find(l=>l.plan.id===planId)
  if(lane) down(event,lane,videoId,true)
}
defineExpose({startVideo})
function down(e:PointerEvent,lane?:Lane,id?:string,external=false,resize=false) {
  tip.value=undefined
  if(e.button!==0 || (gesture && (e.pointerType!=='touch' || gesture.external || external))) return
  const node=lane?.nodes.find(n=>n.id===id)
  if(lane && (!node || lane.locked || saving.value || props.busy) && !touches.size) return
  const target=e.currentTarget as Element
  target.setPointerCapture(e.pointerId)
  const start=local(e)
  if(e.pointerType==='touch' && !external) {
    touches.set(e.pointerId,start)
    if(touches.size>=2) {
      preview.value=undefined
      gesture=undefined
      pinch=fingers()
      return
    }
  }
  gesture={id:e.pointerId,start,origin:origin.value,lane,node,external,moved:false,resize}
}
function move(e:PointerEvent) {
  if(!gesture && !pinch) return
  const point=local(e)
  if(touches.has(e.pointerId)) touches.set(e.pointerId,point)
  if(pinch) {
    const current=fingers()
    zoom(scale.value*current.distance/pinch.distance,pinch.center,current.center)
    pinch=current
    return
  }
  const g=gesture
  if(!g || e.pointerId!==g.id) return
  const dx=point.x-g.start.x,dy=point.y-g.start.y
  if(!g.moved && Math.hypot(dx,dy)<5) return
  g.moved=true
  const {lane,node}=g
  if(!lane || !node) {
    origin.value={x:g.origin.x+dx,y:g.origin.y+dy}
    return
  }
  const view=viewport.value!
  const z=scale.value
  if(g.resize) {
    preview.value={lane,node,anchor:undefined,x:node.x,y:node.y,
      width:Math.max(105,Math.round(node.width+dx/z)),height:Math.max(48,Math.round(node.height+dy/z))}
    return
  }
  if(point.x<0 || point.x>view.clientWidth || point.y<0 || point.y>view.clientHeight) {
    preview.value=undefined
    if(g.external) ghost.value={title:node.title,point}
    return
  }
  ghost.value=undefined
  if(g.external) {
    // Bring the video's own track into view without changing its plan membership.
    const top=origin.value.y+lane.top*z
    if(!preview.value && (top+40*z>view.clientHeight || top+lane.height*z<24*z)) {
      origin.value={...origin.value,y:point.y-(lane.top+node.y+node.height/2)*z}
    }
    preview.value=placement(lane,node,{
      x:(point.x-origin.value.x)/z-node.width/2,
      y:(point.y-origin.value.y)/z-lane.top-node.height/2,
    })
  } else {
    preview.value=placement(lane,node,{x:node.x+dx/z,y:node.y+dy/z})
  }
}
let suppressClick=false
function blockClick(e:MouseEvent) {
  if(!suppressClick || !e.detail) return
  e.preventDefault()
  e.stopImmediatePropagation()
}
function end(e:PointerEvent) {
  touches.delete(e.pointerId)
  const g=gesture
  if(pinch || (g?.id===e.pointerId && g.moved) || (!g && e.pointerType==='touch' && viewport.value?.contains(e.target as Node))) {
    suppressClick=true
    setTimeout(()=>suppressClick=false,0)
  }
  if(touches.size<2) pinch=undefined
  if(!g || g.id!==e.pointerId) return
  gesture=undefined
  ghost.value=undefined
  const drop=preview.value
  preview.value=undefined
  if(e.type==='pointerup' && drop) void commit(drop)
  else if(g.external) origin.value=g.origin
}
onMounted(()=>{
  window.addEventListener('pointermove',move)
  window.addEventListener('pointerup',end)
  window.addEventListener('pointercancel',end)
  window.addEventListener('click',blockClick,true)
  for(const type of ['gesturestart','gesturechange','gestureend']) viewport.value!.addEventListener(type,safariGesture,{passive:false})
})
onBeforeUnmount(()=>{
  clearTimeout(timer)
  window.removeEventListener('pointermove',move)
  window.removeEventListener('pointerup',end)
  window.removeEventListener('pointercancel',end)
  window.removeEventListener('click',blockClick,true)
})
</script>

<template>
  <div class="route-work">
    <div ref="viewport" class="viewport" role="region" aria-label="学习路线" tabindex="0"
      :style="{backgroundPosition:origin.x+'px '+origin.y+'px',backgroundSize:16*scale+'px '+16*scale+'px'}"
      @dblclick="addNote($event)" @wheel.prevent="wheel" @pointerdown="down($event)">
      <div class="world" :style="{transform:'translate('+origin.x+'px,'+origin.y+'px) scale('+scale+')'}">
        <div v-for="{lane,nodes,paths,drag} in display" :data-lane="lane.plan.id" :key="lane.plan.id"
          class="lane" :style="{height:lane.height+'px'}">
          <b>{{ lane.plan.title }} · {{ lane.plan.progressPercent }}%</b>
          <svg aria-hidden="true">
            <defs>
              <marker :id="'tip'+lane.plan.id" markerWidth="7" markerHeight="7" refX="6" refY="3" orient="auto">
                <path d="M0 0 L6 3 L0 6Z" fill="currentColor"/>
              </marker>
            </defs>
            <path v-for="path in paths" :key="path.key" class="wire" :d="path.d" :marker-end="'url(#tip'+lane.plan.id+')'"/>
            <path v-if="drag?.anchor" class="wire snap-preview" :d="arrow(drag.anchor,drag)" :marker-end="'url(#tip'+lane.plan.id+')'"/>
          </svg>
          <component v-for="n in nodes" :key="n.key" :id="'route-'+lane.plan.id+'-'+n.id"
            :is="n.available?'RouterLink':'div'" :to="{path:'/study/'+n.id,query:{back}}" draggable="false"
            class="card" :class="{ready:n.ready&&!n.completed,done:n.completed,target:drag?.anchor?.id===n.id,moving:drag?.node.id===n.id}"
            :style="{left:n.x+'px',top:n.y+'px',width:n.width+'px',height:n.height+'px','--lines':Math.max(1,Math.floor((n.height-28)/17))}"
            @mouseenter="showTitle($event,n.title)" @mouseleave="tip=undefined" @focus="showTitle($event,n.title)" @blur="tip=undefined"
            :aria-label="n.title+' · '+n.percent+'% · '+(n.completed?'已完成':!n.available?'资源不可用':n.ready?'下一步可学':'等待前置视频')"
            @dragstart.prevent @pointerdown.stop="down($event,lane,n.id)">
            <strong>{{ n.title }}</strong>
            <progress :aria-label="n.title+'节点进度'" :value="n.percent" max="100" />
            <span v-if="!lane.locked && !busy" class="resize" title="调整节点大小" @pointerdown.stop.prevent="down($event,lane,n.id,false,true)" @click.stop.prevent></span>
          </component>
        </div>
        <RouteNotes ref="notes" :storage="storage" :scale="scale" :locked="busy" @error="notify"/>
      </div>
    </div>
    <div v-if="tip" ref="tooltip" role="tooltip" :style="{left:tip.x+'px',top:tip.y+'px'}">{{ tip.text }}</div>
    <span v-if="ghost" class="drag-label" :style="{left:ghost.point.x+'px',top:ghost.point.y+'px'}">{{ ghost.title }}</span>
    <div class="zoom" role="group" aria-label="路线缩放">
      <button type="button" aria-label="添加文本标注" title="添加文本标注，也可双击画布空白处" :disabled="busy" @click="addNote()"><Type :size="16"/></button>
      <button type="button" aria-label="缩小路线" :disabled="scale<=minZoom" @click="zoom(scale/1.2)"><Minus :size="16"/></button>
      <button type="button" aria-label="重置路线视图" title="重置路线视图" @click="reset">{{ Math.round(scale*100) }}%</button>
      <button type="button" aria-label="放大路线" :disabled="scale>=maxZoom" @click="zoom(scale*1.2)"><Plus :size="16"/></button>
    </div>
    <small v-if="status" role="status">{{ status }}</small>
  </div>
</template>

<style scoped>
.route-work { position:relative; min-width:0; min-height:0; border-left:1px solid var(--border); }
.viewport { position:absolute; inset:0; overflow:clip; touch-action:none; cursor:grab; user-select:none; -webkit-user-select:none;
  -webkit-touch-callout:none; background:radial-gradient(var(--border) 1px,transparent 1px) var(--surface); }
.viewport:active,.card:active { cursor:grabbing; }
.world { transform-origin:0 0; width:max-content; }
.lane { position:relative; min-width:650px; }
.lane>b { display:inline-block; margin:6px 12px; font-size:12px; padding:3px 6px; background:var(--surface); border-radius:5px; }
.lane svg { position:absolute; inset:0; width:100%; height:100%; overflow:visible; pointer-events:none; color:var(--muted); }
.wire { stroke:currentColor; stroke-width:1.6; fill:none; stroke-dasharray:5 3; animation:travel 1s linear infinite; }
.snap-preview { opacity:.5; stroke:var(--accent); stroke-width:2.2; }
@keyframes travel { to { stroke-dashoffset:-16 } }
@media(prefers-reduced-motion:reduce) { .wire { animation:none } }
.card,.drag-label { position:absolute; padding:0 9px; background:var(--surface); border:1px solid var(--border); border-radius:8px; color:var(--text); font-size:13px; }
.card { box-sizing:border-box; display:grid; grid-template-columns:minmax(0,1fr); gap:7px; align-content:center; text-decoration:none; cursor:grab; }
.card strong,.drag-label { overflow:hidden; white-space:nowrap; text-overflow:ellipsis; }
.card progress { height:4px; pointer-events:none; }
.card.ready,.card.target { border-color:var(--accent); }
.card.done { --accent-fill:var(--success); }
.card.moving,.card.target { z-index:2; box-shadow:0 0 0 4px var(--accent-wash); }
.card.moving { cursor:grabbing; border-color:var(--accent); }
.drag-label { max-width:165px; pointer-events:none; z-index:3; transform:translate(10px,-50%); padding:6px 10px; }
.zoom,.route-work small { position:absolute; bottom:12px; right:12px; display:flex; padding:3px; border-radius:10px; background:var(--surface); border:1px solid var(--border); box-shadow:0 2px 8px #0001; }
.zoom button { display:grid; place-items:center; min-width:32px; height:32px; border-radius:7px; padding:0 6px; font-size:12px; font-variant-numeric:tabular-nums; touch-action:manipulation; }
.zoom button:hover { background:var(--hover); }
.zoom button:disabled { opacity:.4; }
.route-work small { bottom:70px; max-width:90%; padding:8px; color:var(--danger); }
@media(pointer:coarse) { .zoom button { min-width:42px; height:42px; } }
@media(max-width:750px) { .route-work { border-left:0; border-top:1px solid var(--border); } }
.card strong { white-space:normal; overflow-wrap:anywhere; line-height:17px; display:-webkit-box; -webkit-line-clamp:var(--lines); -webkit-box-orient:vertical; }
.resize { position:absolute; bottom:0; right:0; width:18px; height:18px; cursor:nwse-resize; touch-action:none; opacity:0; }
.resize::after { content:""; position:absolute; inset:7px 3px 3px 7px; border:solid var(--muted); border-width:0 2px 2px 0; border-radius:0 0 3px 0; }
.card:hover .resize,.card:focus .resize { opacity:1; }
@media(pointer:coarse) { .resize { width:24px; height:24px; opacity:.75; } .resize::after { inset:12px 3px 3px 12px; } }
[role=tooltip] { position:absolute; z-index:6; max-width:min(370px,95%); padding:8px 12px; border-radius:7px; font-size:13px; line-height:1.5; overflow-wrap:anywhere; pointer-events:none; background:var(--text); color:var(--surface); box-shadow:0 3px 14px #0002; }
.zoom { z-index:5; }
</style>
