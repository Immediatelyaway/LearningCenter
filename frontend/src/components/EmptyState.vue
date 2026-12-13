<script setup lang="ts">
import type { Component } from 'vue'
defineProps<{ icon: Component; title: string; message?: string }>()
</script>

<template>
  <div class="empty-state">
    <div class="empty-icon"><component :is="icon" :size="24" :stroke-width="1.65" /></div>
    <h2>{{ title }}</h2>
    <p v-if="message">{{ message }}</p>
    <slot />
  </div>
</template>
