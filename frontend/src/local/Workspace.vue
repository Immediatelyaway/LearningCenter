<script setup lang="ts">
import { computed, ref, watch, onUnmounted } from 'vue'
import { useRoute } from 'vue-router'
import { House, CalendarDays, BookOpenCheck, Settings2, HardDrive, Cloud, PanelLeft, X, CircleAlert, CheckCircle2, Star } from 'lucide-vue-next'
import PlanSidebar from '../features/plans/PlanSidebar.vue'
import { useNotices } from '../stores/notices'
import { savedWords } from './runtime'
import { useLibrary } from '../stores/library'

const tabs=[
  {path:'/library',name:'资料库',icon:House},
  {path:'/plans',name:'学习计划',icon:CalendarDays},
  {path:'/dictionary',name:'公共词库',icon:BookOpenCheck},
  {path:'/settings',name:'设置',icon:Settings2},
]
const route=useRoute()
const notices=useNotices()
const library=useLibrary()
const current=computed(()=>tabs.find(t=>t.path===route.path) || tabs[0])
const compact=matchMedia('(max-width:880px)')
const collapsed=ref(compact.matches)
function resize(){collapsed.value=compact.matches}
function close(){if(compact.matches) collapsed.value=true}
compact.addEventListener('change',resize)
onUnmounted(()=>compact.removeEventListener('change',resize))
watch(()=>route.fullPath,close)
const folder=computed(()=>String(route.query.folder||'device'))
const selectedRoot=computed(()=>{
  let id=folder.value
  while(!['device','cloud'].includes(id)) id=library.tree.items.find(f=>f.id===id)?.parentId||'device'
  return id
})
</script>

<template>
  <div class="workspace offline">
    <nav class="rail" aria-label="主导航">
      <RouterLink v-for="t in tabs" :key="t.path" :to="t.path" class="rail-link" :class="{last:t.path==='/settings'}"
        active-class="selected" :title="t.name" :aria-label="t.name" @click="close">
        <component :is="t.icon" :size="19" :stroke-width="1.75"/><span class="tab-label">{{t.name}}</span>
      </RouterLink>
    </nav>
    <aside class="resource-sidebar" :class="{'sidebar-collapsed':collapsed}" :inert="collapsed">
      <div class="workspace-brand"><strong>{{current.name}}</strong><button class="rail-link" aria-label="收起侧栏" @click="collapsed=true"><PanelLeft :size="19"/></button></div>
      <div class="sidebar-content">
        <PlanSidebar v-if="route.path==='/plans'" @navigate="close"/>
        <div v-else-if="route.path==='/library'" class="side-links">
          <template v-for="id in ['device','cloud']" :key="id">
            <RouterLink :to="{path:'/library',query:{folder:id}}" class="side-link" :class="{selected:selectedRoot===id}" @click="close">
              <component :is="id==='device'?HardDrive:Cloud" :size="17"/>{{id==='device'?'本地资源':'iCloud 资源'}}
            </RouterLink>
            <RouterLink v-for="f in library.tree.items.filter(f=>f.parentId===id)" :key="f.id"
              class="side-link sub" :class="{selected:folder===f.id}" :to="{path:'/library',query:{folder:f.id}}"><span class="truncate">{{f.name}}</span></RouterLink>
          </template>
        </div>
        <div v-else-if="route.path==='/dictionary'" class="side-links">
          <RouterLink class="side-link" :class="{selected:!route.query.saved}" to="/dictionary"><BookOpenCheck :size="17"/>词库查询</RouterLink>
          <RouterLink class="side-link" :class="{selected:route.query.saved}" to="/dictionary?saved=1"><Star :size="17"/>已收藏 · {{savedWords.length}}</RouterLink>
        </div>
        <div v-else class="side-link selected"><Settings2 :size="17"/>通用设置</div>
      </div>
    </aside>
    <button v-if="!collapsed" class="mobile-sidebar-backdrop" aria-label="关闭导航" @click="close"/>
    <div class="workspace-main" :class="{'workspace-main-collapsed':collapsed}">
      <button v-if="collapsed" class="rail-link sidebar-expand" aria-label="展开侧栏" @click="collapsed=false"><PanelLeft :size="19"/></button>
      <main class="main-view"><RouterView :key="route.path==='/dictionary'?route.fullPath:route.path"/></main>
    </div>
  </div>
  <div class="notice-stack" aria-live="polite">
    <div v-for="n in notices.items" :key="n.id" class="notice" :class="{'notice-error':n.error}">
      <component :is="n.error?CircleAlert:CheckCircle2" :size="18"/><span>{{n.text}}</span>
      <button class="icon-button" aria-label="关闭通知" @click="notices.close(n.id)"><X :size="15"/></button>
    </div>
  </div>
</template>

<style>
.offline .rail { gap:7px }
.offline .rail .last { margin-top:auto }
.offline .workspace-main { position:relative }
.offline .workspace-main .sidebar-expand { position:absolute;left:10px;top:20px;z-index:3 }
.offline .side-link.sub { padding-left:36px }
.offline .workspace-main-collapsed .page-heading h1 { padding-left:40px }
.offline .side-link.selected { background:var(--accent-wash);color:var(--accent-ink) }
@media(max-width:880px) {
 .offline .workspace-main .sidebar-expand {top:12px}
 .offline .page-heading h1 {line-height:40px;font-size:1.36rem}
 .offline .main-view .page {padding-top:12px}
 .offline .plans-heading {padding-left:0}
}
@media(max-width:720px) {
 .workspace.offline .rail { grid-template-columns:repeat(4,minmax(0,1fr));gap:3px }
 .offline .rail .last { margin:0 }
}
</style>
