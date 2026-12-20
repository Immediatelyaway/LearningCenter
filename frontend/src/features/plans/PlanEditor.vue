<script setup lang="ts">
import UiButton from '../../components/UiButton.vue'
import type { LearningPlan, PlanInput } from './plans'
import LibraryVideoPicker from '../library/LibraryVideoPicker.vue'
import PlanMap from './PlanMap.vue'
import PlanVideoPicker from './PlanVideoPicker.vue'
const draft=defineModel<PlanInput>({required:true})
defineProps<{
  parent?:LearningPlan; saving:boolean; datesOutOfOrder:boolean; editError:string
  mapVideos:{id:string;title:string}[]; inline?:boolean
}>()
const emit=defineEmits<{save:[];cancel:[];named:[id:string,title:string]}>()
</script>
<template>
  <form class="form-stack" @submit.prevent="emit('save')">
    <p v-if="parent" class="muted plan-context">父计划 · {{ parent.title }}</p>
    <label>计划名称<input v-model="draft.title" :autofocus="inline" maxlength="160" required :disabled="saving" /></label>
    <div class="plan-date-fields">
      <label>开始日期<input v-model="draft.startDate" type="date" min="1000-01-01" max="9999-12-31" required :disabled="saving" /></label>
      <label>截止日期<input v-model="draft.dueDate" type="date" :min="draft.startDate || '1000-01-01'" max="9999-12-31" required :disabled="saving" /></label>
    </div>
    <p v-if="datesOutOfOrder" class="error-text" role="alert">开始日期须早于或等于截止日期。</p>
    <label>备注<textarea v-model="draft.notes" maxlength="4000" rows="3" :disabled="saving" /></label>
    <div class="plan-picker">
      <PlanVideoPicker v-if="parent" v-model="draft.videoIds" :videos="parent.videos" :disabled="saving" />
      <LibraryVideoPicker v-else @named="(id,title)=>emit('named',id,title)" v-model="draft.videoIds" :disabled="saving" description="可以跨文件夹多选视频。" apply-label="确认选择" />
      <small v-if="draft.videoIds.length>300" class="error-text" role="alert">一个计划最多可关联 300 个视频。</small>
      <small v-else class="muted">{{ draft.videoIds.length ? '已选 '+draft.videoIds.length+' 个视频' : '可选' }}</small>
    </div>
    <PlanMap v-if="!inline" :videos="mapVideos" :edges="draft.dependencies||[]" editable :disabled="saving" @change="draft.dependencies=$event"/>
    <p v-if="editError" class="error-text" role="alert">{{ editError }}</p>
    <div class="dialog-footer">
      <UiButton :disabled="saving" @click="emit('cancel')">取消</UiButton>
      <UiButton type="submit" variant="primary" :disabled="saving || datesOutOfOrder || draft.videoIds.length>300 || !draft.title.trim()">{{ saving ? '正在保存…' : '保存计划' }}</UiButton>
    </div>
  </form>

</template>
<style scoped>
.plan-date-fields { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:10px; }
.plan-date-fields :is(label,input) { min-width:0; width:100%; }
.plan-picker { display:flex; gap:8px; align-items:center; flex-wrap:wrap; }

.plan-context { overflow-wrap:anywhere; }
.form-stack { min-width:0; }
</style>
