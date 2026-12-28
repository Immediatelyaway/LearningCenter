<script setup lang="ts">
import {computed,ref,watch} from 'vue'
import {createsCycle,type Edge} from './plans'
const props=defineProps<{videos:{id:string;title:string;completed?:boolean;available?:boolean}[];edges:Edge[];editable?:boolean;disabled?:boolean;back?:string}>()
const emit=defineEmits<{change:[edges:Edge[]]}>()
const selected=ref(''),message=ref('')
const layout=computed(()=>{
  const levels=new Map<string,number>(),byId=new Map(props.videos.map(v=>[v.id,v]))
  const parents=new Map<string,string[]>()
  for(const e of props.edges)if(byId.has(e.from)&&byId.has(e.to))parents.set(e.to,[...(parents.get(e.to)||[]),e.from])
  function level(id:string):number{
    if(levels.has(id))return levels.get(id)!
    levels.set(id,0)
    const depth=Math.max(0,...(parents.get(id)||[]).map(p=>1+level(p)))
    levels.set(id,depth)
    return depth
  }
  const rows=new Map<number,number>()
  const nodes=props.videos.map(v=>{
    const depth=level(v.id),row=rows.get(depth)||0
    rows.set(depth,row+1)
    return {...v,x:12+depth*202,y:10+row*70,ready:(parents.get(v.id)||[]).every(id=>byId.get(id)?.completed)}
  })
  const index=new Map(nodes.map(n=>[n.id,n]))
  const paths=props.edges.flatMap(e=>{
    const a=index.get(e.from),b=index.get(e.to)
    if(!a||!b)return []
    const x=a.x+158,y=a.y+25,end=b.y+25
    return [{...e,d:'M '+x+' '+y+' C '+(x+24)+' '+y+' '+(b.x-24)+' '+end+' '+b.x+' '+end}]
  })
  return {nodes,paths,width:Math.max(0,...nodes.map(n=>n.x))+170,height:Math.max(0,...nodes.map(n=>n.y))+64}
})
watch(()=>props.videos.map(v=>v.id),ids=>{if(!ids.includes(selected.value))selected.value=''})
function click(id:string){
  if(!props.editable||props.disabled)return
  message.value=''
  if(!selected.value){selected.value=id;return}
  const from=selected.value
  selected.value=''
  if(from===id)return
  const removed=props.edges.filter(e=>e.from!==from||e.to!==id)
  if(removed.length!==props.edges.length){emit('change',removed);message.value='已移除关系';return}
  if(createsCycle(props.edges,from,id)){message.value="这条关系会形成循环，请选择其他视频。";return}
  emit('change',[...props.edges,{from,to:id}])
  message.value='已添加关系'
}
</script>
<template>
<section v-if="videos.length" class="plan-map">
<h3>学习路线</h3>
<p v-if="editable">{{selected?'请选择后学的视频，再点起点可取消。':'依次点击先学和后学的视频连线；重复选择同一对可移除连线。'}}</p>
<p v-else>下一步可学 {{layout.nodes.filter(n=>n.ready&&!n.completed&&n.available!==false).length}} 个视频</p>
<small v-if="message && editable" role="status">{{message}}</small>
<div class="map-scroll" tabindex="0" aria-label="视频学习路线图"><div class="canvas" :style="{width:layout.width+'px',height:layout.height+'px'}">
<svg aria-hidden="true" :width="layout.width" :height="layout.height"><path v-for="e in layout.paths" :key="e.from+'-'+e.to" :d="e.d"/></svg>
<component v-for="n in layout.nodes" :key="n.id" :is="editable?'button':n.available!==false?'RouterLink':'div'" v-bind="editable?{type:'button',disabled,'aria-pressed':selected===n.id}:n.available!==false?{target:'_blank',rel:'noopener',to:{path:'/study/'+n.id,query:{back}}}:{}" class="node" :class="{chosen:selected===n.id,done:n.completed,ready:!editable&&n.ready&&!n.completed&&n.available!==false}" :style="{left:n.x+'px',top:n.y+'px'}" :title="n.title" @click="click(n.id)">
<strong>{{n.title}}</strong><small v-if="!editable">{{n.completed?'✓ 已完成':n.available===false?'资源不可用':n.ready?'下一步可学':'等待前置视频'}}</small>
</component></div></div></section>
</template>
<style scoped>
.plan-map{min-width:0}.plan-map h3{font-size:15px;margin:0}.plan-map p,.plan-map small{font-size:12px;color:var(--muted)}.map-scroll{overflow:auto;max-height:320px;border:1px solid var(--border);border-radius:9px}.canvas{position:relative}.canvas svg{position:absolute;inset:0;pointer-events:none}.canvas path{fill:none;stroke:var(--muted);stroke-width:1.6}.node{position:absolute;display:flex;flex-direction:column;justify-content:center;align-items:flex-start;width:158px;height:50px;padding:5px 10px;border:1px solid var(--border);border-radius:7px;background:var(--surface);color:var(--text);text-align:left;text-decoration:none}.node strong{width:100%;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;font-size:13px}.node.chosen,.node.ready{border-color:var(--accent);background:var(--accent-wash)}.node.done small{color:#27754c}
</style>
