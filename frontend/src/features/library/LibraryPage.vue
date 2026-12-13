<script setup lang="ts">
import { useForeground } from '../../app/useForeground'
import { computed, nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Plus, Link2, FilePlus2, FileText, Captions, ChevronRight, ListChecks, Columns3, Download, ImagePlus, FolderOpen, FolderPlus, Search, SlidersHorizontal, Tag as TagIcon, Trash2, Upload, X } from 'lucide-vue-next'
import { api, errorText, query } from '../../api/http'
import { fileSize, mediaStatus, subtitleStatus, timestamp } from '../../app/format'
import { isAudioFile, isSupportedMediaFile, mediaFileAccept } from '../../app/mediaFiles'
import { useLibrary } from '../../stores/library'
import { desktopLocalFiles, desktopLocalMedia, onDesktopFilePaste, pickLocalMedia, readDesktopFiles } from '../../app/localMedia'
import { useSession } from '../../stores/session'
import { useTasks } from '../../stores/tasks'
import { useUploads, type UploadLimits } from '../../stores/uploads'
import { useNotices } from '../../stores/notices'
import type { Folder, LibraryItem, Page, SubtitleHit, Tag, Video } from '../../types/model'
import UiButton from '../../components/UiButton.vue'
import UiSelect from '../../components/UiSelect.vue'
import UiDialog from '../../components/UiDialog.vue'
import EmptyState from '../../components/EmptyState.vue'
import MediaGlyph from '../../components/MediaGlyph.vue'
import MediaThumbnail from '../../components/MediaThumbnail.vue'
import LibraryCollection from './LibraryCollection.vue'
import LibraryViewSwitch from './LibraryViewSwitch.vue'
import { detailColumns, type LibraryView as View } from './libraryViews'
import UploadBatchProgress from './UploadBatchProgress.vue'
import Pager from '../../components/Pager.vue'
import { libraryFolderPath } from './folderPath'
import FolderGlyph from './FolderGlyph.vue'
import FolderAppearanceEditor from './FolderAppearanceEditor.vue'

import { useDocumentIntake } from '../reading/documentIntake'
import { acceptDocs, initialContent, isReadingFile, type DocumentInfo } from '../reading/model'
const openDocumentImport=useDocumentIntake()

type DetailKey = typeof detailColumns[number]['key']
const route = useRoute()
const router = useRouter()
const library = useLibrary()
const session = useSession()
const tasks = useTasks()
const uploads = useUploads()
const notices = useNotices()
const folderId = computed(() => String(route.params.folderId || library.tree.rootId))
const trash = computed(() => route.path === '/trash')
const addMediaHint = '可添加视频、音频、Word（.docx）、PDF、Markdown 和 TXT 文档。'
const resourceAccept=mediaFileAccept+','+acceptDocs
const destination=computed(()=>route.params.folderId ? folderId.value : undefined)
const creatingDocument = ref(false)
const scrollArea = ref<HTMLElement>()
const view = ref<View>((session.preferences.preferences.fileView as View) || 'list')
const initialDetailFields = session.preferences.preferences.fileDetailColumns
const visibleDetails = ref<DetailKey[]>(Array.isArray(initialDetailFields)
  ? detailColumns.map(column => column.key).filter(key => key === 'name' || initialDetailFields.includes(key))
  : detailColumns.map(column => column.key))
const initialWidths = session.preferences.preferences.fileDetailWidths as Partial<Record<DetailKey, number>> | undefined
const detailWidths = ref<Partial<Record<DetailKey, number>>>(Object.fromEntries(detailColumns.flatMap(({ key }) => {
  const width = Number(initialWidths?.[key])
  return Number.isFinite(width) && width > 0 ? [[key, Math.min(820, Math.max(72, width))]] : []
})))
const detailOptionsOpen = ref(false)
const detailDraft = ref<DetailKey[]>([])
const displayDetails = computed(() => view.value === 'details' && !trash.value)
const activeColumns = computed(() => displayDetails.value
  ? detailColumns.filter(column => visibleDetails.value.includes(column.key))
  : detailColumns.filter(column => ['name', 'duration', 'tags', 'status', 'updated'].includes(column.key)))
const sort = ref(String(session.preferences.preferences.fileSort || 'updatedAt,desc'))
const trashSort = ref('')
const tableSort = computed(() => trash.value ? trashSort.value : sort.value)
const routeKeyword = () => typeof route.query.q === 'string' ? route.query.q : ''
const searchInput = ref<HTMLInputElement>()
const keyword = ref(routeKeyword())
const actualKeyword = computed(() => routeKeyword().trim())
const searchType = computed({
  get: () => route.query.search === 'subtitle' ? 'subtitle' : 'video',
  set: mode => {
    clearTimeout(searchTimer)
    void router.push({ path:route.path, query:{ ...route.query, search:mode==='subtitle' ? mode : undefined, q:keyword.value || undefined } })
  },
})
const filterOpen = ref(false)
const tagIds = ref<string[]>([])
const tagMatch = ref('ANY')
const subtitleState = ref('')
const mediaState = ref('')
const studyState = ref('')
const minTime = ref<number>()
const maxTime = ref<number>()
const createdFrom = ref('')
const createdTo = ref('')
const updatedFrom = ref('')
const updatedTo = ref('')
const dateFilters = [createdFrom, createdTo, updatedFrom, updatedTo]
const allLibrary = ref(false)
const language = ref('BOTH')
const page = ref(1)
const size = 42
const response = ref<Page<LibraryItem> & { path?: { id: string; name: string }[] }>({ items: [], total: 0 })
const hits = ref<Page<SubtitleHit>>({ items: [], total: 0 })
const busy = ref(true)
const failed = ref(false)
const selected = ref<LibraryItem[]>([])
const last = ref(-1)
const selecting = ref(false)
const selectionMode = computed(() => selecting.value || trash.value)
const hovered = ref(false)
const confirmUpload = ref(false)
const uploadFiles = ref<File[]>([])
const limits = ref<UploadLimits>()
const saving = ref(false)
const linking = ref(0)
const stoppingUpload = ref(false)
const uploadKeys = ref<string[]>([])
const uploadTarget = ref<{ folderId: string; title: string }>({folderId:'',title:''})
const uploadFolderId = computed(() => uploadTarget.value.folderId || library.tree.rootId)
const folderOpen = ref(false)
const editingFolder = ref<Folder>()
const folderMode = ref<'create'|'rename'|'appearance'>('create')
const folderIcon = ref('folder')
const folderColor = ref('')
const folderSaving = ref(false)
const folderName = ref('')
const detailsOpen = ref(false)
const savingDetails = ref(false)
const videoDetail = ref<Video>()
const videoTags = ref<string[]>([])
const coverFile = ref<File>()
const coverPreview = ref('')
const bulkTagOpen = ref(false)
const bulkTags = ref<string[]>([])
const bulkOperation = ref<'ADD' | 'REMOVE'>('ADD')
const batchVideos = computed(() => selected.value.filter(item => item.type === 'video'))
const moveOpen = ref(false)
const moveTo = ref('')
const moveItems = ref<LibraryItem[]>([])
const tagOpen = ref(false)
const tagEdit = ref<Tag>()
const tagName = ref('')
const tagColor = ref('#514cdf')
const confirmOpen = ref(false)
const confirmItems = ref<LibraryItem[]>([])
const permanent = ref(false)
const context = ref<{ item: LibraryItem; x: number; y: number }>()
const videoFilters = computed(() => Boolean(subtitleState.value || mediaState.value || studyState.value ||
  minTime.value || maxTime.value || dateFilters.some(date => date.value)))
const expandedFilters = computed(() => Boolean(tagIds.value.length || allLibrary.value ||
  (searchType.value === 'subtitle' ? language.value !== 'BOTH' : videoFilters.value)))
const configuredQuery = computed(() => actualKeyword.value || (searchType.value === 'video' && expandedFilters.value))
const subtitleSearch = computed(() => !trash.value && searchType.value === 'subtitle')
const showHits = computed(() => subtitleSearch.value && !!actualKeyword.value)
const folderIndex = computed(() => new Map(library.tree.items.map(folder => [folder.id, folder])))
const revealDocument = computed(() => typeof route.query.revealDocument==='string' && /^\d{1,18}$/.test(route.query.revealDocument)
  ? route.query.revealDocument : undefined)
const path = computed(() => {
  if (response.value.path?.at(-1)?.id === folderId.value) return response.value.path
  return folderPath(folderId.value)
})
const title = computed(() => trash.value ? '回收站' : folderId.value === library.tree.rootId ? '我的资料库' : path.value.at(-1)?.name || '资料库')
function folderPath(id: string) {
  return libraryFolderPath(folderIndex.value, library.tree.rootId, id)
}
let controller: AbortController | undefined
let searchTimer = 0
useForeground(() => { void library.refresh().catch(notices.failed) })
watch(keyword, value => {
  clearTimeout(searchTimer)
  if (value === routeKeyword()) return
  const location = route.fullPath
  searchTimer = window.setTimeout(() => {
    if (route.fullPath !== location) return
    void router.replace({ path:route.path, query:{ ...route.query, q:value || undefined }, hash:route.hash })
  },220)
})
const searchInputs = [folderId, trash, tagIds, tagMatch, subtitleState, mediaState, studyState,
  tableSort, allLibrary, language, minTime, maxTime, searchType, ...dateFilters]
watch(searchInputs, () => {
  page.value = 1
  clearSelection()
})
watch([actualKeyword, page, () => library.moveVersion], clearSelection)
watch(actualKeyword, () => { page.value = 1 })
watch([folderId, trash], () => { selecting.value = false; scrollArea.value?.scrollTo({ top: 0 }) })
watch(subtitleSearch, enabled => { if (enabled) selecting.value = false })
watch([...searchInputs, actualKeyword, page, revealDocument, () => library.version], load, { immediate: true })
watch(() => tasks.tasks.map(task => task.id + task.status).join(','), () => { if (!trash.value) void load() })
watch(() => route.query.action, action => {
  if (desktopLocalMedia && (action === 'link-local' || action === 'upload') && !trash.value) {
    void router.replace({ path:route.path, query:{...route.query,action:undefined} })
    void linkFiles()
  } else if (action === 'folder') {
    editFolder()
    void router.replace({ path:route.path })
  } else if (action === 'upload' && !trash.value) {
    stageUpload([])
    const nextQuery = { ...route.query }
    delete nextQuery.action
    void router.replace({ path:route.path, query:nextQuery, hash:route.hash })
  }
}, { immediate: true })
watch(revealDocument, id=>{
  if(!id || trash.value)return
  clearFilters()
  page.value=1
  selecting.value=false
  clearSelection()
  scrollArea.value?.scrollTo({top:0})
}, {immediate:true,flush:'sync'})
watch([() => route.path, () => route.query.search, routeKeyword], () => {
  clearTimeout(searchTimer)
  keyword.value = routeKeyword()
})
watch([searchInput, subtitleSearch], ([input, enabled]) => {
  if (input && enabled && !keyword.value) input.focus({ preventScroll:true })
}, { flush:'post' })
watch(detailsOpen, open => { if (!open) resetCover() })
onUnmounted(() => { library.clearDrag(); clearTimeout(searchTimer); controller?.abort(); resetCover() })
function isoDate(date: string, end = false) {
  return date ? new Date(date + (end ? 'T23:59:59.999' : 'T00:00:00')).toISOString() : null
}
async function load() {
  if (!folderId.value && !trash.value) return
  controller?.abort()
  const request = controller = new AbortController()
  const signal = request.signal
  const paging = { page: page.value, size, sort: tableSort.value }
  const includeDocuments = true
  failed.value = false
  try {
    if (trash.value) response.value = await api('/trash' + query({...paging,includeDocuments}), { signal })
    else if (subtitleSearch.value) {
      if (!showHits.value) return
      busy.value = true
      hits.value = await api('/library/subtitle-search', { method: 'POST', signal, body: { q: actualKeyword.value, folderId: allLibrary.value ? null : folderId.value, tagIds: tagIds.value, language: language.value, page: page.value, size } })
    }
    else if (configuredQuery.value && searchType.value === 'video' && !revealDocument.value) {
      response.value = await api('/library/search' + query({includeDocuments}), { method: 'POST', signal, body: {
        ...paging, keyword: actualKeyword.value, folderId: allLibrary.value ? null : folderId.value, recursive: !!configuredQuery.value,
        tagIds: tagIds.value, tagMatch: tagMatch.value, subtitleStatus: subtitleState.value || null, mediaStatus: mediaState.value || null, studyStatus: studyState.value || null,
        minDurationMs: minTime.value ? minTime.value * 1000 : null, maxDurationMs: maxTime.value ? maxTime.value * 1000 : null,
        createdAfter: isoDate(createdFrom.value), createdBefore: isoDate(createdTo.value, true),
        updatedAfter: isoDate(updatedFrom.value), updatedBefore: isoDate(updatedTo.value, true),
      } })
    }
    else {
      const reveal = revealDocument.value
      const result = await api<typeof response.value>('/folders/' + folderId.value + '/children' + query({...paging,includeDocuments,revealDocument:reveal}), { signal })
      if (signal.aborted) return
      response.value = result
      if (reveal && reveal === revealDocument.value) {
        const {revealDocument:_,...query}=route.query
        await router.replace({path:route.path,query})
        page.value = result.page || 1
        busy.value=false
        await nextTick()
        const item = scrollArea.value?.querySelector<HTMLElement>(`[data-resource-kind=document][data-resource-id="${reveal}"]`)
        item?.scrollIntoView({block:'nearest'})
        const action = item?.querySelector<HTMLElement>('.table-title') || item
        action?.focus({preventScroll:true})
      }
    }
  } catch (error) { if (!signal.aborted) { failed.value = true; notices.failed(error) } }
  finally { if (!signal.aborted) busy.value = false }
}
function saveView(key: View) {
  view.value = key
  void session.save({ preferences: { fileView: key } }).catch(notices.failed)
}
function setTableSort(order: string) {
  if (trash.value) trashSort.value=order
  else {
    sort.value=order
    void session.save({preferences:{fileSort:order}}).catch(notices.failed)
  }
}
function changeColumnWidth(column: DetailKey, width: number) {
  detailWidths.value[column]=width
}
function saveColumns() {
  void session.save({ preferences: { fileDetailColumns: [...visibleDetails.value], fileDetailWidths: { ...detailWidths.value } } })
    .catch(notices.failed)
}
function openColumnOptions() {
  detailDraft.value = [...visibleDetails.value]
  detailOptionsOpen.value = true
}
function applyColumnOptions() {
  visibleDetails.value = detailDraft.value
  detailOptionsOpen.value = false
  saveColumns()
}
function handleSelectAll(event: KeyboardEvent) {
  if ((!event.ctrlKey && !event.metaKey) || event.key.toLowerCase() !== 'a' || subtitleSearch.value ||
    (event.target as Element | null)?.closest('input, textarea, select, [contenteditable]')) return
  event.preventDefault()
  selecting.value = true
  selected.value = response.value.items
}
function clearFilters() {
  tagIds.value = []; tagMatch.value = 'ANY'; mediaState.value = ''; subtitleState.value = ''; studyState.value = ''; minTime.value = undefined; maxTime.value = undefined; allLibrary.value = false; language.value = 'BOTH'
  dateFilters.forEach(date => { date.value = '' })
}
function actOn(item: LibraryItem) {
  if (trash.value) { selected.value = [item]; return }
  if (item.type === 'folder') void router.push('/library/' + item.id)
  else if (item.type === 'document') void router.push('/documents/' + item.id)
  else if (item.mediaStatus === 'READY') void router.push('/study/' + item.id)
  else void openVideoDetails(item).catch(notices.failed)
}
async function createDocument() {
  if (creatingDocument.value) return
  creatingDocument.value=true
  try {
    const saved=await api<DocumentInfo>('/documents?summary=true',{method:'POST',body:{
      title:'未命名文稿',format:'BLANK',folderId:destination.value,
      content:initialContent({type:'doc',content:[{type:'paragraph'}]}),
    }})
    library.version++
    await router.push({path:'/documents/'+saved.id,query:{edit:'1'}})
  } catch (error) { notices.failed(error) }
  finally { creatingDocument.value=false }
}
function openHit(hit: SubtitleHit) {
  const back = route.path + query({ q: actualKeyword.value, search: 'subtitle' })
  void router.push({ path: '/study/' + hit.videoId, query: { at: hit.startMs, track: hit.trackId, back } })
}
function clearSelection() { selected.value = []; last.value = -1 }
function toggleSelection() {
  selecting.value = !selecting.value
  if (!selecting.value) clearSelection()
}
function clickItem(item: LibraryItem, index: number, event: MouseEvent | KeyboardEvent) {
  if (!selectionMode.value && !event.ctrlKey && !event.metaKey && !event.shiftKey) {
    actOn(item)
    return
  }
  selecting.value = !trash.value
  if (event.shiftKey && last.value >= 0) {
    selected.value = response.value.items.slice(Math.min(last.value, index), Math.max(last.value, index) + 1)
  } else {
    selected.value = isSelected(item) ? selected.value.filter(other => other.id !== item.id || other.type !== item.type) : [...selected.value, item]
  }
  last.value = index
}
const isSelected = (item: LibraryItem) => selected.value.some(other => other.id === item.id && other.type === item.type)
const selectedResources = (items: LibraryItem[]) => items.map(({ id, type }) => ({ id, type }))
function menu(item: LibraryItem, event: MouseEvent) {
  context.value = { item, x: Math.min(innerWidth - 184, event.clientX || (event.currentTarget as Element).getBoundingClientRect().left), y: Math.min(innerHeight - 252, event.clientY || (event.currentTarget as Element).getBoundingClientRect().bottom) }
}
function editFolder(item?: Folder, mode: 'create'|'rename'|'appearance' = 'create') {
  editingFolder.value = item
  folderMode.value = mode
  folderName.value = item?.name || ''
  folderIcon.value = item?.icon || 'folder'
  folderColor.value = item?.color || ''
  folderOpen.value = true
}
async function saveFolder() {
  if (folderSaving.value || !folderName.value.trim()) return
  const editing = editingFolder.value
  const mode = folderMode.value
  const body = mode === 'appearance' ? {icon:folderIcon.value,color:folderColor.value}
    : mode === 'rename' ? {name:folderName.value}
    : {name:folderName.value,parentId:folderId.value,icon:folderIcon.value,color:folderColor.value}
  folderSaving.value = true
  try {
    await api(editing ? '/folders/' + editing.id : '/folders', { method: editing ? 'PATCH' : 'POST', body })
    folderOpen.value = false
    await library.refresh()
    notices.show(mode === 'appearance' ? '文件夹外观已更新' : mode === 'rename' ? '文件夹已重命名' : '文件夹已创建')
  } catch (error) { notices.failed(error) }
  finally { folderSaving.value = false }
}
function resetCover() {
  if (coverPreview.value) URL.revokeObjectURL(coverPreview.value)
  coverPreview.value = ''
  coverFile.value = undefined
}
function chooseCover(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  input.value = ''
  if (!file) return
  if (!['image/jpeg', 'image/png'].includes(file.type) || file.size > 10 * 1024 * 1024) {
    notices.show('请选择 10 MiB 以内的 PNG 或 JPEG 图片')
    return
  }
  resetCover()
  coverFile.value = file
  coverPreview.value = URL.createObjectURL(file)
}
async function openVideoDetails(item: Video) {
  videoDetail.value = await api<Video>('/videos/' + item.id)
  videoTags.value = videoDetail.value.tags.map(tag => tag.id)
  detailsOpen.value = true
}
async function saveVideoDetails() {
  const video = videoDetail.value
  if (!video || savingDetails.value) return
  savingDetails.value = true
  try {
    await api('/videos/' + video.id, { method: 'PATCH', body: { title: video.title, note: video.note } })
    await api('/videos/' + video.id + '/tags', { method: 'PUT', body: { tagIds: videoTags.value } })
    if (coverFile.value) {
      const form = new FormData()
      form.set('file', coverFile.value)
      await api('/videos/' + video.id + '/cover', { method: 'PUT', body: form })
    }
    detailsOpen.value = false
    await library.refresh()
    notices.show(video.mediaKind==='AUDIO' ? '音频信息已保存' : '视频信息已保存')
  } catch (error) { notices.failed(error) }
  finally { savingDetails.value = false }
}
function openBulkTags() {
  bulkTags.value = []
  bulkOperation.value = 'ADD'
  bulkTagOpen.value = true
}
async function applyBulkTags() {
  if (!batchVideos.value.length || !bulkTags.value.length) return
  try {
    await api('/videos/batch-tags', { method: 'POST', body: {
      videoIds: batchVideos.value.map(item => item.id), tagIds: bulkTags.value, operation: bulkOperation.value,
    } })
    bulkTagOpen.value = false
    await library.refresh()
    notices.show(bulkOperation.value === 'ADD' ? '标签已添加' : '标签已移除')
  } catch (error) { notices.failed(error) }
}
function move(items: LibraryItem[]) { moveItems.value = items; moveTo.value = library.tree.rootId; moveOpen.value = true }
async function applyMove() {
  try {
    await library.moveItems(selectedResources(moveItems.value), moveTo.value)
    moveOpen.value = false
    clearSelection()
  } catch (error) { notices.failed(error) }
}
function hoverFolder(folder: LibraryItem, event: DragEvent) {
  if (!trash.value && folder.type === 'folder') library.hoverDrop(event, folder.id, 'item:' + folder.id)
}
function dropOn(folderId: string, event: DragEvent) {
  if (!trash.value) void library.drop(event, folderId)
}
function dragItem(item: LibraryItem, event: DragEvent) {
  if (!trash.value) library.beginDrag(event, isSelected(item) ? selected.value : [item])
}
function toggleQuickAccess(item: LibraryItem) {
  context.value = undefined
  if (item.type==='folder') void library.setPinned([item.id],!library.isPinned(item.id)).catch(notices.failed)
}
function prepareTrash(items: LibraryItem[], hard = false) { confirmItems.value = items; permanent.value = hard; confirmOpen.value = true }
async function applyTrash() {
  try {
    if (permanent.value) {
      for (const item of confirmItems.value) await api('/trash/' + item.type + '/' + item.id, { method: 'DELETE' })
    } else await api('/library/batch-trash', { method: 'POST', body: { items: selectedResources(confirmItems.value) } })
    confirmOpen.value = false; selected.value = []
    await library.refresh()
    notices.show(permanent.value ? '已永久删除' : '已移入回收站')
  } catch (error) { notices.failed(error) }
}
async function restore(items: LibraryItem[]) {
  try {
    await api('/trash/restore', { method: 'POST', body: { items: selectedResources(items) } })
    selected.value = []
    await library.refresh()
    notices.show('已恢复')
  } catch (error) { notices.failed(error) }
}
function openTag(tag?: Tag) { tagEdit.value=tag; tagName.value=tag?.name || ''; tagColor.value=tag?.color || '#514cdf'; tagOpen.value=true }
async function saveTag() {
  try {
    await api(tagEdit.value ? '/tags/' + tagEdit.value.id : '/tags', { method: tagEdit.value ? 'PATCH' : 'POST', body: { name: tagName.value, color: tagColor.value } })
    tagOpen.value = false; await library.refresh()
  } catch (error) { notices.failed(error) }
}
async function deleteTag() {
  if (!tagEdit.value) return
  try { await api('/tags/' + tagEdit.value.id, { method: 'DELETE' }); tagOpen.value=false; await library.refresh() }
  catch (error) { notices.failed(error) }
}
async function download(item: Video) {
  const playback = await api<{ downloadUrl: string }>('/videos/' + item.id + '/playback')
  if (playback.downloadUrl) window.location.assign(playback.downloadUrl)
}
async function linkFiles(token?: string) {
  const owner = session.user
  if (!owner || saving.value || trash.value) return
  const destination = folderId.value
  linking.value++
  try {
    const batch = desktopLocalFiles ? await readDesktopFiles(owner.id,token) : {media:await pickLocalMedia(owner.id),documents:[],skipped:0}
    if (session.user !== owner) return
    if (batch.skipped) notices.show('已跳过 '+batch.skipped+' 个不支持或超出大小限制的文件。',true)
    if(batch.documents.length) openDocumentImport(batch.documents,{folderId:destination})
    if (!batch.media?.length) return
    const result = await library.linkLocalFiles(batch.media,destination)
    if (result.linked.length) notices.show('已链接 '+result.linked.length+' 个本地文件')
    if (result.failed) notices.show(result.failed+' 个文件链接失败。'+errorText(result.error),true)
  } catch (error) { if (session.user === owner) notices.failed(error) }
  finally { linking.value-- }
}
function acceptsPaste(target: EventTarget | null) {
  const editor = 'input,textarea,select,[contenteditable],[role="textbox"]'
  return !trash.value && !subtitleSearch.value && !!session.user && !saving.value &&
    !(target instanceof Element && target.closest(editor)) && !document.activeElement?.closest(editor) &&
    !document.querySelector('[role="dialog"],[role="alertdialog"],dialog[open]')
}
async function uploadPasted(files: File[]) {
  const owner = session.user
  const destination = folderId.value
  const label = path.value.map(item=>item.name).join(' / ') || title.value
  if (!destination) { notices.show('正在读取目标文件夹，请稍后再粘贴。',true); return }
  try {
    const keys = await uploads.enqueueBatch(files,destination,label)
    if (session.user !== owner) return
    if (keys.length) notices.show(keys.length+' 个文件已加入上传队列 · '+label)
    if (keys.length < files.length) notices.show('已跳过 '+(files.length-keys.length)+' 个重复、为空、过大或格式不支持的文件。',true)
  } catch (error) { if (session.user === owner) notices.failed(error) }
}
function pasteFiles(event: ClipboardEvent) {
  if (event.defaultPrevented || !event.clipboardData?.files.length || !acceptsPaste(event.target)) return
  event.preventDefault()
  // A browser File has no durable local reference. Desktop copies must always be explicitly requested.
  if (desktopLocalMedia) {
    notices.show(desktopLocalFiles ? '请从访达复制文件，或使用「添加资源」。' : '请升级桌面版以粘贴本地链接，或使用「添加资源」。',true)
    return
  }
  const pasted=Array.from(event.clipboardData.files)
  const media=separateDocuments(pasted)
  if(media.length) void uploadPasted(media)
}
let stopDesktopPaste: (() => void) | undefined
const addGroup=ref<HTMLElement>()
const uploadPicker=ref<HTMLInputElement>()
const addOpen=ref(false)
const alignStart=ref(false)
function toggleAdd() {
  alignStart.value=(addGroup.value?.getBoundingClientRect().left ?? 0) < 154
  addOpen.value=!addOpen.value
}
function closeAdd() {
  addOpen.value=false
  addGroup.value?.querySelector('button')?.focus()
}
function leaveAdd(event:FocusEvent) {
  if (event.relatedTarget instanceof Node && !addGroup.value?.contains(event.relatedTarget)) addOpen.value=false
}
function outsideAdd(event:PointerEvent) {
  if (!addGroup.value?.contains(event.target as Node)) addOpen.value=false
}
onMounted(() => {
  document.addEventListener('pointerdown',outsideAdd,true)
  window.addEventListener('paste',pasteFiles)
  stopDesktopPaste = onDesktopFilePaste(token => {
    if (!acceptsPaste(document.activeElement)) return false
    void linkFiles(token)
    return true
  })
})
onUnmounted(() => {
  document.removeEventListener('pointerdown',outsideAdd,true)
  window.removeEventListener('paste',pasteFiles)
  stopDesktopPaste?.()
})
function appendUploads(event: Event) {
  const input = event.target as HTMLInputElement
  for (const file of input.files || []) uploadFiles.value.push(file)
  input.value = ''
}
function openFilePicker(event: KeyboardEvent) {
  (event.currentTarget as HTMLElement).querySelector<HTMLInputElement>('input[type="file"]')?.click()
}
function separateDocuments(files:File[]){
  const documents=files.filter(file=>isReadingFile(file.name))
  if(documents.length)openDocumentImport(documents,{folderId:destination.value})
  return files.filter(file=>!isReadingFile(file.name))
}
function stageUpload(files: File[]) {
  if(files.length && files.every(file=>isReadingFile(file.name)))return openDocumentImport(files,{folderId:destination.value})
  uploadTarget.value = { folderId:folderId.value, title:path.value.map(item=>item.name).join(' / ') || title.value }
  uploadKeys.value = []
  uploadFiles.value = files
  confirmUpload.value = true
  void uploads.getLimits().then(result => { limits.value = result }).catch(notices.failed)
}
function validate(file: File) {
  if (isReadingFile(file.name)) return file.size?'':'空文件'
  if (!isSupportedMediaFile(file.name)) return '格式不支持'
  if (!file.size) return '空文件'
  if (limits.value && file.size > limits.value.maxFileBytes) return '超出单文件上限'
  return ''
}
function dropped(event: DragEvent) {
  hovered.value = false
  if (trash.value || !event.dataTransfer?.files.length) return
  const droppedFiles=Array.from(event.dataTransfer.files)
  if (desktopLocalMedia) {
    if(!separateDocuments(droppedFiles).length)return
    void linkFiles()
    return
  }
  stageUpload(Array.from(event.dataTransfer.files))
}
async function startUpload() {
  if (saving.value || !uploadFolderId.value) return
  saving.value = true
  try {
    const target = uploadTarget.value
    const documents=uploadFiles.value.filter(file=>isReadingFile(file.name))
    const media=uploadFiles.value.filter(file=>!isReadingFile(file.name))
    const keys = media.length ? await uploads.enqueueBatch(media, uploadFolderId.value, target.title) : []
    if(documents.length){
      confirmUpload.value=false
      uploadFiles.value=[]
      if(keys.length)notices.show(keys.length+' 个音视频已加入上传队列')
      openDocumentImport(documents,{folderId:target.folderId})
      return
    }
    if (!keys.length) { notices.show('请选择可上传的视频或音频文件。',true); return }
    uploadKeys.value = keys
    uploadFiles.value = []
  } catch (error) { notices.failed(error) }
  finally { saving.value = false }
}
</script>

<template>
  <div class="page library-page" :class="{ 'file-drop-active': hovered, 'choosing-items':selectionMode }" @dragover.prevent="hovered=Boolean($event.dataTransfer?.types.includes('Files') && !trash)" @dragleave.self="hovered=false" @drop.prevent="dropped" @keydown.esc="context=undefined; selecting=false; clearSelection()" @keydown="handleSelectAll" tabindex="-1">
    <div ref="scrollArea" class="library-scroll fill-table-stack">
    <div class="page-heading">
      <div><h1>{{ title }}</h1><p>{{ trash ? '管理已移除的文件夹和资源。' : '管理视频、音频和文档，查找字幕。' }}</p></div>
    </div>
    <div v-if="!trash" class="toolbar library-toolbar">
      <div class="search-bar"><Search :size="17" /><input ref="searchInput" v-model="keyword" :placeholder="subtitleSearch ? '搜索字幕原文或译文…' : '搜索资源名称或备注…'" aria-label="资料库搜索" /><button v-if="keyword" class="icon-button" aria-label="清空搜索" @click="keyword=''"><X :size="14" /></button><UiSelect v-model="searchType" aria-label="搜索范围"><option value="video">资源信息</option><option value="subtitle">字幕内容</option></UiSelect></div>
      <UiButton :variant="expandedFilters ? 'primary' : 'default'" @click="filterOpen=true"><SlidersHorizontal :size="16" /> 筛选</UiButton>
      <span class="toolbar-spacer" />
      <div ref="addGroup" class="library-add" @keydown.esc.stop="closeAdd" @focusout="leaveAdd">
        <UiButton variant="primary" class="add-trigger" aria-label="新建或添加" title="新建或添加" :aria-expanded="addOpen" @click="toggleAdd"><Plus :size="19" /></UiButton>
        <div v-if="addOpen" class="add-options" :class="{start:alignStart}" role="group" aria-label="新建和添加操作">
          <UiButton variant="ghost" :disabled="creatingDocument" @click="closeAdd(); createDocument()"><FilePlus2 :size="17"/>新建文稿</UiButton>
          <UiButton variant="ghost" @click="closeAdd(); editFolder()"><FolderPlus :size="17"/>新建文件夹</UiButton>
          <hr />
          <UiButton v-if="desktopLocalMedia" variant="ghost" :disabled="saving || linking>0" @click="closeAdd(); linkFiles()"><Link2 :size="17"/>{{ linking ? '正在链接…' : '添加资源' }}</UiButton>
          <UiButton variant="ghost" @click="closeAdd(); uploadPicker?.click()"><Upload :size="17"/>{{ desktopLocalMedia ? '上传副本' : '上传资源' }}</UiButton>
        </div>
        <input type="file" hidden ref="uploadPicker" :accept="resourceAccept" multiple :aria-label="desktopLocalMedia ? '上传副本' : '上传资源'" @change="stageUpload(Array.from(($event.target as HTMLInputElement).files || [])); ($event.target as HTMLInputElement).value=''" />
      </div>
      <template v-if="!subtitleSearch">
        <UiButton :variant="selecting?'primary':'default'" :aria-pressed="selecting" @click="toggleSelection"><ListChecks :size="16" /> {{ selecting ? '完成选择' : '选择' }}</UiButton>
        <LibraryViewSwitch :model-value="view" @update:model-value="saveView" />
        <UiButton v-if="displayDetails" variant="icon" aria-label="选择详细视图列" title="选择详细视图列" @click="openColumnOptions"><Columns3 :size="17" /></UiButton>
      </template>
    </div>
    <div v-if="(selecting || selected.length) && !subtitleSearch" class="selection-toolbar library-selection-toolbar">
      <span>已选择 {{ selected.length }} 项</span>
      <UiButton size="small" variant="ghost" @click="selected=response.items">全选当前页</UiButton>
      <UiButton v-if="!trash" size="small" :disabled="!selected.length" @click="move(selected)">移动</UiButton>
      <UiButton v-if="!trash && batchVideos.length" size="small" @click="openBulkTags"><TagIcon :size="14" /> 批量标签</UiButton>
      <UiButton v-if="trash" size="small" @click="restore(selected)">恢复</UiButton>
      <UiButton size="small" variant="danger" :disabled="!selected.length" @click="prepareTrash(selected,trash)">{{ trash ? '永久删除' : '移入回收站' }}</UiButton>
      <UiButton size="small" variant="icon" aria-label="取消选择" title="取消选择" @click="trash ? clearSelection() : toggleSelection()"><X :size="15" /></UiButton>
    </div>
    <p v-if="busy" class="muted loading-label">正在打开资料库…</p>
    <EmptyState v-else-if="failed" :icon="FolderOpen" title="无法读取资料库"><UiButton @click="load">重新加载</UiButton></EmptyState>
    <EmptyState v-else-if="subtitleSearch && !showHits" :icon="Captions" title="输入关键词搜索字幕" />
    <template v-else-if="showHits">
      <EmptyState v-if="!hits.items.length" :icon="Captions" title="没有匹配的字幕" message="试试其他关键词或扩大检索范围。" />
      <div v-else class="subtitle-results">
        <button v-for="hit in hits.items" :key="hit.trackId + hit.segmentId" class="subtitle-result" @click="openHit(hit)">
          <span class="time-button">{{ timestamp(hit.startMs) }}</span><span class="result-text"><small>{{ hit.title }} · {{ hit.folderPath || folderPath(hit.folderId).map(x=>x.name).join(' / ') }}</small><strong>{{ hit.learningText }}</strong><span>{{ hit.nativeText }}</span></span><ChevronRight :size="17" />
        </button>
      </div>
      <Pager v-model="page" :total="hits.total" :size="size" />
    </template>
    <template v-else>
      <EmptyState v-if="!response.items.length" :icon="trash ? Trash2 : configuredQuery ? Search : FolderOpen" :title="trash ? '回收站为空' : configuredQuery ? '没有匹配的结果' : '文件夹为空'" :message="trash ? undefined : configuredQuery ? '试试其他关键词或调整筛选条件。' : addMediaHint">
        <UiButton v-if="!trash && !configuredQuery && desktopLocalMedia" :disabled="saving || linking>0" @click="linkFiles()"><Upload :size="16" /> 选择本地文件</UiButton>
        <label v-else-if="!trash && !configuredQuery" class="ui-button default" tabindex="0" @keydown.enter.prevent="openFilePicker" @keydown.space.prevent="openFilePicker"><Upload :size="16" /> 选择资源<input type="file" class="sr-only" :accept="resourceAccept" multiple aria-label="选择资源" @change="stageUpload(Array.from(($event.target as HTMLInputElement).files || [])); ($event.target as HTMLInputElement).value=''" /></label>
      </EmptyState>
      <LibraryCollection v-if="response.items.length" :items="response.items" :view="view" :trash="trash" :columns="activeColumns"
        :widths="detailWidths" :order="tableSort" filling @sort="setTableSort" @resize-column="changeColumnWidth" @resized="saveColumns" :selection-mode="selectionMode" :is-selected="isSelected" :drop-target="library.dropTarget"
        :draggable="!trash" actions @activate="clickItem" @menu="menu" @drag-item="dragItem" @hover-folder="hoverFolder"
        @leave-folder="(item,event)=>library.leaveDrop(event,'item:'+item.id)" @end-drag="library.clearDrag" @drop-folder="dropOn">
      </LibraryCollection>
      <Pager v-model="page" :total="response.total" :size="size" />
    </template>
    </div>
    <nav v-if="!trash && path.length" class="library-path" aria-label="目录路径">
      <template v-for="(item, index) in path" :key="item.id">
        <ChevronRight v-if="index" :size="13" class="library-path-separator" aria-hidden="true" />
        <RouterLink :to="index ? '/library/'+item.id : '/library'" :class="{ 'folder-drop-target':library.dropTarget==='crumb:'+item.id }"
          :title="index ? item.name : '资料库'" :aria-current="index===path.length-1 ? 'location' : null"
          @dragover="library.hoverDrop($event,item.id,'crumb:'+item.id)"
          @dragleave="library.leaveDrop($event,'crumb:'+item.id)" @drop="dropOn(item.id,$event)">
          <FolderGlyph :icon="folderIndex.get(item.id)?.icon" :color="folderIndex.get(item.id)?.color" :size="15" />
          <span>{{ index ? item.name : '资料库' }}</span>
        </RouterLink>
      </template>
    </nav>
    <button v-if="context" class="context-dismiss" aria-label="关闭菜单" @click="context=undefined" />
    <div v-if="context" class="context-menu" :style="{left:context.x+'px',top:context.y+'px'}">
      <button v-if="!trash" @click="actOn(context.item); context=undefined">打开</button>
      <button v-if="!trash && context.item.type==='folder'" @click="editFolder(context.item,'rename'); context=undefined">重命名</button>
      <button v-if="!trash && context.item.type==='folder'" @click="editFolder(context.item,'appearance'); context=undefined">自定义外观…</button>
      <button v-if="!trash && context.item.type==='folder'" @click="toggleQuickAccess(context.item)">{{ library.isPinned(context.item.id) ? '从快捷访问移除' : '添加到快捷访问' }}</button>
      <button v-if="!trash && context.item.type==='video'" @click="openVideoDetails(context.item).catch(notices.failed); context=undefined">{{ context.item.mediaKind==='AUDIO' ? '编辑音频详情' : '编辑视频详情' }}</button>
      <button v-if="!trash && context.item.type==='video' && !context.item.localFileKey" @click="download(context.item).catch(notices.failed); context=undefined"><Download :size="15" /> 下载原文件</button>
      <button v-if="!trash" @click="move([context.item]); context=undefined">移动到…</button>
      <button v-if="trash" @click="restore([context.item]); context=undefined">恢复</button>
      <button class="error-text" @click="prepareTrash([context.item],trash); context=undefined">{{ trash ? '永久删除' : '移入回收站' }}</button>
    </div>

    <UiDialog v-model="folderOpen" :busy="folderSaving" :title="folderMode==='appearance' ? '自定义文件夹' : folderMode==='rename' ? '重命名文件夹' : '新建文件夹'">
      <form class="form-stack" @submit.prevent="saveFolder">
        <label v-if="folderMode!=='appearance'">文件夹名称<input v-model.trim="folderName" required maxlength="180" placeholder="输入文件夹名称" /></label>
        <p v-else>{{ folderName }}</p>
        <FolderAppearanceEditor v-if="folderMode!=='rename'" v-model:icon="folderIcon" v-model:color="folderColor" />
        <div class="dialog-footer"><UiButton :disabled="folderSaving" @click="folderOpen=false">取消</UiButton><UiButton type="submit" variant="primary" :disabled="folderSaving">{{ editingFolder ? '保存' : '创建' }}</UiButton></div>
      </form>
    </UiDialog>
    <UiDialog v-model="confirmUpload" :title="desktopLocalMedia ? '上传副本' : '上传资源'" wide stable :busy="saving || stoppingUpload">
      <UploadBatchProgress v-if="uploadKeys.length" :keys="uploadKeys" @close="confirmUpload=false" @stopping="stoppingUpload=$event" />
      <div v-else class="form-stack">
        <p class="muted">目标目录 · {{ uploadTarget.title }}</p>
        <p v-if="desktopLocalMedia" class="muted">此操作会上传副本。仅保存本地链接可使用「添加资源」。</p>
        <label class="upload-picker">
          <Upload :size="25" /><span>{{ uploadFiles.length ? '继续添加文件 · 已选 '+uploadFiles.length+' 个' : '选择视频、音频或文档' }}</span>
          <small>文档 DOCX、PDF、Markdown、TXT · 视频 MP4、MOV、MKV、WebM、M4V · 音频 MP3、M4A、WAV、OGG、FLAC、AAC、Opus<span v-if="limits"> · 单文件上限 {{ fileSize(limits.maxFileBytes) }} · 配额 {{ fileSize(limits.quotaBytes) }}</span></small>
          <input type="file" class="sr-only" multiple :accept="resourceAccept" :disabled="saving" aria-label="添加文件" @change="appendUploads" />
        </label>
        <div v-for="(file,index) in uploadFiles" :key="index" class="pending-file">
          <FileText v-if="isReadingFile(file.name)" :size="18"/><MediaGlyph v-else :audio="isAudioFile(file.name)" :size="18" /> <strong>{{ file.name }}</strong><span>{{ fileSize(file.size) }}</span>
          <small v-if="validate(file)" class="error-text">{{ validate(file) }}</small>
          <UiButton size="small" variant="icon" :disabled="saving" :aria-label="'移除 '+file.name" title="移除" @click="uploadFiles.splice(index,1)"><X :size="15" /></UiButton>
        </div>
        <div class="dialog-footer">
          <UiButton :disabled="saving" @click="confirmUpload=false">取消</UiButton>
          <UiButton variant="primary" :disabled="saving || !limits || !uploadFolderId || !uploadFiles.some(file=>!validate(file))" @click="startUpload">{{ saving ? '正在准备…' : '开始上传' }}</UiButton>
        </div>
      </div>
    </UiDialog>
    <UiDialog v-model="filterOpen" title="筛选资料库"><div class="form-stack">
      <label class="inline-field"><input v-model="allLibrary" type="checkbox" /> 搜索整个资料库</label>
      <label v-if="searchType==='subtitle'">字幕语言<UiSelect v-model="language"><option value="BOTH">原文和译文</option><option value="LEARNING">仅原文</option><option value="NATIVE">仅译文</option></UiSelect></label>
      <template v-else><div class="form-columns"><label>媒体状态<UiSelect v-model="mediaState"><option value="">全部</option><option v-for="(label,key) in mediaStatus" :key="key" :value="key">{{ label }}</option></UiSelect></label><label>字幕状态<UiSelect v-model="subtitleState"><option value="">全部</option><option v-for="(label,key) in subtitleStatus" :key="key" :value="key">{{ label }}</option></UiSelect></label></div>
      <label>学习进度<UiSelect v-model="studyState"><option value="">全部</option><option value="NOT_STARTED">未开始</option><option value="IN_PROGRESS">学习中</option><option value="COMPLETED">已完成</option></UiSelect></label>
      <div class="form-columns"><label>最短时长（秒）<input v-model.number="minTime" type="number" min="0" /></label><label>最长时长（秒）<input v-model.number="maxTime" type="number" min="0" /></label></div>
      <div class="form-columns"><label>上传日期从<input v-model="createdFrom" :max="createdTo || undefined" type="date" /></label><label>上传日期至<input v-model="createdTo" :min="createdFrom || undefined" type="date" /></label></div>
      <div class="form-columns"><label>更新日期从<input v-model="updatedFrom" :max="updatedTo || undefined" type="date" /></label><label>更新日期至<input v-model="updatedTo" :min="updatedFrom || undefined" type="date" /></label></div></template>
      <label v-if="library.tags.length && searchType==='video'">标签匹配<UiSelect v-model="tagMatch"><option value="ANY">任意匹配</option><option value="ALL">全部匹配</option></UiSelect></label>
      <div class="tag-list"><label v-for="tag in library.tags" :key="tag.id" class="inline-field"><input v-model="tagIds" type="checkbox" :value="tag.id" /> <button type="button" class="tag" :style="{'--tag-color':tag.color}" @click.prevent="openTag(tag)">{{ tag.name }}</button></label></div>
      <div class="dialog-footer"><UiButton @click="openTag()"><TagIcon :size="15" /> 新建标签</UiButton><UiButton @click="clearFilters">清空</UiButton><UiButton variant="primary" @click="filterOpen=false">完成</UiButton></div>
    </div></UiDialog>
    <UiDialog v-model="tagOpen" :title="tagEdit ? '编辑标签' : '新建标签'"><form class="form-stack" @submit.prevent="saveTag"><label>名称<input v-model.trim="tagName" required maxlength="60" /></label><label>颜色<input v-model="tagColor" type="color" /></label><div class="dialog-footer"><UiButton v-if="tagEdit" variant="danger" @click="deleteTag">删除标签</UiButton><UiButton variant="primary" type="submit">保存</UiButton></div></form></UiDialog>
    <UiDialog v-model="detailOptionsOpen" title="详细视图列">
      <form class="form-stack" @submit.prevent="applyColumnOptions">
        <label v-for="column in detailColumns" :key="column.key" class="inline-field"><input v-model="detailDraft" :value="column.key" type="checkbox" :disabled="column.key==='name'" /> {{ column.label }}</label>
        <div class="dialog-footer"><UiButton @click="detailDraft=detailColumns.map(column=>column.key)">显示全部</UiButton><UiButton type="submit" variant="primary">保存</UiButton></div>
      </form>
    </UiDialog>
    <UiDialog v-model="bulkTagOpen" title="批量标签">
      <form class="form-stack" @submit.prevent="applyBulkTags">
        <p class="muted">已选择 {{ batchVideos.length }} 项资源</p>
        <label>操作<UiSelect v-model="bulkOperation"><option value="ADD">添加标签</option><option value="REMOVE">移除标签</option></UiSelect></label>
        <div class="tag-list"><label v-for="tag in library.tags" :key="tag.id" class="inline-field"><input v-model="bulkTags" type="checkbox" :value="tag.id" />{{ tag.name }}</label></div>
        <div class="dialog-footer"><UiButton @click="openTag()">新建标签</UiButton><UiButton type="submit" variant="primary" :disabled="!bulkTags.length">应用</UiButton></div>
      </form>
    </UiDialog>
    <UiDialog v-model="detailsOpen" :title="videoDetail?.mediaKind==='AUDIO' ? '音频详情' : '视频详情'" :busy="savingDetails"><form v-if="videoDetail" class="form-stack" @submit.prevent="saveVideoDetails">
      <div v-if="videoDetail.mediaKind!=='AUDIO'" class="cover-option">
        <MediaThumbnail class="cover-preview" :item="videoDetail" :preview="coverPreview" alt="视频封面预览" :size="23" />
        <label class="ui-button default" tabindex="0" @keydown.enter.prevent="openFilePicker" @keydown.space.prevent="openFilePicker"><ImagePlus :size="16" /> 更换封面<input type="file" class="sr-only" accept="image/png,image/jpeg" aria-label="选择封面图片" @change="chooseCover" /></label>
        <UiButton v-if="coverFile" variant="ghost" @click="resetCover">撤销</UiButton>
      </div>
      <label>{{ videoDetail.mediaKind==='AUDIO' ? '音频名称' : '视频名称' }}<input v-model.trim="videoDetail.title" required maxlength="200" /></label>
      <label>备注<textarea v-model="videoDetail.note" rows="4" maxlength="15000" /></label>
      <details>
        <summary>文件信息</summary>
        <dl class="detail-grid"><dt>原文件</dt><dd>{{ videoDetail.originalFilename }}</dd><dt>文件大小</dt><dd>{{ fileSize(videoDetail.sizeBytes) }}</dd><template v-if="videoDetail.mediaKind!=='AUDIO'"><dt>分辨率</dt><dd>{{ videoDetail.width && videoDetail.height ? videoDetail.width + ' × ' + videoDetail.height : '—' }}</dd></template></dl>
      </details>
      <div class="tag-list"><label v-for="tag in library.tags" :key="tag.id" class="inline-field"><input v-model="videoTags" type="checkbox" :value="tag.id" />{{ tag.name }}</label></div>
      <div class="dialog-footer"><UiButton :disabled="savingDetails" @click="openTag()">新建标签</UiButton><UiButton type="submit" variant="primary" :disabled="savingDetails">保存</UiButton></div>
    </form></UiDialog>
    <UiDialog v-model="moveOpen" title="移动到文件夹"><form class="form-stack" @submit.prevent="applyMove"><label>目标文件夹<UiSelect v-model="moveTo" required><option :value="library.tree.rootId">我的资料库</option><option v-for="folder in library.tree.items.filter(item=>item.id!==library.tree.rootId)" :key="folder.id" :value="folder.id">{{ folderPath(folder.id).slice(1).map(item=>item.name).join(' / ') }}</option></UiSelect></label><div class="dialog-footer"><UiButton type="submit" variant="primary">移动</UiButton></div></form></UiDialog>
    <UiDialog v-model="confirmOpen" :title="permanent ? '永久删除' : '移入回收站'"
      :description="permanent ? '删除后无法恢复。' : '之后可以从回收站恢复。'">
      <p>已选择 {{ confirmItems.length }} 项</p>
      <template #footer>
        <UiButton @click="confirmOpen=false">取消</UiButton>
        <UiButton variant="danger" @click="applyTrash">{{ permanent ? '永久删除' : '移入回收站' }}</UiButton>
      </template>
    </UiDialog>
  </div>
</template>


<style scoped>
.library-page {
  --library-path-height: 40px;
  height: 100%;
  min-height: 0;
  display: flex;
  flex-direction: column;
  padding-bottom: 0;
}
.library-add { position:relative }
.library-add .add-trigger { width:36px; padding:0 }
.add-options { position:absolute; right:0; top:calc(100% + 6px); z-index:24; width:158px; display:grid; gap:2px; padding:5px; border:1px solid var(--border); background:var(--surface); box-shadow:var(--shadow); border-radius:11px }
.add-options.start { left:0; right:auto }
.add-options .ui-button { justify-content:flex-start; gap:10px; color:var(--text) }
.add-options hr { margin:3px 6px; border:0; border-top:1px solid var(--border) }
.library-scroll { flex: 1; min-height: 0; overflow: auto; padding-bottom: 16px; }
.library-path {
  flex: none;
  display: flex;
  align-items: center;
  gap: 3px;
  min-height: var(--library-path-height);
  overflow: auto hidden;
  border-top: 1px solid var(--border);
  color: var(--muted);
  font-size: .82rem;
  scrollbar-width: thin;
}
.library-path > svg { flex: none; opacity: .65; }
.library-path a { display: flex; align-items: center; gap: 5px; flex: none; min-width: 0; max-width: 42ch; padding: 3px 5px; border-radius: 5px; }
.library-path a span { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.library-path a svg { flex: none; }
.library-path a[aria-current='location'] { color: var(--text); }
.library-path a:hover { background: var(--hover); color: var(--accent-ink); }
.library-selection-toolbar {
  position: fixed;
  z-index: 13;
  bottom: calc(var(--library-path-height) + var(--tab-height, 0px) + var(--safe-bottom) + 10px);
  left: 50%;
  transform: translateX(-50%);
  width: max-content;
  max-width: calc(100% - 20px);
  flex-wrap: wrap;
  justify-content: center;
  background: var(--surface);
  box-shadow: var(--shadow);
}
.cover-option { display: flex; align-items: center; flex-wrap: wrap; gap: 9px; }
.cover-preview { width: 88px; aspect-ratio: 16 / 10; border-radius: 7px; }
</style>
