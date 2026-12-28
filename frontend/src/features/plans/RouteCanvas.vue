<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, shallowRef, watch } from 'vue'
import { Hand, SquareDashedMousePointer, Minus, Plus, Type, StickyNote, Link2, Unlink2 } from 'lucide-vue-next'
import { api,errorText } from '../../api/http'
import { useSession } from '../../stores/session'
import UiDialog from "../../components/UiDialog.vue"
import UiButton from "../../components/UiButton.vue"
import { timestamp } from "../../app/format"
import type { Video } from "../../types/model"
import { createsCycle, type Edge, directVideos, type LearningPlan,type VideoDrag } from './plans'
import RouteNotes from './RouteNotes.vue'
import { moveSelection, routeSelection, arrow, placement, placedPositions, routeLanes, zoomOrigin,
  type Box, type Lane, type Point, type RouteNode } from './routeLayout'

const props=defineProps<{plan:LearningPlan;branches:Record<string,LearningPlan[]>;back:string;busy:boolean;editing?:boolean}>()
const emit=defineEmits<{edges:[edges:Edge[]]; refresh:[]; hover:[id?:string]; group:[child:LearningPlan,ids:string[]]}>()
const storage='plan-layout-v1/'+useSession().user?.id+'/'+props.plan.id
function read():Record<string,Box> {
  try { return JSON.parse(localStorage.getItem(storage)||'{}')||{} } catch { return {} }
}
const positions=shallowRef(read())
const status=ref(''), saving=ref(false), viewport=ref<HTMLElement>()
const lanes=computed(()=>routeLanes(props.plan,props.branches,positions.value))
const preview=shallowRef<ReturnType<typeof placement>>()
const selected=shallowRef(new Set<string>())
const moving=shallowRef<Record<string,Box>>({})
const marquee=ref<{left:number;top:number;width:number;height:number}>()
const mode=ref<'pan'|'select'>(matchMedia('(pointer:coarse)').matches?'pan':'select')
function world(pt:Point) {
  return {x:(pt.x-origin.value.x)/scale.value,y:(pt.y-origin.value.y)/scale.value}
}
function groupTarget(e:PointerEvent,g:Drag) {
  if(!g.lane || !g.node || g.resize || props.busy) return
  const id=document.elementFromPoint(e.clientX,e.clientY)?.closest<HTMLElement>('[data-drop-plan]')?.dataset.dropPlan
  const children=props.branches[g.lane.plan.id]||[]
  const child=children.find(c=>c.id===id)
  if(!child) return
  const ids=(g.group||[g.node]).map(n=>n.id)
  const free=new Set(directVideos(g.lane.plan,children).map(v=>v.id))
  if(ids.every(v=>free.has(v)) && (!g.group || g.group.every(n=>g.lane!.nodes.includes(n)))) return {child,ids}
}
const display=computed(()=>lanes.value.map(lane=>{
  const drag=preview.value?.lane===lane ? preview.value : undefined
  const nodes=lane.nodes.map(n=>drag?.node===n ? {...n,x:drag.x,y:drag.y,width:drag.width,height:drag.height} : moving.value[n.key] ? {...n,...moving.value[n.key]} : n)
  const index=new Map(nodes.map(n=>[n.id,n]))
  const paths=(lane.plan.dependencies||[]).flatMap(({from,to})=>{
    const a=index.get(from),b=index.get(to)
    if(!a || !b || (from===drag?.anchor?.id && to===drag.node.id)) return []
    return [{key:lane.plan.id+'/'+from+'/'+to,from,to,label:a.title+' → '+b.title,d:arrow(a,b)}]
  })
  return {lane,nodes,paths,drag}
}))

let timer:ReturnType<typeof setTimeout>
function notify(message:string) {
  status.value=message
  clearTimeout(timer)
  timer=setTimeout(()=>status.value='',4000)
}
function savePositions(changes:Record<string,Box>) {
  positions.value={...positions.value,...changes}
  try { localStorage.setItem(storage,JSON.stringify(positions.value)) } catch { notify('此设备无法保存布局') }
}
function commit(drop:ReturnType<typeof placement>) {
  const {lane,node,anchor}=drop
  if(saving.value || props.busy || !lanes.value.includes(lane)) return
  savePositions(placedPositions(drop))
  const edges=lane.plan.dependencies||[]
  if(!anchor || edges.some(e=>e.from===anchor.id && e.to===node.id)) return
  void saveEdges(lane,[...edges,{from:anchor.id,to:node.id}])
}
async function saveEdges(lane:Lane,dependencies:Edge[]) {
  if(lane.locked || saving.value || props.busy) return
  if(props.editing) {
    emit('edges',dependencies)
    return
  }
  saving.value=true
  status.value=''
  try {
    await api('/learning-plans/'+lane.plan.id,{method:'PATCH',body:{dependencies}})
    // Keep the remaining cards in place when an automatic column disappears.
    if(dependencies.length < (lane.plan.dependencies?.length || 0)) {
      savePositions(Object.fromEntries(lane.nodes.map(({key,x,y,width,height})=>[key,{x,y,width,height}])))
    }
    picked.value=undefined
    emit('refresh')
  } catch(e) { notify(errorText(e)) } finally { saving.value=false }
}

type Wire = (typeof display.value)[number]['paths'][number]
const picked=shallowRef<{lane:Lane;wire:Wire;point:Point}>()
watch(lanes,()=>picked.value=undefined)
function pickWire(e:MouseEvent|KeyboardEvent,lane:Lane,wire:Wire) {
  if(lane.locked || saving.value || props.busy || pinch) return
  // Mobile browsers may suppress the click following a drag, even for the next tap.
  const tap=e instanceof PointerEvent && e.type==='pointerup'
  if(tap ? e.button!==0 || gesture?.id!==e.pointerId || gesture.moved : gesture) return
  const target=e.currentTarget as SVGPathElement
  target.focus({preventScroll:true})
  const box=target.getBoundingClientRect()
  const point=local(tap ? e : {clientX:box.left+box.width/2,clientY:box.top+box.height/2})
  point.y+=point.y>viewport.value!.clientHeight-62 ? -58 : 14
  first.value=''
  selected.value=new Set()
  picked.value={lane,wire,point}
}
function unlink(key:string) {
  if(!picked.value || picked.value.wire.key!==key) return
  const {lane,wire}=picked.value
  if(!lanes.value.includes(lane)) return
  const edges=lane.plan.dependencies || []
  const remaining=edges.filter(e=>e.from!==wire.from || e.to!==wire.to)
  if(remaining.length<edges.length) void saveEdges(lane,remaining)
}
function escapeWire(e:KeyboardEvent) {
  if(!picked.value) return
  e.stopPropagation()
  picked.value=undefined
  viewport.value?.focus({preventScroll:true})
}

const origin=ref({x:0,y:0}), scale=ref(1)
const minZoom=.25,maxZoom=3
function local(e:{clientX:number;clientY:number}) {
  const box=viewport.value!.getBoundingClientRect()
  return {x:e.clientX-box.left,y:e.clientY-box.top}
}
function zoom(value:number,focus?:Point,target?:Point) {
  picked.value=undefined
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
  picked.value=undefined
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
const info=shallowRef<RouteNode>()
const video=shallowRef<Video>()
const infoError=ref('')
const infoOpen=computed({get:()=>!!info.value,set:visible=>{if(!visible) info.value=undefined}})
const linking=ref(false)
const first=ref('')
watch(()=>props.editing,()=>{linking.value=false; first.value=''; selected.value=new Set()})
watch(()=>props.plan.videos,items=>{if(!items.some(v=>v.id===first.value)) first.value=''})
async function activate(n:RouteNode) {
  picked.value=undefined
  tip.value=undefined
  if(props.editing && linking.value) {
    if(props.busy) return
    const from=first.value,to=n.id
    first.value=from?'':to
    if(!from || from===to) return
    const edges=props.plan.dependencies||[]
    const remaining=edges.filter(e=>e.from!==from||e.to!==to)
    if(remaining.length!==edges.length) emit('edges',remaining)
    else if(createsCycle(edges,from,to)) notify('这条关系会形成循环，请选择其他视频。')
    else emit('edges',[...edges,{from,to}])
    return
  }
  info.value=n
  video.value=undefined
  infoError.value=''
  if(!n.available) return
  try {
    const data=await api<Video>('/videos/'+n.id)
    if(info.value===n) video.value=data
  } catch(e) { if(info.value===n) infoError.value=errorText(e) }
}
function addNote(e?:MouseEvent,plain=true) {
  if(e && (e.target as Element).closest('.card,.route-note,.wire-hit')) return
  picked.value=undefined
  const view=viewport.value!
  const pt=e?local(e):{x:view.clientWidth/2,y:view.clientHeight/2}
  const z=scale.value
  const x=Math.max(0,Math.min(view.clientWidth-202*z,pt.x-101*z))
  const y=Math.max(0,Math.min(view.clientHeight-106*z,pt.y-26*z))
  notes.value?.add({x:(x-origin.value.x)/z,y:(y-origin.value.y)/z},plain)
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

type Drag={select:boolean;group?:RouteNode[];id:number;start:Point;origin:Point;lane?:Lane;node?:RouteNode;external:boolean;moved:boolean;resize:boolean}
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
  if((e.button!==0 && (e.button!==1 || lane)) || (gesture && (e.pointerType!=='touch' || gesture.external || external))) return
  const node=lane?.nodes.find(n=>n.id===id)
  if(lane && (!node || lane.locked || saving.value || props.busy) && !touches.size) return
  // Capture taps on the wire itself while leaving drag and pinch with the viewport.
  const target=(e.target as Element).closest('.wire-hit') || e.currentTarget as Element
  target.setPointerCapture(e.pointerId)
  const start=local(e)
  if(e.pointerType==='touch' && !external) {
    touches.set(e.pointerId,start)
    if(touches.size>=2) {
      preview.value=undefined
      marquee.value=undefined
      moving.value={}
      gesture=undefined
      pinch=fingers()
      return
    }
  }
  const select=!lane && e.button===0 && (mode.value==='select' || e.shiftKey)
  if((node && !selected.value.has(node.key)) || select) selected.value=new Set()
  const group=node && !resize && selected.value.size>1
    ? lanes.value.flatMap(l=>l.nodes.filter(n=>selected.value.has(n.key))) : undefined
  gesture={select,group,id:e.pointerId,start,origin:origin.value,lane,node,external,moved:false,resize}
}
// Pointer capture keeps events on the source link while the list scrolls underneath.
let scrollFrame=0
function scrollTree(e:PointerEvent,g:Drag) {
  cancelAnimationFrame(scrollFrame)
  const panel=viewport.value?.closest('.plan-split')?.querySelector<HTMLElement>('.plan-details')
  if(!panel || panel.scrollHeight<=panel.clientHeight) return
  const rect=panel.getBoundingClientRect()
  if(e.clientX<rect.left || e.clientX>rect.right || e.clientY<rect.top || e.clientY>rect.bottom) return
  const edge=Math.min(48,rect.height/4)
  const speed=Math.max(0,e.clientY-rect.bottom+edge)-Math.max(0,rect.top+edge-e.clientY)
  if(!speed) return
  function tick() {
    if(gesture!==g || !panel) return
    const before=panel.scrollTop
    panel.scrollTop+=Math.sign(speed)*Math.ceil(Math.abs(speed)/4)
    if(panel.scrollTop===before) return
    const target=groupTarget(e,g)
    emit('hover',target?.child.id)
    if(ghost.value) ghost.value.title=target?'加入「'+target.child.title+'」':g.node!.title
    scrollFrame=requestAnimationFrame(tick)
  }
  scrollFrame=requestAnimationFrame(tick)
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
    if(g.select) {
      marquee.value={left:Math.min(point.x,g.start.x),top:Math.min(point.y,g.start.y),width:Math.abs(dx),height:Math.abs(dy)}
      selected.value=routeSelection(lanes.value,world(g.start),world(point))
    } else origin.value={x:g.origin.x+dx,y:g.origin.y+dy}
    return
  }
  if(!g.resize) scrollTree(e,g)
  const view=viewport.value!
  const z=scale.value
  if(g.resize) {
    preview.value={lane,node,anchor:undefined,x:node.x,y:node.y,
      width:Math.max(105,Math.round(node.width+dx/z)),height:Math.max(48,Math.round(node.height+dy/z))}
    return
  }
  if(point.x<0 || point.x>view.clientWidth || point.y<0 || point.y>view.clientHeight) {
    preview.value=undefined
    const target=groupTarget(e,g)
    emit('hover',target?.child.id)
    moving.value={}
    if(g.external || target) ghost.value={title:target?'加入「'+target.child.title+'」':node.title,point}
    return
  }
  emit('hover')
  ghost.value=undefined
  if(g.group && !g.external) {
    moving.value=moveSelection(g.group,dx/z,dy/z)
    return
  }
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
  if(!suppressClick || !e.detail || !(e.target as Element).closest('.card,.plan-video-row')) return
  e.preventDefault()
  e.stopImmediatePropagation()
}
function end(e:PointerEvent) {
  touches.delete(e.pointerId)
  const g=gesture
  if(pinch || (g?.id===e.pointerId && g.moved) || (!g && e.pointerType==='touch' && viewport.value?.contains(e.target as Node) && !(e.target as Element).closest('.card'))) {
    suppressClick=true
    setTimeout(()=>suppressClick=false,0)
  }
  if(touches.size<2) pinch=undefined
  if(!g || g.id!==e.pointerId) return
  cancelAnimationFrame(scrollFrame)
  gesture=undefined
  ghost.value=undefined
  emit('hover')
  marquee.value=undefined
  const batch=moving.value
  moving.value={}
  const drop=preview.value
  preview.value=undefined
  const target=g.moved && e.type==='pointerup' && groupTarget(e,g)
  if(target) {
    selected.value=new Set()
    origin.value=g.origin
    emit('group',target.child,target.ids)
  } else if(e.type==='pointerup' && Object.keys(batch).length) savePositions(batch)
  else if(e.type==='pointerup' && drop) commit(drop)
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
  cancelAnimationFrame(scrollFrame)
  clearTimeout(timer)
  window.removeEventListener('pointermove',move)
  window.removeEventListener('pointerup',end)
  window.removeEventListener('pointercancel',end)
  window.removeEventListener('click',blockClick,true)
})
</script>

<template>
  <div class="route-work" @keydown.esc="escapeWire">
    <div ref="viewport" class="viewport" :class="{selecting:mode==='select'}" role="region" aria-label="学习路线" tabindex="0"
      :style="{backgroundPosition:origin.x+'px '+origin.y+'px',backgroundSize:16*scale+'px '+16*scale+'px'}"
      @dblclick="addNote($event)" @wheel.prevent="wheel" @pointerdown.capture="picked=undefined" @pointerdown="down($event)">
      <div class="world" :style="{transform:'translate('+origin.x+'px,'+origin.y+'px) scale('+scale+')'}">
        <div v-for="{lane,nodes,paths,drag} in display" :data-lane="lane.plan.id" :key="lane.plan.id"
          class="lane" :style="{height:lane.height+'px'}">
          <b v-if="!branches[lane.plan.id]?.length">{{ lane.plan.title }} · {{ lane.plan.progressPercent }}%</b>
          <svg>
            <defs>
              <marker :id="'tip'+lane.plan.id" markerWidth="7" markerHeight="7" refX="6" refY="3" orient="auto">
                <path d="M0 0 L6 3 L0 6Z" fill="currentColor"/>
              </marker>
            </defs>
            <g v-for="path in paths" :key="path.key">
              <path v-if="!lane.locked && !busy && !saving" class="wire-hit" :d="path.d" role="button" tabindex="0"
                :aria-label="'选择连线：'+path.label" :aria-pressed="picked?.wire.key===path.key"
                @pointerup="pickWire($event,lane,path)" @click.stop="!$event.detail && pickWire($event,lane,path)"
                @keydown.enter.prevent="pickWire($event,lane,path)"
                @keydown.space.prevent="pickWire($event,lane,path)" @keydown.delete.prevent.stop="unlink(path.key)">
                <title>{{ path.label }} · 点击选择后可删除连线</title>
              </path>
              <path class="wire" :d="path.d" :marker-end="'url(#tip'+lane.plan.id+')'"/>
            </g>
            <path v-if="drag?.anchor" class="wire snap-preview" :d="arrow(drag.anchor,drag)" :marker-end="'url(#tip'+lane.plan.id+')'"/>
          </svg>
          <button v-for="n in nodes" :key="n.key" :id="'route-'+lane.plan.id+'-'+n.id"
            type="button" @click="activate(n)" draggable="false"
            class="card" :class="{selected:selected.has(n.key)||first===n.id,ready:n.ready&&!n.completed,done:n.completed,target:drag?.anchor?.id===n.id,moving:drag?.node.id===n.id}"
            :style="{left:n.x+'px',top:n.y+'px',width:n.width+'px',height:n.height+'px','--lines':Math.max(1,Math.floor((n.height-28)/17))}"
            @mouseenter="showTitle($event,n.title)" @mouseleave="tip=undefined" @focus="showTitle($event,n.title)" @blur="tip=undefined"
            :aria-label="n.title+' · '+n.percent+'% · '+(n.completed?'已完成':!n.available?'资源不可用':n.ready?'下一步可学':'等待前置视频')"
            @dragstart.prevent @pointerdown.stop="down($event,lane,n.id)">
            <strong>{{ n.title }}</strong>
            <progress :aria-label="n.title+'节点进度'" :value="n.percent" max="100" />
            <span v-if="!lane.locked && !busy" class="resize" title="调整节点大小" @pointerdown.stop.prevent="down($event,lane,n.id,false,true)" @click.stop.prevent></span>
          </button>
        </div>
        <RouteNotes ref="notes" :storage="storage" :scale="scale" :locked="busy" @error="notify"/>
      </div>
    </div>
    <button v-if="picked" class="unlink" type="button" :disabled="busy || saving"
      :style="{left:'clamp(54px,'+picked.point.x+'px,100% - 54px)',top:'clamp(4px,'+picked.point.y+'px,100% - 48px)'}"
      :title="picked.wire.label+' · Delete'" :aria-label="'删除连线：'+picked.wire.label"
      @click="unlink(picked.wire.key)" @keydown.delete.prevent.stop="unlink(picked.wire.key)">
      <Unlink2 :size="15"/>删除连线
    </button>
    <div v-if="marquee" class="marquee" :style="{left:marquee.left+'px',top:marquee.top+'px',width:marquee.width+'px',height:marquee.height+'px'}"/>
    <div v-if="tip" ref="tooltip" role="tooltip" :style="{left:tip.x+'px',top:tip.y+'px'}">{{ tip.text }}</div>
    <span v-if="ghost" class="drag-label" :style="{left:ghost.point.x+'px',top:ghost.point.y+'px'}">{{ ghost.title }}</span>
    <div class="zoom" role="group" aria-label="路线工具" @click="picked=undefined">
      <span v-if="selected.size" role="status">已选 {{ selected.size }}</span>
      <button type="button" aria-label="框选节点" title="拖动框选节点" :aria-pressed="mode==='select'" @click="mode='select'"><SquareDashedMousePointer :size="16"/></button>
      <button type="button" aria-label="平移画布" title="拖动平移画布" :aria-pressed="mode==='pan'" @click="mode='pan'"><Hand :size="16"/></button>
      <button v-if="editing" type="button" title="依次点击两个视频连线，再次连接可移除" :disabled="busy"
        aria-label="编辑连线" :aria-pressed="linking" @click="linking=!linking;first=''"><Link2 :size="16"/>连线</button>
      <button type="button" aria-label="添加便利贴" title="添加便利贴" :disabled="busy" @click="addNote(undefined,false)"><StickyNote :size="16"/></button>
      <button type="button" aria-label="添加文本标注" title="添加文本标注，也可双击画布空白处" :disabled="busy" @click="addNote()"><Type :size="16"/></button>
      <button type="button" aria-label="缩小路线" :disabled="scale<=minZoom" @click="zoom(scale/1.2)"><Minus :size="16"/></button>
      <button type="button" aria-label="重置路线视图" title="重置路线视图" @click="reset">{{ Math.round(scale*100) }}%</button>
      <button type="button" aria-label="放大路线" :disabled="scale>=maxZoom" @click="zoom(scale*1.2)"><Plus :size="16"/></button>
    </div>
    <small v-if="status" role="status">{{ status }}</small>
    <small v-else-if="linking" class="hint">{{ first?'点击后学的视频，重复连线可移除':'点击先学的视频，再点击后学的视频' }}</small>
    <UiDialog v-model="infoOpen" :title="info?.mediaKind==='AUDIO'?'音频简介':'视频简介'">
      <section v-if="info" class="video-summary">
        <h3>{{ info.title }}</h3>
        <p class="muted">{{ info.completed?'已完成':info.ready?'可开始学习':'等待前置视频' }} · {{ info.percent }}% · {{ timestamp(info.positionMs) }} / {{ info.durationMs ? timestamp(info.durationMs) : '时长未知' }}</p>
        <progress :value="info.percent" max="100" aria-label="学习进度"/>
        <p v-if="!info.available" class="muted">资源不可用</p>
        <p v-else-if="infoError" class="error-text">{{ infoError }}</p>
        <template v-else-if="video">
          <p v-if="video.tags?.length" class="muted">{{ video.tags.map(t=>t.name).join(' · ') }}</p>
          <p :class="{muted:!video.note?.trim()}">{{ video.note?.trim() || '暂无简介' }}</p>
        </template>
        <p v-else class="muted">正在读取简介…</p>
      </section>
      <template #footer>
        <UiButton @click="infoOpen=false">关闭</UiButton>
        <RouterLink target="_blank" rel="noopener" v-if="info?.available" :to="{path:'/study/'+info.id,query:{back}}" class="summary-link">前往详情</RouterLink>
      </template>
    </UiDialog>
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
.wire-hit { fill:none; stroke:transparent; stroke-width:20; vector-effect:non-scaling-stroke; pointer-events:stroke; cursor:pointer; }
.wire-hit:is(:hover,:focus-visible) + .wire { stroke:var(--accent-ink); stroke-width:2.5; }
.wire-hit[aria-pressed=true] + .wire { stroke:var(--danger); stroke-width:3; stroke-dasharray:none; }
.unlink { position:absolute; z-index:6; display:flex; align-items:center; justify-content:center; gap:5px; width:100px; height:36px;
  border:1px solid var(--border); border-radius:8px; box-shadow:0 2px 8px #0002; background:var(--surface); color:var(--danger);
  font-size:13px; transform:translateX(-50%); touch-action:manipulation; }
.unlink:hover { background:var(--hover); }
@media(pointer:coarse) { .wire-hit { stroke-width:32; } .unlink { height:44px; } }
.snap-preview { opacity:.5; stroke:var(--accent); stroke-width:2.2; }
@keyframes travel { to { stroke-dashoffset:-16 } }
@media(prefers-reduced-motion:reduce) { .wire { animation:none } }
.card,.drag-label { position:absolute; padding:0 9px; background:var(--surface); border:1px solid var(--border); border-radius:8px; color:var(--text); font-size:13px; }
.video-summary { display:grid; gap:12px; overflow-wrap:anywhere; white-space:pre-wrap; line-height:1.6; }
.video-summary progress { width:100%; height:6px; }
.summary-link { padding:8px 14px; border-radius:8px; background:var(--text); color:var(--surface); text-decoration:none; }
.route-work small.hint { color:var(--text); pointer-events:none; }
.zoom button[aria-label="编辑连线"] { display:flex; gap:4px; }
.card { text-align:start; box-sizing:border-box; display:grid; grid-template-columns:minmax(0,1fr); gap:7px; align-content:center; text-decoration:none; cursor:grab; }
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
.zoom { z-index:5; max-width:calc(100% - 24px); flex-wrap:wrap; align-items:center; }
.zoom span { padding:0 6px; font-size:12px; }
.zoom button[aria-pressed=true] { background:var(--accent-wash); color:var(--accent); }
.viewport.selecting { cursor:crosshair; }
.card.selected { outline:2px solid var(--accent); outline-offset:2px; }
.marquee { position:absolute; pointer-events:none; border:1px solid color-mix(in srgb,var(--accent-fill) 65%,transparent);
  background:color-mix(in srgb,var(--accent-fill) 5%,transparent); z-index:4; }
</style>
