<script setup lang="ts">
import { computed, ref, useId } from 'vue'
import { ChevronDown } from 'lucide-vue-next'
const props=defineProps<{text:string}>()
const id=useId()
const expanded=ref(false)
const long=computed(()=>props.text.length>780 || props.text.split('\n').length>12)
</script>

<template>
  <article class="agent-user-message" aria-label="你的消息">
    <slot />
    <div v-if="text" class="agent-user-text">
      <p :id="id" :class="{'agent-user-truncated':long && !expanded}">{{ text }}</p>
      <button v-if="long" type="button" class="agent-read-more" :aria-expanded="expanded"
        :aria-controls="id" @click="expanded=!expanded">
        {{ expanded ? '收起' : '显示更多' }} <ChevronDown :size="15" aria-hidden="true" />
      </button>
    </div>
  </article>
</template>

<style scoped>
.agent-user-message { display:grid; grid-template-columns:minmax(0,1fr); justify-items:end; gap:8px; min-width:0; }
.agent-user-text { max-width:min(86%,640px); padding:11px 16px; margin:0; border-radius:16px; background:var(--accent-wash); line-height:1.68; white-space:pre-wrap; overflow-wrap:anywhere; }
.agent-user-text p { margin:0; }
.agent-user-truncated { max-height:17em; overflow:hidden; mask-image:linear-gradient(#000 86%,transparent); }
.agent-read-more { display:flex; align-items:center; gap:4px; margin-top:7px; font-size:.84rem; color:var(--accent-ink); }
.agent-read-more[aria-expanded="true"] svg { transform:rotate(180deg); }
</style>
