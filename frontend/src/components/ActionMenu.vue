<script setup lang="ts">
import type { Component } from 'vue'
import { ContextMenuRoot,ContextMenuTrigger,ContextMenuPortal,ContextMenuContent,ContextMenuItem } from 'reka-ui'
import { Copy, Link2 } from 'lucide-vue-next'
import { copyText } from '../app/copyText'
import { useNotices } from '../stores/notices'

defineProps<{label:string;href?:string;actions:{label:string;icon:Component;run:()=>void;disabled?:boolean;danger?:boolean}[]}>()
const notices=useNotices()
function copyLink(href:string) { copy(new URL(href,document.baseURI).href) }
function copy(value:string) {
  void copyText(value).then(()=>notices.show('已复制')).catch(notices.failed)
}
</script>
<template>
  <ContextMenuRoot>
    <ContextMenuTrigger as-child><slot/></ContextMenuTrigger>
    <ContextMenuPortal>
      <ContextMenuContent class="actions-popup" :collision-padding="8" :aria-label="label+'操作'">
        <ContextMenuItem v-for="item in actions.filter(a=>!a.danger)" :key="item.label" :disabled="item.disabled"
          @select="item.run()"><component :is="item.icon" :size="15"/>{{ item.label }}</ContextMenuItem>
        <ContextMenuItem @select="copy(label)"><Copy :size="15"/>复制名称</ContextMenuItem>
        <ContextMenuItem v-if="href" @select="copyLink(href)"><Link2 :size="15"/>复制链接</ContextMenuItem>
        <ContextMenuItem v-for="item in actions.filter(a=>a.danger)" :key="item.label" class="danger" :disabled="item.disabled"
          @select="item.run()"><component :is="item.icon" :size="15"/>{{ item.label }}</ContextMenuItem>
      </ContextMenuContent>
    </ContextMenuPortal>
  </ContextMenuRoot>
</template>
<style>
[data-reka-popper-content-wrapper]:has(> .actions-popup) { z-index:1000 !important; }
.actions-popup { pointer-events:auto !important; z-index:1000; min-width:168px; padding:5px; max-height:var(--reka-context-menu-content-available-height,calc(var(--app-height) - 16px)); max-width:min(360px,calc(100vw - 16px)); overflow:auto; overscroll-behavior:contain; overflow-wrap:anywhere; }
.actions-popup > [role=menuitem] { display:flex; align-items:center; gap:10px; padding:8px 10px; font-size:.88rem; border-radius:6px; cursor:default; outline:none; }
.actions-popup [data-highlighted] { background:var(--hover); }
.actions-popup [data-disabled] { opacity:.45; }
.actions-popup .danger { color:var(--danger); }

.actions-popup .danger[data-highlighted] { background:color-mix(in srgb,var(--danger) 10%,transparent); }
</style>
