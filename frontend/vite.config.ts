import { randomUUID } from 'node:crypto'
import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import tailwindcss from '@tailwindcss/vite'

const release = randomUUID()
export default defineConfig({
  plugins: [vue(), tailwindcss(), {
    name: 'workspace-release',
    apply: 'build',
    transformIndexHtml() {
      return [{ tag: 'meta', attrs: { name: 'workspace-release', content: release }, injectTo: 'head' }]
    },
    generateBundle() {
      this.emitFile({ type: 'asset', fileName: 'release.json', source: JSON.stringify({ release }) })
    },
  }],
  build: { rollupOptions: { input: { workspace: "index.html", admin: "admin.html" } } },
  server: { host: '127.0.0.1', proxy: { '/api': process.env.API_PROXY_TARGET ?? 'http://localhost:8080' } },
})
