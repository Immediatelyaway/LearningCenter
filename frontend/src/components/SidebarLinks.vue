<script setup lang="ts">
import ActionMenu from './ActionMenu.vue'
import type { Component } from 'vue'
import type { RouteLocationRaw } from 'vue-router'

defineProps<{ label: string; items: { id?:string; label: string; to: RouteLocationRaw; icon?: Component; active?: boolean; detail?: string }[] }>()
defineEmits<{ navigate: [] }>()
</script>

<template>
  <nav class="side-links" :aria-label="label">
    <RouterLink v-for="item in items" :key="item.id ?? item.label" :to="item.to" custom v-slot="{ href, navigate }">
      <ActionMenu :label="item.label" :href="href">
      <a :href="href" class="side-link" :class="{ active:item.active }" :aria-current="item.active ? 'page' : undefined"
        :title="item.label" @click="navigate($event); $emit('navigate')">
        <component :is="item.icon" v-if="item.icon" :size="16" aria-hidden="true" />
        <span class="sidebar-link-copy"><span>{{ item.label }}</span><small v-if="item.detail">{{ item.detail }}</small></span>
      </a>
      </ActionMenu>
    </RouterLink>
  </nav>
</template>

<style scoped>
.sidebar-link-copy { display:grid; min-width:0; gap:1px; }
.sidebar-link-copy > span { overflow:hidden; text-overflow:ellipsis; white-space:nowrap; }
.sidebar-link-copy small { font-size:.74rem; color:var(--muted); }
</style>
