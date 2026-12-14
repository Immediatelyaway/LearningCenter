import { createApp } from 'vue'
import { createPinia } from 'pinia'
import { createMemoryHistory, createRouter } from 'vue-router'
import { trackKeyboard } from '../app/viewport'
import '../styles/index.css'
import '../styles/touch.css'
import Workspace from './Workspace.vue'
import Library from './Library.vue'
import Settings from './Settings.vue'
import Plans from '../features/plans/LearningPlansPage.vue'
import Dictionary from '../features/vocabulary/VocabularyPage.vue'
import { boot,play } from './runtime'

async function start() {
  trackKeyboard()
  const router=createRouter({history:createMemoryHistory(),routes:[
    {path:'/',redirect:'/library'},
    {path:'/library',component:Library},
    {path:'/plans',component:Plans},
    {path:'/dictionary',component:Dictionary},
    {path:'/settings',component:Settings},
    {path:'/study/:id',component:Library,beforeEnter:to=>{ void play(String(to.params.id));return false }},
  ]})
  const app=createApp(Workspace).use(createPinia())
  await boot()
  app.use(router)
  await router.isReady()
  app.mount('#app')
}
start().catch(error=>{
  document.getElementById('app')!.textContent='本机资料库未能打开。'+String(error)
})
