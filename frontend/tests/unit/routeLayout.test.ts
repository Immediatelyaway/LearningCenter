import { describe,expect,it } from 'vitest'
import type { LearningPlan } from '../../src/features/plans/plans'
import { moveSelection,routeSelection,routeLanes,placement,placedPositions,zoomOrigin,overlaps } from '../../src/features/plans/routeLayout'

function plan(id:string,ids:string[]):LearningPlan {
  return {id,title:id,notes:'',status:'PLANNED',startDate:'',dueDate:'',parentId:null,
    createdAt:'',updatedAt:'',progressPercent:0,
    videos:ids.map(id=>({id,title:id,positionMs:2500,durationMs:10000,playbackCompleted:false,completed:false,available:true}))}
}
describe('route canvas',()=>{
  it('selects backwards across lane offsets, excluding locked plans',()=>{
    const root=plan('root',['a','b','c'])
    const lanes=routeLanes(root,{root:[plan('first',['b']),{...plan('second',['c']),status:'CANCELLED'}]}, {})
    expect([...routeSelection(lanes,{x:100,y:360},{x:0,y:50})]).toEqual(['root/a','first/b'])
    expect([...routeSelection(lanes,{x:100,y:190},{x:0,y:140})]).toEqual(['first/b'])
  })
  it('keeps selected card sizes and spacing at the canvas boundary',()=>{
    const {nodes}=routeLanes(plan('p',['a','b']),{}, {'p/b':{x:213,y:80,width:203,height:70}})[0]
    const moved=moveSelection(nodes,-500,-600)
    expect(moved['p/a']).toMatchObject({x:8,y:36})
    expect(moved['p/b']).toEqual({x:203,y:76,width:203,height:70})
  })
  it('groups by subplan, retaining unassigned videos and saved parent links',()=>{
    const p=plan('root',['a','b','c']), c=plan('child',['a','b'])
    const tree={root:[c]}
    expect(routeLanes(p,tree,{}).map(l=>l.nodes.map(n=>n.id))).toEqual([['c'],['a','b']])
    p.dependencies=[{from:'a',to:'c'}]
    const lanes=routeLanes(p,tree,{'child/b':{x:450,y:90}})
    expect(lanes[0].nodes.map(n=>n.id)).toEqual(['a','c'])
    expect(lanes[1].nodes[1]).toMatchObject({x:450,y:90,percent:25})
    expect(lanes[1].top).toBe(lanes[0].height)
  })
  it('snaps without mutating the preview or obscuring another card',()=>{
    const lane=routeLanes(plan('p',['1','2','3']),{}, {})[0]
    const drop=placement(lane,lane.nodes[2],{x:208,y:42})
    expect(drop.anchor?.id).toBe('1')
    expect(lane.nodes[2].x).toBe(408)
    const positions=placedPositions(drop)
    expect(positions['p/3']).toEqual({x:213,y:40})
    expect(overlaps(positions['p/3'],positions['p/2'])).toBe(false)
  })
  it('rejects a cyclic preview, and respects manually completed videos',()=>{
    const p=plan('p',['1','2','3'])
    p.dependencies=[{from:'1',to:'2'},{from:'2',to:'3'}]
    p.videos[0].completed=true
    const lane=routeLanes(p,{}, {})[0]
    expect(lane.nodes[0].percent).toBe(100)
    expect(placement(lane,lane.nodes[0],{x:603,y:40}).anchor).toBeUndefined()
  })
  it('keeps the world point at the cursor and supports a moving pinch midpoint',()=>{
    const start={x:70,y:-22}, focus={x:100,y:78}
    const after=zoomOrigin(start,2,focus)
    expect(after).toEqual({x:40,y:-122})
    expect(zoomOrigin(after,.5,focus,{x:101,y:77})).toEqual({x:71,y:-23})
  })
})
