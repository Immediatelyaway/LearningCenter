<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRouter } from 'vue-router'
import { Star, Trash2, ArrowUpRight } from 'lucide-vue-next'
import ActionMenu from '../../components/ActionMenu.vue'
import UiDialog from '../../components/UiDialog.vue'
import UiButton from '../../components/UiButton.vue'
import { useNotices } from '../../stores/notices'
import { bookmark, deleteRound, type RoundSummary } from './practiceRounds'

const props=defineProps<{record:RoundSummary}>()
const router=useRouter()
const notices=useNotices()
const confirming=ref(false)
const busy=ref(false)
const link=computed(()=>'/practice?round='+props.record.id)
async function apply(remove=false) {
  if (busy.value) return
  busy.value=true
  try {
    if (remove) await deleteRound(props.record.id)
    else await bookmark(props.record.id,0,!props.record.favorite)
    notices.show(remove ? '已删除自测' : props.record.favorite ? '已取消收藏' : '已收藏自测')
    confirming.value=false
  } catch(error) { notices.failed(error) }
  finally { busy.value=false }
}
const actions=computed(()=>[
  {label:'打开自测',icon:ArrowUpRight,run:()=>void router.push(link.value)},
  {label:props.record.favorite ? '取消收藏' : '收藏自测',icon:Star,disabled:busy.value,run:()=>void apply()},
  {label:'删除自测',icon:Trash2,danger:true,disabled:busy.value,run:()=>{confirming.value=true}},
])
</script>

<template>
  <ActionMenu :label="record.title" :href="link" :actions="actions">
    <slot :toggle="()=>apply()" :remove="()=>{confirming=true}" :busy="busy" />
  </ActionMenu>
  <UiDialog v-model="confirming" title="删除自测？" :busy="busy">
    <p class="delete-copy">将删除「{{ record.title }}」及本次答题记录和试题收藏。词库与收藏的台词不受影响。</p>
    <template #footer>
      <UiButton :disabled="busy" @click="confirming=false">取消</UiButton>
      <UiButton variant="danger" :disabled="busy" @click="apply(true)">确认删除</UiButton>
    </template>
  </UiDialog>
</template>

<style scoped>
.delete-copy { overflow-wrap:anywhere; }
</style>
