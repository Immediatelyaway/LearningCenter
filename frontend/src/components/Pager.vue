<script setup lang="ts">
import { ChevronLeft, ChevronRight } from 'lucide-vue-next'
import UiButton from './UiButton.vue'
const page = defineModel<number>({ required: true })
defineProps<{ total: number; size: number }>()
</script>

<template>
  <div v-if="total > size" class="pager">
    <span>共 {{ total }} 项</span>
    <UiButton variant="icon" title="上一页" aria-label="上一页" :disabled="page <= 1" @click="page--"><ChevronLeft :size="16" /></UiButton>
    <span>{{ page }} / {{ Math.ceil(total / size) }}</span>
    <UiButton variant="icon" title="下一页" aria-label="下一页" :disabled="page * size >= total" @click="page++"><ChevronRight :size="16" /></UiButton>
  </div>
</template>
