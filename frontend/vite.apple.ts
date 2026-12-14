import { defineConfig } from 'vite'
import vue from '@vitejs/plugin-vue'
import tailwindcss from '@tailwindcss/vite'
import { readFileSync } from 'node:fs'

// A single classic script loads under file: without a localhost server or relaxed WebKit permissions.
export default defineConfig({
  publicDir:false,
  define:{'process.env.NODE_ENV':JSON.stringify('production')},
  plugins:[vue(),tailwindcss(),{
    name:'local-entry',
    generateBundle() {
      this.emitFile({type:'asset',fileName:'index.html',source:readFileSync('src/local/index.html','utf8')})
    }
  }],
  build:{
    outDir:'dist-apple',target:'safari17',cssCodeSplit:false,
    lib:{entry:'src/local/main.ts',name:'Lingua',formats:['iife'],fileName:()=> 'app.js',cssFileName:'app'},
    rollupOptions:{output:{inlineDynamicImports:true}}
  }
})
