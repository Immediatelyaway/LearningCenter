<script setup lang="ts">
import { computed, onUnmounted, ref, watch } from 'vue'
import { ChevronRight, FolderOpen, Search } from 'lucide-vue-next'
import { api, errorText, query } from '../../api/http'
import { useLibrary } from '../../stores/library'
import { useSession } from '../../stores/session'
import type { Folder, LibraryItem, Page } from '../../types/model'
import UiButton from '../../components/UiButton.vue'
import UiDialog from '../../components/UiDialog.vue'
import MoreRows from '../../components/MoreRows.vue'
import { appendPage } from '../../components/appendPage'
import LibraryCollection from './LibraryCollection.vue'
import LibraryViewSwitch from './LibraryViewSwitch.vue'
import { libraryFolderPath } from './folderPath'
import { detailColumns, type LibraryView } from './libraryViews'
import FolderGlyph from './FolderGlyph.vue'

const props = withDefaults(defineProps<{ disabled?: boolean; description?: string; applyLabel?: string; single?:boolean }>(), {
  description: '可以跨文件夹多选视频。清空后按全部视频抽题。',
  applyLabel: '应用筛选',
})
const emit=defineEmits<{named:[id:string,title:string]}>()
const selected = defineModel<string[]>({required:true})
const library = useLibrary()
const session = useSession()
const opened = ref(false)
const draft = ref<string[]>([])
const folder = ref('')
const keyword = ref('')
const term = ref('')
const page = ref(1)
const pathBar = ref<HTMLElement>()
const view = ref<LibraryView>('list')
const order=ref('name,asc')
const widths=ref<Partial<Record<typeof detailColumns[number]['key'],number>>>({})
type Directory = Pick<Folder,'id'|'name'|'icon'|'color'>
type DirectoryResult = Page<LibraryItem> & { path?: Directory[] }
const result = ref<DirectoryResult>({items:[],total:0})
const directory = ref<Directory[]>([])
const size = 24
const busy = ref(false)
const failure = ref('')
const folderId = computed(() => folder.value || library.tree.rootId)
const folders = computed(() => new Map(library.tree.items.map(item => [item.id,item])))
const path = computed<Directory[]>(() => directory.value.at(-1)?.id===folderId.value
  ? directory.value : libraryFolderPath(folders.value,library.tree.rootId,folderId.value))
const columns = computed(() => detailColumns.filter(column => (view.value==='details'
  ? ['name','type','size','duration','status','updated']
  : ['name','duration','status']).includes(column.key)))
let request: AbortController | undefined

function initialize() {
  draft.value=[...selected.value]
  folder.value=''
  term.value=''
  keyword.value=''
  page.value=1
  const preference = session.preferences.preferences.fileView
  view.value=preference==='grid' || preference==='details' ? preference : 'list'
  if (!library.tree.rootId) void library.refresh().catch(error => { failure.value=errorText(error) })
}
defineExpose({ show() {
  initialize()
  opened.value=true
} })
function moveTo(id: string) {
  folder.value=id
  term.value=''
  keyword.value=''
  page.value=1
}
function search() {
  term.value=keyword.value.trim()
  page.value=1
}
async function load() {
  request?.abort()
  if (!opened.value || !folderId.value) return
  const next=request=new AbortController()
  const signal=next.signal
  busy.value=true
  failure.value=''
  try {
    const paging={page:page.value,size,sort:order.value}
    const items=term.value
      ? await api<DirectoryResult>('/library/search',{method:'POST',signal,body:{...paging,keyword:term.value,folderId:folderId.value,recursive:true}})
      : await api<DirectoryResult>('/folders/'+folderId.value+'/children'+query(paging),{signal})
    if (!signal.aborted) {
      for(const item of items.items)if(item.type==='video')emit('named',item.id,item.name)
      result.value=appendPage(result.value,items,page.value,item=>item.type+':'+item.id)
      if (items.path) directory.value=items.path
    }
  } catch(error) { if (!signal.aborted) failure.value=errorText(error) }
  finally { if (!signal.aborted) busy.value=false }
}
watch([opened,folderId,term,page,order],load)
watch([pathBar,path],([bar])=>{
  if(bar)bar.scrollLeft=bar.scrollWidth
},{flush:'post'})
onUnmounted(() => request?.abort())
function activate(item: LibraryItem) {
  if (item.type==='folder') return moveTo(item.id)
  if (item.type!=='video') return
  draft.value=draft.value.includes(item.id) ? draft.value.filter(id => id!==item.id) : props.single ? [item.id] : [...draft.value,item.id]
}
function apply() {
  selected.value=[...draft.value]
  opened.value=false
}
</script>

<template>
  <UiDialog v-model="opened" :title="single ? '选择资源' : '选择视频'" :description="description" size="xl">
    <template v-if="!single" #trigger><UiButton :disabled="disabled" @click="initialize"><FolderOpen :size="16" /> 选择视频<small v-if="selected.length">{{ selected.length }}</small></UiButton></template>
    <div class="video-picker choosing-items">
      <form class="toolbar" @submit.prevent="search">
        <label class="search-bar"><Search :size="16" /><input v-model="keyword" type="search" :aria-label="single ? '搜索资源' : '搜索视频'" placeholder="搜索当前目录及子目录…" @search="search" /></label>
        <UiButton type="submit">搜索</UiButton>
        <LibraryViewSwitch v-model="view" />
      </form>
      <div class="video-picker-items dialog-scroll-region" :aria-busy="busy">
        <p v-if="failure" class="error-text" role="alert">{{ failure }} <button type="button" class="bare-link" @click="load">重试</button></p>
        <p v-else-if="(busy && page===1) || !folderId" class="muted" role="status">正在读取资料库…</p>
        <p v-else-if="!result.items.length" class="muted video-picker-empty">{{ term ? '没有匹配的资源' : '文件夹为空' }}</p>
        <LibraryCollection v-else :items="result.items" :view="view" :columns="columns" :widths="widths" :order="order" selection-mode videos-only @sort="order=$event; page=1" @resize-column="(key,width)=>widths[key]=width"
          :is-selected="item => item.type==='video' && draft.includes(item.id)" @activate="activate">
          <template #more><MoreRows :page="page" :total="result.total" :busy="busy" :size="size" @next="page++"/></template>
        </LibraryCollection>
      </div>
      <nav ref="pathBar" class="picker-path" aria-label="目录路径">
        <template v-for="(item,index) in path" :key="item.id">
          <ChevronRight v-if="index" :size="13" aria-hidden="true" />
          <button type="button" :title="index ? item.name : '资料库'" :aria-current="index===path.length-1 ? 'location' : undefined" @click="moveTo(item.id)">
            <FolderGlyph :icon="item.icon || folders.get(item.id)?.icon" :color="item.color || folders.get(item.id)?.color" :size="15" /> <span>{{ index ? item.name : '资料库' }}</span>
          </button>
        </template>
      </nav>
    </div>
    <template #footer>
      <span class="muted picker-count" role="status">已选 {{ draft.length }} 个{{ single ? '资源' : '视频' }}</span>
      <UiButton variant="ghost" :disabled="!draft.length" @click="draft=[]">清空</UiButton>
      <UiButton variant="primary" :disabled="single && draft.length!==1" @click="apply">{{ applyLabel }}</UiButton>
    </template>
  </UiDialog>
</template>

<style scoped>
.video-picker { display:grid; grid-template-columns:minmax(0,1fr); gap:8px; container:picker / inline-size; }
.video-picker .toolbar { margin:0; }
.video-picker .search-bar { flex:1; min-width:0; }
.video-picker-items { --dialog-region-height:clamp(220px,calc(var(--app-height, 100dvh) - 335px),520px); display:flex; flex-direction:column; }
.video-picker-items :deep(.table-wrap) { flex:1; min-height:0; }
.video-picker-items :deep(.file-grid) { flex:none; }
.video-picker-items > p { padding:14px 5px; }
.picker-path { border-top:1px solid var(--border); display:flex; align-items:center; gap:4px; overflow:auto; padding-top:8px; }
.picker-path button { display:inline-flex; gap:5px; align-items:center; flex:none; max-width:min(100%,42ch); padding:4px; color:var(--muted); }
.picker-path button span { white-space:nowrap; overflow:hidden; text-overflow:ellipsis; }
.picker-path :deep(svg) { flex:none; }
.picker-path button:hover,.picker-path button[aria-current] { color:var(--accent-ink); }
.picker-count { margin-inline-end:auto; }
@container picker (max-width:430px) {
  .video-picker .toolbar :deep(.segmented) { margin-inline-start:auto; }
  .video-picker .search-bar { flex-basis:calc(100% - 92px); }
  .video-picker-items { --dialog-region-height:clamp(172px,calc(var(--app-height, 100dvh) - 365px),390px); }
}
</style>
