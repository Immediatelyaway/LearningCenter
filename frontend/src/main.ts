import { createApp } from 'vue'
import { createPinia } from 'pinia'
import App from './app/App.vue'
import { router } from './app/router'
import './styles/index.css'
import './styles/touch.css'
import './styles/motion.css'
import { trackKeyboard } from './app/viewport'

trackKeyboard()

createApp(App).use(createPinia()).use(router).mount('#app')
