<script setup lang="ts">
import { computed, ref } from 'vue'
import { Check, Search, SlidersHorizontal } from 'lucide-vue-next'
import UiButton from '../../components/UiButton.vue'
import UiDialog from '../../components/UiDialog.vue'

type Option = { code: string; name: string; groupName?: string | null }
const props = defineProps<{ categories: Option[]; label: string; searchLabel?: string; emptyLabel?: string; defaultGroup?: string; disabled?: boolean }>()
const selected = defineModel<string[]>({ required:true })
const open = ref(false)
const search = ref('')
const draft = ref<string[]>([])
const groups = computed(() => {
  const result = new Map<string, Option[]>()
  const term = search.value.trim().toLowerCase()
  for (const item of props.categories) {
    if (term && ![item.name,item.code,item.groupName].some(value => value?.toLowerCase().includes(term))) continue
    const name = item.groupName || props.defaultGroup || '其他分类'
    const items = result.get(name) ?? []
    items.push(item)
    result.set(name, items)
  }
  return Array.from(result)
})
function initialize() {
  draft.value = [...selected.value]
  search.value = ''
}
function apply() {
  selected.value = [...draft.value]
  open.value = false
}
</script>

<template>
  <UiDialog v-model="open" :title="label" wide>
    <template #trigger><UiButton :aria-pressed="selected.length > 0" :disabled="disabled" @click="initialize"><SlidersHorizontal :size="15" /> {{ label }}<small v-if="selected.length">{{ selected.length }}</small></UiButton></template>
    <div class="picker">
      <label class="search-bar"><Search :size="16" /><input v-model="search" type="search" :aria-label="searchLabel || '搜索词表'" :placeholder="searchLabel || '搜索主题或词表…'" /></label>
      <div class="category-results dialog-scroll-region">
      <p v-if="!groups.length" class="muted">{{ search.trim() ? '没有匹配的选项' : (emptyLabel || '没有匹配的选项') }}</p>
      <div v-for="[group,items] in groups" :key="group">
        <h3>{{ group }}</h3>
        <div class="picker-options">
          <label v-for="item in items" :key="item.code" class="picker-option">
            <input v-model="draft" type="checkbox" :value="item.code" />
            <Check :size="13" aria-hidden="true" />
            {{ item.name }}
          </label>
        </div>
      </div>
      </div>
    </div>
    <div class="dialog-footer picker-footer">
      <UiButton variant="ghost" :disabled="!draft.length" @click="draft=[]">清空</UiButton>
      <UiButton variant="primary" @click="apply">应用筛选<span v-if="draft.length">（{{ draft.length }}）</span></UiButton>
    </div>
  </UiDialog>
</template>

<style scoped>
.picker { display:grid; gap:14px; }
.category-results { display:grid; align-content:start; gap:12px; padding:2px 4px; }
.picker h3 { margin-bottom:6px; font-size:.87rem; color:var(--muted); }
.picker-options { display:flex; flex-wrap:wrap; gap:6px; }
.picker-option { position:relative; display:flex; align-items:center; gap:5px; border-radius:7px; padding:5px 9px; border:1px solid var(--border); font-size:.85rem; cursor:pointer; }
.picker-option input { position:absolute; opacity:0; width:1px; height:1px; }
.picker-option svg { visibility:hidden; }
.picker-option:has(:checked) { background:var(--accent-wash); color:var(--accent-ink); border-color:var(--accent-fill); }
.picker-option:has(:checked) svg { visibility:visible; }
.picker-option:has(:focus-visible) { outline:2px solid var(--accent-fill); outline-offset:2px; }
</style>
