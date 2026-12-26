import { computed, onBeforeUnmount, onMounted, ref, shallowRef } from 'vue'
import { onBeforeRouteLeave,onBeforeRouteUpdate,useRouter } from 'vue-router'
import type { Node as PMNode } from '@tiptap/pm/model'
import type { Transaction } from '@tiptap/pm/state'
import type { ReadingNote, ReadingWord, Translation } from './tools/types'
import { api, ApiError, errorText } from '../../api/http'
import type { ReadingContent, ReadingDocument, DocumentInfo } from './model'
import { readingSchema } from './editing'
import { indexBlocks } from './passages'

export function useDocument(id:string){
  const router=useRouter()
  const error=ref('')
  const saving=ref(false)
  const conflict=ref(false)
  const failure=ref('')
  const dirty=ref(false)
  const revision=ref(0)
  const doc=shallowRef<PMNode>()
  const title=ref('')
  const folderId=ref<string|null>()
  const notes=shallowRef<ReadingNote[]>([])
  const words=shallowRef<ReadingWord[]>([])
  const translations=shallowRef<Translation[]>([])
  const rows=computed(()=>doc.value?indexBlocks(doc.value):[])
  const blocks=computed(()=>rows.value.filter(row=>row.text).map(({text,pos,level})=>({text,pos,level})))
  let version=0,timeout=0
  let inFlight:Promise<boolean>|undefined
  let live=true
  const path='/documents/'+id
  async function load(){
    error.value=''
    try{
      const entry=await api<ReadingDocument>(path)
      if(!live)return
      if (entry.content.version!==1)throw new Error('当前版本暂时无法打开这份文档。')
      const root=readingSchema.nodeFromJSON(entry.content.doc)
      root.check()
      title.value=entry.title
      folderId.value=entry.folderId
      revision.value=entry.revision
      notes.value=entry.content.notes || []
      words.value=entry.content.words || []
      translations.value=entry.content.translations || []
      doc.value=root
      failure.value=''
      dirty.value=false
      conflict.value=false
    }catch(e){
      if(doc.value)failure.value='重新加载失败，已保留本地修改。'+errorText(e)
      else error.value=errorText(e)
    }
  }
  function touch(){
    ++version
    dirty.value=true
    clearTimeout(timeout)
    if(!conflict.value)timeout=window.setTimeout(()=>void save(),750)
  }
  function update(tr:Transaction){
    // A block move (including Undo) deletes then reinserts the same ProseMirror node.
    // Positions inside that node must follow its content rather than the deletion boundary.
    let offsets:Map<PMNode,number>|undefined
    function mapAnchor(pos:number,assoc:number,blockPos:number){
      const mapped=tr.mapping.map(pos,assoc)
      const block=blockPos>=0 && blockPos<tr.before.content.size ? tr.before.nodeAt(blockPos) : null
      if(!block || pos<blockPos || pos>blockPos+block.nodeSize ||
          !tr.mapping.mapResult(pos,assoc).deleted)return mapped
      if(!offsets){
        offsets=new Map()
        tr.doc.forEach((node,offset)=>offsets!.set(node,offset))
      }
      const start=offsets.get(block)
      return start==null?mapped:start+pos-blockPos
    }
    const blockAt=(pos:number)=>{
      const p=tr.doc.resolve(Math.max(0,Math.min(tr.doc.content.size,pos)))
      return p.depth?p.before(1):p.pos
    }
    const move=(pos:number)=>blockAt(mapAnchor(pos,1,pos))
    if(notes.value.length) notes.value=notes.value.map(note=>{
      const from=note.from!=null?mapAnchor(note.from,1,note.pos):undefined
      const to=note.to!=null?mapAnchor(note.to,-1,note.pos):undefined
      return {...note,pos:from!=null && to!=null && from<to ? blockAt(from) : move(note.pos),...(from!=null && to!=null && from<to?{from,to}:{from:undefined,to:undefined})}
    })
    if(words.value.length) words.value=words.value.map(w=>({...w,pos:move(w.pos)}))
    if(translations.value.length)translations.value=translations.value.map(t=>({
      ...t,pos:move(t.pos),...(t.selection && {selection:{...t.selection,
        from:mapAnchor(t.selection.from,1,t.pos),to:mapAnchor(t.selection.to,-1,t.pos),
      }}),
    }))
    doc.value=tr.doc
    touch()
  }
  function content():ReadingContent {
    return {version:1,doc:doc.value!.toJSON(),notes:notes.value,words:words.value,translations:translations.value}
  }
  // Serialize writes. A change made during a save is committed against the returned revision.
  async function write(){
    saving.value=true
    failure.value=''
    try{
      while(dirty.value && live){
        const snapshot=version
        const result=await api<DocumentInfo>(path+'?summary=true',{method:'PUT',body:{title:title.value,revision:revision.value,content:content()}})
        revision.value=result.revision
        if(snapshot===version)dirty.value=false
      }
      return true
    }catch(e){
      conflict.value=e instanceof ApiError && e.status===409
      failure.value=errorText(e)
      return false
    }finally{saving.value=false}
  }
  async function save(){
    clearTimeout(timeout)
    if(!dirty.value)return true
    if(conflict.value)return false
    if(!inFlight)inFlight=write().finally(()=>{inFlight=undefined})
    return inFlight
  }
  async function copy(){
    if(saving.value || !doc.value)return
    const snapshot=version
    clearTimeout(timeout)
    saving.value=true
    try{
      const item=await api<DocumentInfo>('/documents?summary=true',{method:'POST',body:{title:title.value.slice(0,230)+'（副本）',format:'BLANK',folderId:folderId.value,content:content()}})
      if(snapshot!==version){
        failure.value='副本已保存。创建期间的修改仍在原文档中，请另行保存。'
        return
      }
      dirty.value=false
      await router.replace('/documents/'+item.id)
    }catch(e){failure.value=errorText(e)}
    finally{saving.value=false}
  }
  function unload(event:BeforeUnloadEvent){if(dirty.value){event.preventDefault();event.returnValue=''}}
  function background(){if(document.hidden && dirty.value)void save()}
  onBeforeRouteLeave(()=>save())
  onBeforeRouteUpdate(to=>String(to.params.documentId)===id || save())
  onMounted(()=>{
    void load()
    window.addEventListener('beforeunload',unload)
    document.addEventListener('visibilitychange',background)
  })
  onBeforeUnmount(()=>{
    live=false
    clearTimeout(timeout)
    window.removeEventListener('beforeunload',unload)
    document.removeEventListener('visibilitychange',background)
  })
  return {folderId,title,doc,notes,words,translations,blocks,rows,saving,dirty,conflict,error,failure,load,save,touch,update,copy}
}
