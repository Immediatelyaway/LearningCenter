<script setup lang="ts">
import type { Component } from 'vue'
import type { RouteLocationRaw } from 'vue-router'

defineProps<{ label: string; items: { id?:string; label: string; to: RouteLocationRaw; icon?: Component; active?: boolean; detail?: string; progress?:number }[] }>()
defineEmits<{ navigate: [] }>()
</script>

<template>
  <nav class="side-links" :aria-label="label">
    <RouterLink v-for="item in items" :key="item.id ?? item.label" :to="item.to" custom v-slot="{ href, navigate }">
      <a :href="href" class="side-link" :class="{ active:item.active }" :aria-current="item.active ? 'page' : undefined"
        :title="item.label" @contextmenu.prevent @click="navigate($event); $emit('navigate')">
        <component :is="item.icon" v-if="item.icon" :size="16" aria-hidden="true" />
        <span class="sidebar-link-copy"><span>{{ item.label }}</span><small v-if="item.detail">{{ item.detail }}</small>
          <progress v-if="item.progress!=null" :value="item.progress" max="100" :aria-label="item.label+'学习进度'" :title="item.progress+'%'"/>
        </span>
      </a>
    </RouterLink>
  </nav>
</template>

<style scoped>
.side-link { user-select:none; -webkit-user-select:none; }
.sidebar-link-copy { display:grid; min-width:0; gap:1px; }
.sidebar-link-copy > span { overflow:hidden; text-overflow:ellipsis; white-space:nowrap; }
.sidebar-link-copy small { font-size:.74rem; color:var(--muted); }
.sidebar-link-copy:has(progress) { flex:1; padding-block:3px }
.sidebar-link-copy progress { width:100%; height:4px; margin-top:5px }
</style>
