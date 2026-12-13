<script setup lang="ts">
import { computed, ref } from 'vue'
import { FolderOpen } from 'lucide-vue-next'
import UiButton from '../../components/UiButton.vue'
import UiDialog from '../../components/UiDialog.vue'
import type { PlanVideo } from './plans'

const props=defineProps<{ videos:PlanVideo[]; disabled?:boolean }>()
const selected=defineModel<string[]>({required:true})
const open=ref(false)
const draft=ref<string[]>([])
const search=ref('')
const filtered=computed(()=>props.videos.filter(video=>video.title.toLocaleLowerCase().includes(search.value.trim().toLocaleLowerCase())))

function start() {
  draft.value=[...selected.value]
  search.value=''
}
function apply() {
  selected.value=draft.value
  open.value=false
}
</script>

<template>
  <UiDialog v-model="open" title="选择视频" description="从父计划的视频中选择。">
    <template #trigger>
      <UiButton :disabled="disabled" @click="start"><FolderOpen :size="16" aria-hidden="true" /> 选择视频</UiButton>
    </template>
    <div class="form-stack">
      <input v-if="videos.length" v-model="search" type="search" aria-label="搜索父计划视频" placeholder="搜索父计划视频…" />
      <p v-if="!videos.length" class="muted">父计划暂无视频。</p>
      <p v-else-if="!filtered.length" class="muted">没有匹配的视频。</p>
      <ul v-else class="parent-video-list">
        <li v-for="video in filtered" :key="video.id">
          <label>
            <input v-model="draft" type="checkbox" :value="video.id" :disabled="!video.available && !selected.includes(video.id)" />
            <span>{{ video.title }}<small v-if="!video.available" class="muted"> · 不可用</small></span>
          </label>
        </li>
      </ul>
    </div>
    <template #footer>
      <UiButton @click="open=false">取消</UiButton>
      <UiButton variant="primary" @click="apply">确认选择</UiButton>
    </template>
  </UiDialog>
</template>

<style scoped>
.parent-video-list { list-style:none; margin:0; padding:0; }
.parent-video-list li + li { border-top:1px solid var(--border); }
.form-stack .parent-video-list label { display:flex; align-items:center; gap:9px; min-height:36px; padding:6px 2px; overflow-wrap:anywhere; }
.parent-video-list input { flex:none; width:16px; height:16px; margin:0; }
</style>
