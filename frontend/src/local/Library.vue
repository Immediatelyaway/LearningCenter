<script setup lang="ts">
import { computed,ref,watch } from 'vue'
import { useRoute,useRouter } from 'vue-router'
import { Plus,Link2,Cloud,FolderPlus,Copy,FolderOpen,Search,RefreshCw,ListChecks,ChevronRight } from 'lucide-vue-next'
import UiButton from '../components/UiButton.vue'
import UiDialog from '../components/UiDialog.vue'
import UiSelect from '../components/UiSelect.vue'
import EmptyState from '../components/EmptyState.vue'
import LibraryCollection from '../features/library/LibraryCollection.vue'
import LibraryViewSwitch from '../features/library/LibraryViewSwitch.vue'
import { detailColumns,type LibraryView } from '../features/library/libraryViews'
import { useLibrary } from '../stores/library'
import { useSession } from '../stores/session'
import { useNotices } from '../stores/notices'
import type { LibraryItem,Video } from '../types/model'
import { browse,cloud,operate,play,busy,media } from './runtime'

const route=useRoute(),router=useRouter(),store=useLibrary(),notices=useNotices(),session=useSession()
const view=ref<LibraryView>((session.preferences.preferences.fileView as LibraryView)||'list')
const keyword=ref(''),kind=ref('all'),sort=ref('name,asc'),name=ref('')
const adding=ref(false),creating=ref(false),selecting=ref(false),actions=ref(false),removing=ref(false)
const selected=ref(new Set<string>())
const folder=computed(()=>String(route.query.folder||'device'))
const path=computed(()=>{
  const result=[]
  let key=folder.value
  while(key && key!=='root'){
    const f=store.tree.items.find(row=>row.id===key)
    if(!f)break
    result.unshift(f)
    key=f.parentId||''
  }
  return result
})
const drive=computed(()=>folder.value==='cloud'||path.value[0]?.id==='cloud')
const missing=computed(()=>!path.value.length)
const items=computed(()=>browse(folder.value,keyword.value.trim(),sort.value).filter(i=>kind.value==='all'||(i.type==='video'&&i.mediaKind===kind.value)))
const columns=computed(()=>detailColumns.filter(c=>view.value==='details'?c.key!=='tags':['name','size','position','updated'].includes(c.key)))
const widths=ref<Partial<Record<typeof detailColumns[number]['key'],number>>>({})
const selection=computed(()=>media.value.filter(v=>selected.value.has(v.id)))
const canUnlink=computed(()=>selection.value.length&&selection.value.every(v=>v.localFileKey))
watch(folder,()=>{clear();keyword.value='';kind.value='all'})
watch(view,mode=>void session.save({preferences:{...session.preferences.preferences,fileView:mode}}).catch(notices.failed))
function clear(){ selected.value.clear();selecting.value=false }
function activate(item:LibraryItem) {
  if(item.type==='folder') return router.push({path:'/library',query:{folder:item.id}})
  if(item.type!=='video') return
  if(!selecting.value) return play(item.id)
  if(!selected.value.delete(item.id)) selected.value.add(item.id)
}
function menu(item:LibraryItem){
  if(item.type!=='video') return activate(item)
  selected.value=new Set([item.id])
  actions.value=true
}
async function add(mode:'link'|'import'|'folder') {
  adding.value=false
  if(await operate(mode,{id:folder.value,name:name.value})) {
    creating.value=false
    name.value='';keyword.value='';kind.value='all'
  }
}
async function apply(mode:'copy'|'unlink') {
  const ids=[...selected.value]
  actions.value=false;removing.value=false
  if(mode==='copy'&&!drive.value&&!cloud.value&&!(await operate('connect'))) return
  if(await operate(mode,{id:drive.value?'device':'cloud',ids})) {
    clear();notices.show(mode==='copy'?'已复制到'+(drive.value?'本地资源':'iCloud 资源'):'已移除链接，原文件已保留。')
  }
}
function toggleSelect(){ if(selecting.value)clear();else selecting.value=true }
function selectAll(){ selected.value=new Set(items.value.filter((v):v is Video=>v.type==='video').map(v=>v.id)) }
</script>
<template>
 <div class="page library-page" :class="{'choosing-items':selecting}" @keydown.esc="clear">
  <div class="library-scroll fill-table-stack">
    <div class="page-heading">
      <div><h1>{{path.length>1?path.at(-1)?.name:drive?'iCloud 资源':'我的资料库'}}</h1>
        <p>{{drive?'在 iCloud 云盘中管理音视频。':'管理本机的视频和音频，离线学习。'}}</p>
      </div>
      <UiButton variant="icon" title="刷新" aria-label="刷新" :disabled="busy" @click="operate('list')"><RefreshCw :size="17" :class="{'animate-spin':busy}"/></UiButton>
    </div>
    <template v-if="!missing">
      <div class="toolbar library-toolbar">
        <div class="search-bar"><Search :size="17"/><input v-model="keyword" type="search" placeholder="搜索资源名称…" aria-label="资料库搜索"/></div>
        <UiSelect v-model="kind" aria-label="筛选"><option value="all">全部资源</option><option value="VIDEO">视频</option><option value="AUDIO">音频</option></UiSelect>
        <span class="toolbar-spacer"/>
        <UiButton variant="primary" aria-label="新建或添加" title="新建或添加" :disabled="busy" @click="adding=true"><Plus :size="17"/></UiButton>
        <UiButton @click="toggleSelect"><ListChecks :size="16"/>{{selecting?'取消':'选择'}}</UiButton>
        <LibraryViewSwitch v-model="view"/>
      </div>
      <div v-if="path.length>1" class="crumbs">
        <template v-for="f in path" :key="f.id"><RouterLink :to="{path:'/library',query:{folder:f.id}}">{{f.name}}</RouterLink><ChevronRight v-if="f.id!==folder" :size="14"/></template>
      </div>
      <div v-if="selecting" class="toolbar">
        <UiButton size="small" @click="selectAll">全选</UiButton>
        <UiButton size="small" :disabled="!selection.length" @click="actions=true">管理已选 ({{selection.length}})</UiButton>
      </div>
      <p v-if="busy" class="muted" role="status">正在处理本机资料，请稍候…</p>
      <LibraryCollection v-if="items.length" :items="items" :view="view" :columns="columns" :widths="widths"
        :order="sort" :selection-mode="selecting" :is-selected="item=>selected.has(item.id)" videos-only actions filling
        @sort="sort=$event" @resize-column="(key,value)=>widths[key]=value" @activate="activate" @menu="menu"/>
      <EmptyState v-else-if="!busy" :icon="FolderOpen" :title="keyword||kind!=='all'?'没有匹配的资源':'文件夹为空'"
        :message="keyword||kind!=='all'?'请调整关键词或筛选条件。':drive?'添加的副本将通过 iCloud 云盘同步。':'添加链接即可播放，原文件保留在原位置。'">
        <UiButton v-if="!keyword&&kind==='all'" @click="add(drive?'import':'link')"><Plus :size="16"/>添加音视频</UiButton>
      </EmptyState>
      <div class="local-footer"><span>{{drive?'iCloud 资源':'本地资源'}}</span>{{items.length}} 项</div>
    </template>
    <EmptyState v-else-if="drive" :icon="Cloud" title="连接 iCloud 云盘" message="在各设备选择同一个私人文件夹，映语会在其中建立资料库。">
      <UiButton variant="primary" :disabled="busy" @click="operate('connect')">选择文件夹</UiButton>
    </EmptyState>
    <RouterLink v-else to="/library">文件夹不可用，返回资料库</RouterLink>
  </div>
  <UiDialog v-model="adding" title="新建或添加">
    <div class="choices">
      <UiButton v-if="!drive" @click="add('link')"><Link2 :size="17"/>添加本地链接<small>不复制原文件</small></UiButton>
      <UiButton @click="add('import')"><Copy :size="17"/>{{drive?'导入副本到 iCloud':'导入本地副本'}}</UiButton>
      <UiButton @click="adding=false;creating=true"><FolderPlus :size="17"/>新建文件夹</UiButton>
    </div>
  </UiDialog>
  <UiDialog v-model="creating" title="新建文件夹">
    <form class="toolbar" @submit.prevent="add('folder')"><input v-model="name" placeholder="文件夹名称" required maxlength="100"/><UiButton type="submit" variant="primary" :disabled="busy||!name.trim()">创建</UiButton></form>
  </UiDialog>
  <UiDialog v-model="actions" :title="selection.length===1?selection[0].name:'已选择 '+selection.length+' 项'">
    <div class="choices">
      <UiButton v-if="selection.length===1" @click="actions=false;play(selection[0].id)">播放</UiButton>
      <UiButton @click="apply('copy')">复制到{{drive?'本地资源':' iCloud 资源'}}</UiButton>
      <UiButton v-if="canUnlink" variant="danger" @click="actions=false;removing=true">移除链接</UiButton>
    </div>
  </UiDialog>
  <UiDialog v-model="removing" title="移除本地链接？" description="不会删除源文件。相关计划将保留进度，重新添加链接后可以继续播放。">
    <UiButton variant="danger" @click="apply('unlink')">移除 {{selection.length}} 个链接</UiButton>
  </UiDialog>
 </div>
</template>
<style scoped>
.library-page {display:flex;flex-direction:column;height:100%;padding-bottom:10px}
.library-page .page-heading {flex-direction:row;align-items:center;flex-wrap:nowrap}
.library-page .page-heading>div {min-width:0}
.library-page .page-heading h1 {overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.library-page :deep(.empty-state) {flex:1}
.library-scroll {flex:1;min-height:0;overflow:auto}
.crumbs,.local-footer {display:flex;align-items:center;gap:6px;color:var(--muted);font-size:.86rem;padding:10px 0;flex-wrap:wrap}
.local-footer {margin-top:auto;justify-content:space-between;border-top:1px solid var(--border)}
.choices {display:grid;gap:9px}
.choices button {justify-content:flex-start;height:44px}
.choices small {margin-left:auto}
@media(max-width:720px){.library-toolbar {gap:6px}.library-toolbar .search-bar {flex-basis:100%;max-width:none}.library-toolbar :deep(.ui-button) {padding-inline:8px}}
</style>
