import {createApp} from 'vue'
import {createPinia} from 'pinia'
import {createRouter,createWebHistory} from 'vue-router'
import './styles/index.css'
import './styles/touch.css'
import App from './App.vue'
import {AgentPage,AgentSettings} from './index'
const router=createRouter({history:createWebHistory(),routes:[
  {path:'/agent/:chatId?',component:AgentPage},
  {path:'/settings/ai',component:AgentSettings},
  {path:'/:pathMatch(.*)*',redirect:'/agent'},
]})
createApp(App).use(createPinia()).use(router).mount('#app')
