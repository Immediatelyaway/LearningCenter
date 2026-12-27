import { randomUUID } from 'node:crypto'
import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import tailwindcss from '@tailwindcss/vite'

const release = randomUUID()
const desktop = process.env.VITE_DESKTOP_EDITION
const omittedPages = /\/(?:agent\/(?:AgentPage|AgentSidebar)|reading\/(?:ReaderPage|DocumentImport)|practice\/(?:PracticePage|PracticeSidebar|VideoPractice))\.vue$/
export default defineConfig({
  plugins: [vue(), tailwindcss(), {
    name: 'desktop-lite-exclusions',
    enforce: 'pre',
    resolveId(id) {
      if (desktop === 'lite' && omittedPages.test(id)) return '\0desktop-omitted'
    },
    load(id) {
      if (id === '\0desktop-omitted') return 'export default {render:()=>null}'
    },
  }, {
    name: 'workspace-release',
    apply: 'build',
    transformIndexHtml() {
      return [{ tag: 'meta', attrs: { name: 'workspace-release', content: release }, injectTo: 'head' }]
    },
    generateBundle() {
      this.emitFile({ type: 'asset', fileName: 'release.json', source: JSON.stringify({ release }) })
    },
  }],
  build: { rollupOptions: { input: desktop ? { workspace: "index.html" } : { workspace: "index.html", admin: "admin.html" } } },
  server: { host: '127.0.0.1', proxy: { '/api': process.env.API_PROXY_TARGET ?? 'http://localhost:8080' } },
})
