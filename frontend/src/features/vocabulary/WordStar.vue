<script setup lang="ts">
import { computed } from 'vue'
import { Star } from 'lucide-vue-next'

const props = defineProps<{ active?: boolean; busy?: boolean; word?: string }>()
defineEmits<{ toggle: [] }>()
const label = computed(() => {
  if (props.word) return (props.active ? '取消收藏 ' : '收藏 ') + props.word
  return props.active ? '取消收藏单词' : '收藏单词'
})
</script>

<template>
  <button class="word-star" type="button" :class="{ 'favorite-active':active }" :disabled="busy"
    :aria-pressed="!!active" :aria-label="label" :title="label" @click.stop="$emit('toggle')">
    <Star :size="17" :fill="active ? 'currentColor' : 'none'" aria-hidden="true" />
  </button>
</template>

<style scoped>
.word-star { display:inline-grid; place-items:center; width:34px; height:34px; flex:none; padding:0; border:0; background:none; color:var(--muted); border-radius:6px; }
.word-star.favorite-active { color:#916312; }
[data-theme="dark"] .word-star.favorite-active { color:#f3c85f; }
.word-star:hover:not(:disabled) { background:var(--hover); color:var(--accent-ink); }
.word-star:disabled { opacity:.55; cursor:wait; }
</style>
