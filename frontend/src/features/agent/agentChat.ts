import { computed, ref, watch } from 'vue'
import { defineStore } from 'pinia'
import { api, errorText } from '../../api/http'
import { useUploads, useLibrary } from './workspace'
import { useSession } from '../../stores/session'
import { isSupportedMediaFile } from '../../app/mediaFiles'
import { desktopLocalMedia } from '../../app/localMedia'
import type { AgentFile } from './agentFiles'

export type Approval = 'ASK' | 'CHANGES' | 'AUTO'
export type ChatStrength = 'FAST' | 'BALANCED' | 'PRECISE'
export const approvalModes = [
  { value:'ASK', name:'逐项确认', description:'每次调用工具前询问。' },
  { value:'CHANGES', name:'修改前确认', description:'查询自动执行。修改资料前先展示操作清单。' },
  { value:'AUTO', name:'常规操作自动执行', description:'明确的常规指令可直接执行。批量修改和覆盖字幕仍需确认。' },
] as const

export interface AgentChat {
  id: string
  title: string
  groupId?: string | null
  favorited: boolean
  modelId?: string | null
  approval: Approval
  strength?: ChatStrength
  updatedAt: string
  busy?: boolean
}
export interface AgentGroup { id: string; name: string }
export interface ChatMessage {
  id: string
  role: 'USER' | 'ASSISTANT' | 'TOOL'
  text: string
  details?: unknown
  attachments?: { name: string; size: number; kind?: string }[]
  createdAt: string
}
export interface ChatPrompt {
  id: string
  kind: 'APPROVAL' | 'QUESTION' | 'CLIENT_UPLOAD'
  tool?: string
  title: string
  description?: string
  options?: { value: string; label: string }[]
  data?: Record<string, unknown>
}
export interface ChatDetail {
  chat: AgentChat
  messages: ChatMessage[]
  pending?: ChatPrompt | null
  activeTaskId?: string | null
}
export interface AgentModel {
  id: string
  label: string
  vision?: boolean
}
export interface ChatAttachment {
  name: string
  size: number
  kind?: 'VIDEO' | 'TEXT' | 'FILE'
  content?: string
}
interface ChatUpload {
  pendingId: string
  keys: string[]
  names: string[]
  state: 'uploading' | 'reporting' | 'error'
  error?: string
}
export type ChatChanges = Partial<Pick<AgentChat,'title'|'groupId'|'favorited'|'modelId'|'approval'|'strength'>>

export const chatUrl = (id: string) => '/agent/chats/' + id
export const chatPage = (id: string) => '/agent/' + id

export const useAgentChats = defineStore('agent-chats', () => {
  const session = useSession()
  const uploads = useUploads()
  const handoffs = ref<Record<string,ChatUpload>>({})
  const refreshVersion = ref(0)
  const chats = ref<AgentChat[]>([])
  const groups = ref<AgentGroup[]>([])
  const loading = ref(false)
  const models = ref<AgentModel[]>([])
  let accountGeneration = 0
  let indexRequest = 0
  let modelRequest = 0
  const library = useLibrary()
  const localFiles = new Map<string, AgentFile[]>()
  const reportedLinks = new Map<string, Map<string,string>>()

  watch(() => session.user?.id, () => {
    accountGeneration++
    indexRequest++
    modelRequest++
    loading.value=false
    handoffs.value={}
    chats.value = []
    groups.value = []
    models.value = []
    localFiles.clear()
    reportedLinks.clear()
  })

  const sortedChats = computed(() => [...chats.value].sort((first,second) => second.updatedAt.localeCompare(first.updatedAt)))

  async function loadIndex() {
    const account = accountGeneration
    const current = ++indexRequest
    loading.value = true
    try {
      const [found, groupList] = await Promise.all([
        api<AgentChat[]>('/agent/chats'),
        api<AgentGroup[]>('/agent/groups'),
      ])
      if (account !== accountGeneration || current !== indexRequest) return
      chats.value = found
      groups.value = groupList
    } finally {
      if (account === accountGeneration && current === indexRequest) loading.value = false
    }
  }
  async function loadModels() {
    const account = accountGeneration
    const request = ++modelRequest
    const result = await api<{items: { id:string; name:string; provider:string; label?:string; vision?:boolean }[]}>('/agent/models')
    if (account !== accountGeneration || request !== modelRequest) return
    models.value = result.items.map(model => ({
      id:model.id, label:model.label || model.provider+' · '+model.name, vision:model.vision,
    }))
  }

  function updateIndex(chat: AgentChat) {
    const index = chats.value.findIndex(item => item.id===chat.id)
    if (index>=0) chats.value[index] = chat
    else chats.value.push(chat)
  }
  async function create(changes: ChatChanges) {
    const chat = await api<AgentChat>('/agent/chats', { method:'POST', body:changes })
    updateIndex(chat)
    return chat
  }
  async function update(id: string, changes: ChatChanges) {
    const chat = await api<AgentChat>(chatUrl(id), { method:'PATCH', body:changes })
    updateIndex(chat)
    return chat
  }
  async function removeChat(id: string) {
    await api(chatUrl(id), { method:'DELETE' })
    chats.value = chats.value.filter(chat => chat.id!==id)
    localFiles.delete(id)
    reportedLinks.delete(id)
  }
  async function saveGroup(name: string, id?: string) {
    const group = await api<AgentGroup>('/agent/groups' + (id ? '/' + id : ''), {
      method:id ? 'PATCH' : 'POST', body:{name},
    })
    groups.value = [...groups.value.filter(item => item.id!==group.id),group].sort((first,second)=>first.name.localeCompare(second.name,'zh'))
    return group
  }
  async function removeGroup(id: string) {
    await api('/agent/groups/' + id, { method:'DELETE' })
    groups.value = groups.value.filter(group => group.id!==id)
    chats.value = chats.value.map(chat => chat.groupId===id ? {...chat,groupId:null} : chat)
  }

  function rememberFiles(id: string, files: AgentFile[]) {
    localFiles.set(id,files.filter(file=>isSupportedMediaFile(file.name)))
  }
  function filesFor(id: string, names: string[]) {
    const saved = localFiles.get(id) ?? []
    return saved.filter(file=>names.includes(file.name))
  }
  function releaseFiles(id: string) {
    localFiles.delete(id)
    reportedLinks.delete(id)
  }
  async function linkFiles(id:string, pending:ChatPrompt, files:AgentFile[]) {
    const folder=pending.data?.folderId
    if (typeof folder!=='string' || !/^\d+$/.test(folder)) throw new Error('请重新选择资料库目录。')
    const media=files.flatMap(file=>'local' in file ? [file.local] : [])
    if (!media.length || media.length!==files.length) throw new Error('请使用桌面版的文件选择器重新选择本地文件。')
    const account=accountGeneration
    const done=reportedLinks.get(id) ?? new Map<string,string>()
    reportedLinks.set(id,done)
    const remaining=media.filter(file=>!done.has(file.key))
    if (!library) throw new Error('当前项目没有接入资料库。')
    const {linked,failures}=await library.linkLocalFiles(remaining,folder)
    if (account!==accountGeneration) return
    for (const video of linked) if (video.localFileKey) done.set(video.localFileKey,video.id)
    if (failures.length) throw new Error('已链接 '+done.size+' 个文件，'+failures.length+' 个失败。再次点击只重试失败项。'+errorText(failures[0].error))
    const videoIds=media.map(file=>done.get(file.key))
    if (videoIds.some(value=>!value)) throw new Error('无法确认本地资源，请到资料库检查。')
    const result=await api<ChatDetail>(chatUrl(id)+'/client-upload',{method:'POST',body:{pendingId:pending.id,videoIds}})
    if (account!==accountGeneration) return
    releaseFiles(id)
    if (result?.chat) updateIndex(result.chat)
    return result
  }

  function rowsFor(handoff: ChatUpload) {
    if (!uploads) return []
    return handoff.keys.flatMap(key => {
      const row = uploads.items.find(item=>item.key===key)
      return row ? [row] : []
    })
  }
  async function beginUpload(id: string, pending: ChatPrompt, files: File[]) {
    if (desktopLocalMedia) throw new Error('桌面端请使用本地链接添加资源。')
    if (handoffs.value[id]) return
    const folder = pending.data?.folderId
    if (!folder || typeof folder !== 'string' || !/^\d+$/.test(folder)) {
      throw new Error('无法确定上传目录，请在聊天中重新选择。')
    }
    const label = typeof pending.data?.folderName === 'string' ? pending.data.folderName : '资料库'
    const account = accountGeneration
    if (!uploads) throw new Error('当前项目没有接入资源上传。')
    const {maxFileBytes}=await uploads.getLimits()
    if (account !== accountGeneration) return
    if (files.some(file=>file.size>maxFileBytes)) throw new Error('有文件超过上传大小限制，请重新选择。')
    const keys = await uploads.enqueueBatch(files,folder,label)
    if (account !== accountGeneration) return
    if (!keys.length) throw new Error('没有可上传的视频，请检查文件类型和大小。')
    handoffs.value[id] = {pendingId:pending.id,keys,names:files.map(file=>file.name),state:'uploading'}
  }
  async function reportUpload(id: string, handoff: ChatUpload) {
    if (handoff.state !== 'uploading') return
    const rows = rowsFor(handoff)
    if (rows.length !== handoff.keys.length || rows.some(row=>row.status!=='processing' || !row.videoId)) return
    handoff.state='reporting'
    const account = accountGeneration
    try {
      const result=await api<ChatDetail>(chatUrl(id)+'/client-upload',{
        method:'POST',body:{pendingId:handoff.pendingId,videoIds:rows.map(row=>row.videoId)},
      })
      if (account!==accountGeneration) return
      if (result?.chat) updateIndex(result.chat)
      releaseFiles(id)
      delete handoffs.value[id]
      refreshVersion.value++
    } catch(failure) {
      if (account!==accountGeneration) return
      handoff.state='error'
      handoff.error=errorText(failure)
    }
  }
  function resumeUpload(id: string) {
    const handoff = handoffs.value[id]
    if (!handoff) return
    handoff.state='uploading'
    handoff.error=undefined
    rowsFor(handoff).filter(row=>row.status==='failed' || row.status==='paused').forEach(row=>uploads?.resume(row))
    void reportUpload(id,handoff)
  }
  async function stopUpload(id: string) {
    const handoff = handoffs.value[id]
    if (!handoff || handoff.state==='reporting') return
    await uploads?.cancelBatch(handoff.keys)
    delete handoffs.value[id]
  }
  watch(() => Object.entries(handoffs.value).map(([id,handoff]) => ({
    id, handoff, statuses:rowsFor(handoff).map(row=>row.status+':'+row.videoId),
  })), reports => reports.forEach(({id,handoff}) => { void reportUpload(id,handoff) }))

  return { chats:sortedChats, groups, loading, models, loadIndex, loadModels,
    updateIndex, create, update, removeChat, saveGroup, removeGroup, rememberFiles, filesFor, releaseFiles,
    handoffs, refreshVersion, rowsFor, beginUpload, linkFiles, resumeUpload, stopUpload }
})
