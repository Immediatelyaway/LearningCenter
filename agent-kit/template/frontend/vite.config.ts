import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import tailwind from '@tailwindcss/vite'
export default defineConfig({
  plugins:[vue(),tailwind()],
  server:{host:'127.0.0.1',proxy:{'/api':'http://127.0.0.1:8180'}},
})
