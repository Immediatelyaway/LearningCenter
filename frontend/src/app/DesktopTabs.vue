<script setup lang="ts">
import { nextTick, onMounted, onUnmounted, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { Plus, X, Copy, RotateCw, SquareArrowOutUpRight } from 'lucide-vue-next'
import { openInTab, windowsDesktop, type TabState } from './windowsDesktop'
import { useTasks } from '../stores/tasks'
import { useNotices } from '../stores/notices'

const route=useRoute()
const tasks=useTasks()
const notices=useNotices()
const tabs=ref<TabState>()
const strip=ref<HTMLElement>()
const popup=ref<HTMLElement>()
const menu=ref<{x:number;y:number;id?:string;link?:HTMLAnchorElement}>()
const titles:Record<string,string>={
  library:'资料库',study:'学习工作台',documents:'文档',agent:'智能体',tasks:'任务中心',
  plans:'学习计划',practice:'自我检测',favorites:'收藏夹',recent:'最近学习',
  dictionary:'公共词库',settings:'设置',trash:'回收站',
}
function send(action:string,key?:string,filename?:string) {
  menu.value=undefined
  void windowsDesktop?.postMessage({action,key,filename}).catch(notices.failed)
}
function create(link?:HTMLAnchorElement) {
  menu.value=undefined
  void openInTab(link?.href || '/library',link?.textContent?.trim() || '资料库')?.catch(notices.failed)
}
let previous=''
function title() {
  const heading=document.querySelector('.main-view .rename-title span, .main-view h1')
  const name=(heading?.textContent?.trim() || titles[route.path.split('/')[1]] || '映语').slice(0,150)
  if(previous===name) return
  previous=name
  void windowsDesktop?.postMessage({action:'tabTitle',filename:name}).catch(()=>{})
}
const observer=new MutationObserver(title)
watch(()=>route.fullPath,title,{flush:'post'})
function revealCurrentTab(){
  const el=strip.value
  const current=el?.querySelector('.page-tab.current')
  if(!el || !current || !el.clientWidth || tabs.value?.active!==tabs.value?.current)return
  const tab=current.getBoundingClientRect(), viewport=el.getBoundingClientRect()
  // Only scroll the tab strip. Scrolling its ancestors can move the page being read.
  if(tab.left<viewport.left)el.scrollLeft-=viewport.left-tab.left
  else if(tab.right>viewport.right)el.scrollLeft+=tab.right-viewport.right
}
watch(strip,(el,_,cleanup)=>{
  if(!el)return
  const resize=new ResizeObserver(revealCurrentTab)
  resize.observe(el)
  cleanup(()=>resize.disconnect())
},{flush:'post'})
function closeMenu(){menu.value=undefined}
function receive(e:Event) {
  const state=(e as CustomEvent<TabState>).detail
  const visible=state.active===state.current
  const wasVisible=!tabs.value || tabs.value.active===tabs.value.current
  tabs.value=state
  if(!visible && wasVisible) {
    menu.value=undefined
    window.dispatchEvent(new Event('lingua-tab-deactivated'))
    tasks.disconnect()
    document.querySelectorAll('video,audio').forEach(el=>(el as HTMLMediaElement).pause())
  } else if(visible && !wasVisible) {
    tasks.connect()
    window.dispatchEvent(new Event('lingua-tab-activated'))
  }
  if(visible) void nextTick(revealCurrentTab)
}
function show(e:MouseEvent,id?:string,link?:HTMLAnchorElement) {
  e.preventDefault()
  menu.value={x:e.clientX,y:e.clientY,id,link}
  void nextTick(()=>{
    const el=popup.value
    if(!el || !menu.value) return
    menu.value.x=Math.max(4,Math.min(e.clientX,innerWidth-el.offsetWidth-5))
    menu.value.y=Math.max(4,Math.min(e.clientY,innerHeight-el.offsetHeight-5))
    el.querySelector('button')?.focus({preventScroll:true})
  })
}
function linkEvent(e:MouseEvent) {
  const link=(e.target as Element).closest<HTMLAnchorElement>('a[href]')
  if(!link || link.origin!==location.origin || link.download || !tabs.value || !titles[link.pathname.split('/')[1]]) return
  if(e.type==='contextmenu') {
    if(!link.closest('.side-tree-item') && !link.closest('[role=dialog]')) show(e,undefined,link)
  } else if((e.type==='click' && (link.target==='_blank' || e.ctrlKey || e.metaKey)) || (e.type==='auxclick' && e.button===1)) {
    e.preventDefault()
    e.stopPropagation()
    create(link)
  }
}
function keyboard(e:KeyboardEvent) {
  const state=tabs.value
  if(e.isComposing || !state || e.altKey) return
  if(e.key==='Escape' && menu.value) { menu.value=undefined; e.preventDefault(); e.stopPropagation(); return }
  if(!e.ctrlKey || (e.key.toLowerCase()==='w' && document.querySelector('[role=dialog]'))) return
  const i=state.items.findIndex(t=>t.id===state.current)
  const count=state.items.length
  switch(e.key.toLowerCase()) {
    case 't': create(); break
    case 'w': send('tabClose',state.current); break
    case 'tab': send('tabSelect',state.items[(i+(e.shiftKey?-1:1)+count)%count].id); break
    default:return
  }
  e.preventDefault()
  e.stopPropagation()
}
onMounted(()=>{
  window.addEventListener('lingua-tabs',receive)
  window.addEventListener('resize',closeMenu)
  window.addEventListener('keydown',keyboard,true)
  for(const name of ['contextmenu','click','auxclick'] as const) window.addEventListener(name,linkEvent,true)
  const main=document.querySelector('.main-view')
  if(main) observer.observe(main,{childList:true,subtree:true,characterData:true})
  title()
})
onUnmounted(()=>{
  observer.disconnect()
  window.removeEventListener('resize',closeMenu)
  window.removeEventListener('lingua-tabs',receive)
  window.removeEventListener('keydown',keyboard,true)
  for(const name of ['contextmenu','click','auxclick'] as const) window.removeEventListener(name,linkEvent,true)
})
</script>

<template>
  <div v-if="tabs" class="desktop-tabs" aria-live="polite" @contextmenu.prevent="show($event)" @dblclick.self="create()">
    <div class="tab-strip" ref="strip" role="tablist" aria-label="已打开的标签页"
      @wheel="e=>{if(strip && e.deltaY) strip.scrollLeft+=e.deltaY}">
      <div v-for="tab in tabs.items" :key="tab.id" class="page-tab" :class="{current:tab.id===tabs.current}"
        @contextmenu.stop="show($event,tab.id)" @auxclick.middle.prevent="send('tabClose',tab.id)">
        <button role="tab" :title="tab.title" :aria-selected="tab.id===tabs.current" @click="send('tabSelect',tab.id)">{{ tab.title }}</button>
        <button class="tab-close" :aria-label="'关闭标签页 '+tab.title" title="关闭标签页" @click="send('tabClose',tab.id)"><X :size="13"/></button>
      </div>
    </div>
    <button class="tab-add" title="新建标签页 (Ctrl+T)" aria-label="新建标签页" @click="create()"><Plus :size="17"/></button>
    <template v-if="menu">
      <button class="context-dismiss" aria-label="关闭标签菜单" @click="menu=undefined" @contextmenu.stop.prevent="menu=undefined"/>
      <div ref="popup" class="context-menu tab-menu" :style="{left:menu.x+'px',top:menu.y+'px'}" @contextmenu.stop.prevent>
        <button v-if="menu.link" @click="create(menu.link)"><SquareArrowOutUpRight :size="15"/>在新标签页中打开</button>
        <template v-else>
          <button @click="create()"><Plus :size="15"/>新建标签页</button>
          <template v-if="menu.id">
            <button @click="send('tabDuplicate',menu.id)"><Copy :size="15"/>复制标签页</button>
            <button @click="send('tabReload',menu.id)"><RotateCw :size="15"/>重新加载</button>
            <hr/>
            <button @click="send('tabClose',menu.id)">关闭标签页</button>
            <button :disabled="tabs.items.length<2" @click="send('tabOthers',menu.id)">关闭其他标签页</button>
            <button :disabled="tabs.items.at(-1)?.id===menu.id" @click="send('tabRight',menu.id)">关闭右侧标签页</button>
          </template>
        </template>
      </div>
    </template>
  </div>
</template>

<style scoped>
.desktop-tabs { display:flex; align-items:center; gap:4px; flex:none; height:var(--tab-height); padding:4px 7px 0; background:var(--sidebar); box-shadow:inset 0 -1px var(--border); user-select:none }
/* Keep the strip outside the scrim, including its contextual commands. */
:global(body:has(.dialog-layer):not(:has(.is-study-fullscreen)) .desktop-tabs) {
  position:relative; z-index:70; pointer-events:auto; box-shadow:0 1px 0 var(--border),0 3px 10px #0000000a;
}
.tab-strip { display:flex; min-width:0; gap:2px; height:100%; overflow-x:auto; overscroll-behavior-inline:contain; scrollbar-width:none }
.page-tab { display:flex; align-items:center; flex:1 1 170px; min-width:108px; width:170px; padding:0 5px 0 12px; border-radius:8px 8px 0 0; color:var(--muted); border:1px solid transparent }
.page-tab:hover,.tab-add:hover { background:var(--hover) }
.page-tab.current { background:var(--surface); border-color:var(--border); border-bottom-color:var(--surface); color:var(--text); font-weight:600 }
[role=tab] { min-width:0; flex:1; height:100%; font-size:13px; white-space:nowrap; overflow:hidden; text-overflow:ellipsis; text-align:left }
.tab-add,.tab-close { display:grid; flex:none; place-items:center; width:22px; height:22px; border-radius:5px; color:var(--muted) }
.tab-close:hover { background:var(--accent-wash); color:var(--text) }
.tab-add { width:26px; height:26px; margin-bottom:4px }
.tab-menu { min-width:192px; max-height:calc(100dvh - 12px); overflow:auto }
.tab-menu hr { margin:4px; border:0; border-top:1px solid var(--border) }
.tab-menu button:disabled { opacity:.4 }
.page-tab :focus-visible { outline-offset:-2px }
</style>
