import { createsCycle, directVideos, playbackPercent, type LearningPlan, type PlanVideo } from './plans'

export interface Point { x:number; y:number }
export interface Box extends Point { width?:number; height?:number }
export interface RouteNode extends Box,PlanVideo { width:number; height:number; key:string; ready:boolean; percent:number }
export interface Lane { plan:LearningPlan; nodes:RouteNode[]; top:number; height:number; locked:boolean }
export const cardWidth=145, cardHeight=48, step=195

export function routeLanes(plan:LearningPlan, branches:Record<string,LearningPlan[]>, positions:Record<string,Box>) {
  const lanes:Lane[]=[]
  let top=0
  function visit(p:LearningPlan,locked:boolean) {
    const children=branches[p.id] || []
    locked ||= p.status==='CANCELLED'
    const edges=p.dependencies || []
    // Keep parent-level relationships editable even after their endpoints enter a subplan.
    const visible=new Set(directVideos(p,children).map(v=>v.id))
    const parents=new Map<string,string[]>()
    for(const {from,to} of edges) {
      visible.add(from)
      visible.add(to)
      parents.set(to,[...(parents.get(to)||[]),from])
    }
    const done=new Set(p.videos.filter(v=>v.completed).map(v=>v.id))
    const columns=new Map<string,number>(),rows=new Map<number,number>()
    function column(id:string):number {
      if(columns.has(id)) return columns.get(id)!
      columns.set(id,0)
      const depth=Math.max(0,...(parents.get(id)||[]).map(parent=>column(parent)+1))
      columns.set(id,depth)
      return depth
    }
    const nodes:RouteNode[]=[]
    for(const v of p.videos) {
      if(!visible.has(v.id)) continue
      const col=column(v.id), row=rows.get(col)||0
      rows.set(col,row+1)
      const key=p.id+'/'+v.id
      const saved=positions[key]
      const width=saved?.width??cardWidth, height=saved?.height??cardHeight
      const x=saved?.x ?? 18+step*(edges.length ? col : row%3)
      let y=saved?.y ?? 40+70*(edges.length ? row : Math.floor(row/3))
      if(!saved) while(nodes.some(n=>overlaps(n,{x,y}))) y+=70
      nodes.push({...v,key,x,y,width,height,ready:(parents.get(v.id)||[]).every(id=>done.has(id)),percent:v.completed?100:playbackPercent(v)})
    }
    if(nodes.length) {
      const height=Math.max(115,...nodes.map(n=>n.y+n.height+24))
      lanes.push({plan:p,top,height,nodes,locked})
      top+=height
    }
    for(const child of children) visit(child,locked)
  }
  visit(plan,false)
  return lanes
}

export function overlaps(a:Box,b:Box) {
  return a.x<b.x+(b.width??cardWidth)+4 && b.x<a.x+(a.width??cardWidth)+4 &&
    a.y<b.y+(b.height??cardHeight)+4 && b.y<a.y+(a.height??cardHeight)+4
}

export function placement(lane:Lane, node:RouteNode, point:Point) {
  const right=(n:RouteNode)=>n.x+n.width+step-cardWidth
  const align=(n:RouteNode)=>Math.max(36,n.y+(n.height-node.height)/2)
  const nearest=lane.nodes.filter(n=>n!==node && Math.abs(point.x-right(n))<=48 && Math.abs(point.y-align(n))<=26)
    .sort((a,b)=>Math.hypot(right(a)-point.x,align(a)-point.y)-Math.hypot(right(b)-point.x,align(b)-point.y))[0]
  const anchor=nearest && !createsCycle(lane.plan.dependencies||[],nearest.id,node.id) ? nearest : undefined
  const x=anchor ? right(anchor) : Math.max(8,Math.round(point.x))
  const y=anchor ? align(anchor) : Math.max(36,Math.round(point.y))
  return {x,y,width:node.width,height:node.height,anchor,node,lane}
}

// Pin unaffected cards before a new edge changes the automatic column layout.
export function placedPositions(drop:ReturnType<typeof placement>) {
  const result:Record<string,Box>={}
  const box=({x,y,width,height}:Box):Box=>width===cardWidth && height===cardHeight ? {x,y} : {x,y,width,height}
  const occupied:Box[]=[box(drop)]
  result[drop.node.key]=occupied[0]
  const displaced:RouteNode[]=[]
  for(const n of drop.lane.nodes) {
    if(n===drop.node) continue
    if(overlaps(drop,n)) displaced.push(n)
    else {
      occupied.push(n)
      result[n.key]=box(n)
    }
  }
  for(const n of displaced) {
    const target=box(n)
    while(occupied.some(other=>overlaps(other,target))) target.y+=70
    occupied.push(target)
    result[n.key]=target
  }
  return result
}

export function arrow(a:Box,b:Box) {
  const x=a.x+(a.width??cardWidth), y=a.y+(a.height??cardHeight)/2, to=b.y+(b.height??cardHeight)/2
  return 'M '+x+' '+y+' C '+(x+32)+' '+y+' '+(b.x-32)+' '+to+' '+(b.x-3)+' '+to
}

export function zoomOrigin(origin:Point,ratio:number,focus:Point,target=focus) {
  return {x:target.x-(focus.x-origin.x)*ratio,y:target.y-(focus.y-origin.y)*ratio}
}

// Rectangle and nodes are in world coordinates. Node Y is relative to its lane.
export function routeSelection(lanes:Lane[], a:Point, b:Point) {
  const keys=new Set<string>()
  for(const lane of lanes) for(const n of lane.nodes) {
    if(!lane.locked && n.x<Math.max(a.x,b.x) && n.x+n.width>Math.min(a.x,b.x)
      && lane.top+n.y<Math.max(a.y,b.y) && lane.top+n.y+n.height>Math.min(a.y,b.y)) keys.add(n.key)
  }
  return keys
}

export function moveSelection(nodes:RouteNode[], dx:number, dy:number):Record<string,Box> {
  const x=Math.max(Math.round(dx),...nodes.map(n=>8-n.x))
  const y=Math.max(Math.round(dy),...nodes.map(n=>36-n.y))
  return Object.fromEntries(nodes.map(n=>[n.key,{x:n.x+x,y:n.y+y,width:n.width,height:n.height}]))
}
