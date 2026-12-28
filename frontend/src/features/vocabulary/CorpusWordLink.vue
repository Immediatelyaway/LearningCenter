<script setup lang="ts">
const local=import.meta.env.MODE==='apple'
defineProps<{ term: string }>()
</script>

<template>
  <div v-if="!local" class="word-corpus-action">
    <RouterLink target="_blank" rel="noopener" class="bare-link" :to="{path:'/library',query:{search:'subtitle',q:term}}">在资料库字幕中查找</RouterLink>
  </div>
</template>

<style scoped>
.word-corpus-action { display:flex; justify-content:flex-end; margin-top:8px; }
.word-corpus-action .bare-link { padding:4px 0 4px 8px; font-size:.86rem; text-align:end; }
</style>
