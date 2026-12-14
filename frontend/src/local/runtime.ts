import { ref,shallowRef } from 'vue'
import { installLocalTransport } from '../api/http'
import type { Folder, Preferences, Video } from '../types/model'
import { useLibrary } from '../stores/library'
import { useNotices } from '../stores/notices'
import { useSession } from '../stores/session'
import { planChanges } from '../features/plans/plans'
import { activity,planRequest,type History,type PlanStore } from './localPlans'
import { categories,searchWords } from './lexicon'

type Method='preview'|'list'|'play'|'connect'|'disconnect'|'copy'|'link'|'import'|'folder'|'unlink'|'speak'|'read'|'save'
interface NativePort { postMessage(message:Record<string,unknown>):Promise<unknown> }
export async function invoke<T>(method:Method,args:object={}):Promise<T> {
  const native=(window as Window & {webkit?:{messageHandlers:{lingua:NativePort}}}).webkit?.messageHandlers?.lingua
  if(!native) throw Error('请从映语应用打开本地工作区。')
  return await native.postMessage(JSON.parse(JSON.stringify({...args,method}))) as T
}

interface State extends PlanStore {revision:number;preferences:Partial<Preferences>;favorites:string[]}
interface MediaRow {
  id:string;name:string;parent:string;folder?:boolean;audio?:boolean;linked?:boolean;unavailable?:boolean
  pending?:boolean;uploading?:boolean;date?:number;duration?:number;position?:number;bytes?:number
}
interface Catalog { rows:MediaRow[];cloud:boolean;activity:History;warnings:string[] }
let state:State={revision:0,preferences:{},plans:[],nextId:1,favorites:[]}
let history:History={}
let pending=Promise.resolve()
export const cloud=ref(false)
export const busy=ref(false)
export const media=shallowRef<Video[]>([])
export const savedWords=shallowRef<string[]>([])


function video(r:MediaRow):Video {
  const date=new Date(r.date||0).toISOString()
  return {type:'video',id:r.id,folderId:r.parent,name:r.name,title:r.name,originalFilename:r.name,
    localFileKey:r.linked?r.id:null,mediaKind:r.audio?'AUDIO':'VIDEO',sizeBytes:r.bytes||0,
    mediaStatus:r.unavailable?'源文件不可用':r.pending?'待下载':r.uploading?'同步中':'READY',
    subtitleStatus:'',durationMs:r.duration||0,positionMs:r.position||0,
    completed:!!r.duration && (r.position||0)>=r.duration*0.98,width:0,height:0,note:'',tags:[],
    createdAt:date,updatedAt:date,favorited:false}
}
export async function operate(method:Exclude<Method,'preview'|'save'|'read'|'speak'|'play'>,args:object={}) {
  if(busy.value) return false
  const notices=useNotices()
  busy.value=true
  try {
    const result=await invoke<Catalog|null>(method,args)
    if(!result) return false
    const folders:Folder[]=[{type:'folder',id:'root',name:'我的资料库',parentId:null,hasChildren:true}]
    for(const [id,name] of [['device','本地资源'],['cloud','iCloud 资源']]) {
      if(id==='device'||result.cloud) folders.push({id,name,type:'folder',parentId:'root',hasChildren:true})
    }
    for(const r of result.rows) if(r.folder) folders.push({type:'folder',id:r.id,name:r.name,parentId:r.parent,hasChildren:true})
    useLibrary().tree={rootId:'root',items:folders}
    media.value=result.rows.filter(r=>!r.folder).map(video)
    cloud.value=result.cloud
    history=result.activity
    if(result.warnings.length) notices.show(result.warnings.slice(0,3).join(' · '),true)
    if(method==='list') { planChanges.value={}; window.dispatchEvent(new Event('offline-activity')) }
    return result.warnings.length===0
  } catch(e) { notices.failed(e);return false }
  finally { busy.value=false }
}

export function browse(folder:string,term:string,order='name,asc') {
  const tree=useLibrary().tree.items
  const children=new Set([folder])
  if(term) for(const id of children) for(const f of tree) if(f.parentId===id) children.add(f.id)
  const [key,dir]=order.split(',')
  const sort=(a:Video,b:Video)=>{
    if(key==='durationMs'||key==='sizeBytes') return a[key]-b[key]
    if(key==='updatedAt') return a.updatedAt.localeCompare(b.updatedAt)
    return a.name.localeCompare(b.name,'zh',{numeric:true})
  }
  const matches=(name:string)=>name.toLowerCase().includes(term.toLowerCase())
  return [...tree.filter(f=>children.has(f.parentId||'')&&matches(f.name)),
    ...media.value.filter(v=>children.has(v.folderId)&&matches(v.name)).sort((a,b)=>sort(a,b)*(dir==='desc'?-1:1))]
}

export async function play(id:string) {
  try { await invoke('play',{id,language:useSession().preferences.preferences.language}) }
  catch(e) { useNotices().failed(e) }
}

function route(s:State,url:URL,method:string,body:Record<string,string>) {
  const path=url.pathname,q=url.searchParams
  if(path==='/users/me') return {id:'device',nickname:'本机访客'}
  if(path==='/users/me/preferences') {
    if(method==='PATCH') s.preferences={...s.preferences,...body}
    return s.preferences
  }
  if(path==='/dictionary/categories') return categories
  if(path==='/dictionary/search') return searchWords(q,s.favorites)
  if(path==='/wordbook/favorites') return q.get('entryIds')?.split(',').filter(id=>s.favorites.includes(id))
  if(path==='/wordbook/lookup') return {id:encodeURIComponent(q.get('entryId')||'')}
  if(path==='/wordbook'&&method==='POST') { s.favorites=Array.from(new Set([...s.favorites,body.entryId]));return }
  if(path.startsWith('/wordbook/')&&method==='DELETE') {
    s.favorites=s.favorites.filter(id=>id!==decodeURIComponent(path.slice('/wordbook/'.length)))
    return
  }
  if(path==='/learning-activity') return activity(history,q.get('year')||'')
  if(path.startsWith('/learning-plans')) return planRequest(s,media.value,path,q,method,body)
  if(path==='/library/search'||path.startsWith('/folders/')) {
    const list=browse(body.folderId||path.split('/')[2],body.keyword||'',body.sort||q.get('sort')||'name,asc')
    const size=Number(body.size||q.get('size')||24)
    const offset=(Number(body.page||q.get('page')||1)-1)*size
    return {total:list.length,items:list.slice(offset,offset+size)}
  }
  throw Error('当前版本不支持此操作。')
}

export async function boot() {
  const json=await invoke<string>('read')
  if(json) state=JSON.parse(json)
  savedWords.value=state.favorites
  installLocalTransport(async(path,options)=>{
    const url=new URL(path,'https://local.invalid')
    const method=options.method||'GET'
    const run=(s:State)=>route(s,url,method,(options.body||{}) as Record<string,string>)
    if(method==='GET'||url.pathname==='/library/search') {await pending;return run(state)}
    const save=pending.then(async()=>{
      const next=structuredClone(state)
      const result=run(next)
      next.revision++
      // Vue refs from form inputs must not leak into the next transaction.
      const json=JSON.stringify(next)
      await invoke('save',{json})
      state=JSON.parse(json)
      savedWords.value=state.favorites
      return result
    })
    pending=save.then(()=>{},()=>{})
    return save
  })
  await useSession().initialize()
  await operate('list')
  window.addEventListener('catalog-change',()=>{ if(!busy.value) void operate('list') })
}
