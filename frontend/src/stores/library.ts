import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { api } from '../api/http'
import { useNotices } from './notices'
import { useSession } from './session'
import type { PickedLocalMedia } from '../app/localMedia'
import type { LibraryItem, Tag, Tree, Video } from '../types/model'

type MoveItem = Pick<LibraryItem, 'id' | 'type'>
const moveType = 'application/x-workspace-items'

export const useLibrary = defineStore('library', () => {
  const tree = ref<Tree>({ rootId: '', items: [] })
  const tags = ref<Tag[]>([])
  const version = ref(0)
  const notices = useNotices()
  const session = useSession()
  const dropTarget = ref('')
  const moveVersion = ref(0)
  let dragged: MoveItem[] = []
  let generation = 0
  let pendingPins = Promise.resolve()
  const pinnedIds = computed(() => {
    const saved = session.preferences.preferences.quickAccessFolderIds
    return Array.isArray(saved) ? [...new Set(saved.filter((id): id is string => typeof id==='string' && /^\d+$/.test(id)))] : []
  })
  const quickAccessFolders = computed(() => {
    const byId = new Map(tree.value.items.map(item=>[item.id,item]))
    return pinnedIds.value.flatMap(id => {
      const folder = byId.get(id)
      return folder && id!==tree.value.rootId ? [folder] : []
    })
  })

  function isPinned(id: string) { return pinnedIds.value.includes(id) }

  function setPinned(ids: string[], pinned: boolean) {
    const userId = session.user?.id
    const next = pendingPins.catch(() => {}).then(async () => {
      if (!userId || session.user?.id!==userId) return
      const folders = new Set(tree.value.items.map(item => item.id))
      const changed = ids.filter(id => id!==tree.value.rootId && folders.has(id) && isPinned(id)!==pinned)
      if (!changed.length) return
      const updated = new Set(pinnedIds.value)
      changed.forEach(id => pinned ? updated.add(id) : updated.delete(id))
      await session.save({ preferences:{ quickAccessFolderIds:[...updated] } })
      notices.show(pinned ? '已添加到快捷访问' : '已从快捷访问移除')
    })
    pendingPins = next
    return next
  }

  async function moveItems(items: MoveItem[], folderId: string) {
    await api('/library/batch-move', { method: 'POST', body: { items, folderId } })
    moveVersion.value++
    notices.show('已移动')
    await refresh()
  }

  async function linkLocalFiles(files: PickedLocalMedia[], folderId?: string) {
    const owner = session.user
    if (!owner) throw new Error('请先打开学习空间。')
    const results: ({ video: Video } | { file: PickedLocalMedia; error: unknown })[] = []
    let cursor = 0
    async function consume() {
      while (cursor < files.length && session.user === owner) {
        const index = cursor++
        const file = files[index]
        const {key,filename,sizeBytes,durationMs} = file
        try {
          const video = await api<Video>('/library/local-files', {
            method:'POST', body:{key,filename,sizeBytes,durationMs,folderId:folderId || undefined},
          })
          results[index] = {video}
        } catch (error) {
          results[index] = {file,error}
        }
      }
    }
    // Keep requests bounded and return results in selection order even when requests finish out of order.
    await Promise.all(Array.from({length:Math.min(files.length,4)},consume))
    if (session.user !== owner) throw new Error('学习空间已切换，已停止添加。')
    const linked = results.flatMap(result => 'video' in result ? [result.video] : [])
    const failures = results.flatMap(result => 'file' in result ? [result] : [])
    if (linked.length) version.value++
    return { linked, failures, failed:failures.length, error:failures[0]?.error }
  }

  function beginDrag(event: DragEvent, items: MoveItem[]) {
    if (!event.dataTransfer) return
    dragged = items.map(({ id, type }) => ({ id, type }))
    event.dataTransfer.effectAllowed = dragged.some(item=>item.type==='folder') ? 'linkMove' : 'move'
    event.dataTransfer.setData(moveType, JSON.stringify(dragged))
  }

  function clearDrag() { dragged = []; dropTarget.value = '' }

  function canDrop(event: DragEvent, folderId: string) {
    return folderId && dragged.length && event.dataTransfer?.types.includes(moveType)
      && !dragged.some(item => item.type === 'folder' && item.id === folderId)
  }

  function hoverDrop(event: DragEvent, folderId: string, target: string) {
    if (!canDrop(event, folderId)) return
    event.preventDefault()
    event.stopPropagation()
    if (event.dataTransfer) event.dataTransfer.dropEffect = 'move'
    dropTarget.value = target
  }

  function leaveDrop(event: DragEvent, target: string) {
    if (event.relatedTarget instanceof Node && (event.currentTarget as HTMLElement).contains(event.relatedTarget)) return
    if (dropTarget.value === target) dropTarget.value = ''
  }

  function hoveredFolders(event: DragEvent) {
    return event.dataTransfer?.types.includes(moveType)
      ? dragged.filter(item => item.type==='folder').map(item => item.id) : []
  }

  function hoverQuickAccess(event: DragEvent) {
    if (!hoveredFolders(event).length) return
    event.preventDefault()
    event.stopPropagation()
    if (event.dataTransfer) event.dataTransfer.dropEffect = 'link'
    dropTarget.value = 'quick-access'
  }

  async function dropQuickAccess(event: DragEvent) {
    const folders = hoveredFolders(event)
    if (!folders.length) return
    event.preventDefault()
    event.stopPropagation()
    clearDrag()
    await setPinned(folders,true).catch(notices.failed)
  }

  async function drop(event: DragEvent, folderId: string) {
    if (!canDrop(event, folderId)) return false
    event.preventDefault()
    event.stopPropagation()
    const items = dragged
    clearDrag()
    try {
      await moveItems(items, folderId)
      return true
    } catch (error) {
      notices.failed(error)
      return false
    }
  }
  async function refresh() {
    const request = ++generation
    const [nextTree, nextTags] = await Promise.all([api<Tree>('/folders/tree'), api<Tag[]>('/tags')])
    if (request === generation) {
      tree.value = nextTree
      tags.value = nextTags
      version.value++
    }
  }
  return { tree, tags, version, refresh, linkLocalFiles, dropTarget, moveVersion, moveItems, beginDrag, clearDrag, hoverDrop, leaveDrop, drop,
    quickAccessFolders, isPinned, setPinned, hoverQuickAccess, dropQuickAccess }
})
