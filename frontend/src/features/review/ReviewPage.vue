<script setup lang="ts">
import { computed, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ArrowRight, Check, Layers, Plus, Target } from 'lucide-vue-next'
import UiButton from '../../components/UiButton.vue'
import UiDialog from '../../components/UiDialog.vue'
import { useSession } from '../../stores/session'
import { useNotices } from '../../stores/notices'
import { dailyGoal, localTime, sources, type Source } from './review'
import { useDaily } from './useDaily'
import ReviewPicker from './ReviewPicker.vue'
import ReviewSession from './ReviewSession.vue'
import ReviewInsights from './ReviewInsights.vue'
import ReviewDeck from './ReviewDeck.vue'
import DailyPlan from './DailyPlan.vue'

const router = useRouter()
const route = useRoute()
const session = useSession()
const notices = useNotices()
const { overview, report, error, loading, refresh } = useDaily(true)
const picker = computed(() => sources.find(s=>s.value===route.query.add)?.value)
const goal = computed(()=>dailyGoal(session.preferences.preferences.reviewGoal))
const hasCards = computed(()=>!!(overview.value?.active || overview.value?.paused))
const editing = ref(false)
const managing = ref(false)
const pausedDeck = ref(false)
const historyDay = ref('')
function manage(paused=false, day='') {
  pausedDeck.value=paused
  historyDay.value=day
  managing.value=true
}
const saving = ref(false)
const draft = ref(goal.value)
const roundSize = ref(0)
const left = computed(()=>Math.max(0,goal.value-(overview.value?.distinctCards || 0)))
const batch = computed(()=>Math.min(20,overview.value?.due||0,left.value||20))
const nextTime = computed(()=>overview.value?.nextDueAt ? localTime(overview.value.nextDueAt) : '')
function choose(kind:Source='WORD') {
  void router.replace({path:'/review',query:{add:kind}})
}
function closePicker() {
  void router.replace('/review')
  void refresh()
}
async function setGoal() {
  if (saving.value || !Number.isInteger(draft.value) || draft.value<1 || draft.value>200) return
  saving.value=true
  try {
    await session.save({preferences:{reviewGoal:draft.value}})
    editing.value=false
  } catch (e) { notices.failed(e) }
  finally { saving.value=false }
}
</script>
<template>
  <div class="page review-page">
    <ReviewSession v-if="roundSize" :limit="roundSize" @close="roundSize=0; refresh()" @updated="refresh" />
    <template v-else>
      <div class="page-heading">
        <h1>今日复习</h1>
        <div v-if="hasCards" class="review-actions">
          <UiButton variant="ghost" @click="manage()"><Layers :size="16" /> 卡片管理</UiButton>
          <UiButton @click="choose()"><Plus :size="16" /> 从收藏加入</UiButton>
        </div>
      </div>
      <div v-if="error" role="alert" class="error-text">{{ error }} <UiButton size="small" @click="refresh">重新加载</UiButton></div>
      <p v-if="loading && !overview" role="status" class="muted">正在读取复习安排…</p>
      <template v-if="overview && report">
        <section class="today">
          <div class="summary">
            <div class="goal-row">
              <span>今日已复习 <b>{{ overview.distinctCards }}</b> / {{ goal }} 张</span>
              <UiButton variant="ghost" size="small" @click="draft=goal; editing=true"><Target :size="15" /> 调整目标</UiButton>
            </div>
            <progress aria-label="每日复习目标" :value="Math.min(goal,overview.distinctCards)" :max="goal" />
            <h2 v-if="overview.due">{{ left ? '现在可复习 '+overview.due+' 张' : '今日目标已完成' }}</h2>
            <h2 v-else-if="!hasCards">从第一张复习卡开始</h2>
            <h2 v-else>{{ !left?'今日目标已完成':overview.active?'已复习完到期卡片':'所有卡片已暂停' }}</h2>
            <p v-if="overview.due">{{ !left ? '还有 '+overview.due+' 张到期，可以继续，也可以先休息。' :
              '优先复习到期的旧卡。每张卡按你的评分安排下一次练习。' }}</p>
            <p v-else-if="nextTime">下次复习在 {{ nextTime }}，也可以再加入一些新卡片。</p>
            <p v-else-if="overview.paused">恢复卡片后会沿用之前的复习进度。</p>
            <p v-else>选单词、短语或台词，先回想，再翻卡。映语会根据评分安排下次复习。</p>
          </div>
          <div class="review-cta">
            <UiButton v-if="overview.due" variant="primary" :disabled="!!error" @click="roundSize=batch">
              {{ left ? '开始复习' : '再练一轮' }} · {{ batch }} 张 <ArrowRight :size="16" />
            </UiButton>
            <UiButton v-else-if="overview.paused && !overview.active" variant="primary" @click="manage(true)">管理已暂停的卡片</UiButton>
            <UiButton v-else variant="primary" @click="choose()">{{ overview.active?'添加新卡':'从收藏加入' }} <ArrowRight :size="16" /></UiButton>
            <small v-if="overview.answered"><Check :size="14" /> 今天共评分 {{ overview.answered }} 次</small>
          </div>
        </section>
        <div class="review-grid" :class="{ 'first-review':!hasCards }">
          <ReviewInsights :report="report" @history="manage(false,$event)" />
          <div class="review-next">
            <DailyPlan :date="overview.date" :due="overview.due" @review="roundSize=batch" />
            <div v-if="hasCards" class="status-counts">
              <button @click="manage()">复习中 <b>{{ overview.active }} 张</b></button>
              <button @click="manage(true)">已暂停 <b>{{ overview.paused }} 张</b></button>
            </div>
          </div>
        </div>
      </template>
    </template>
    <ReviewPicker v-if="picker" :initial="picker" @saved="closePicker" @close="closePicker" />
    <UiDialog v-model="managing" title="卡片管理" size="lg">
      <ReviewDeck v-if="managing" :paused="pausedDeck" :initial-day="historyDay" @updated="refresh" />
    </UiDialog>
    <UiDialog v-model="editing" title="每日复习目标" size="sm" :busy="saving"
      description="同一张卡每天只计一次。达到目标后仍可以继续复习。">
      <form id="daily-goal" class="form-stack" @submit.prevent="setGoal">
        <div class="goal-options">
          <UiButton v-for="n in [5,10,20,30]" :key="n" :variant="draft===n?'primary':'default'" @click="draft=n">{{ n }} 张</UiButton>
        </div>
        <label>每天复习几张卡？<input v-model.number="draft" type="number" min="1" max="200" step="1" required /></label>
      </form>
      <template #footer>
        <UiButton :disabled="saving" @click="editing=false">取消</UiButton>
        <UiButton type="submit" form="daily-goal" variant="primary" :disabled="saving">保存目标</UiButton>
      </template>
    </UiDialog>
  </div>
</template>
<style scoped>
.review-page { max-width:1220px }
.review-actions,.goal-options,.goal-row { display:flex; gap:8px; flex-wrap:wrap; align-items:center }
.review-actions { margin-left:-8px }
.today { border-radius:16px; background:var(--soft); display:flex; align-items:center; justify-content:space-between; padding:clamp(18px,3vw,36px); gap:24px; flex-wrap:wrap }
.summary { flex:1 1 370px; min-width:0 }
.goal-row { color:var(--muted); font-size:.9rem; justify-content:space-between; max-width:390px }
.goal-row b { color:var(--text); font-size:1.05rem }
progress { display:block; width:min(100%,390px); height:6px; margin:10px 0 24px; accent-color:var(--accent-fill); appearance:none; border:0; border-radius:5px; overflow:hidden }
progress::-webkit-progress-bar { background:var(--border) }
progress::-webkit-progress-value { background:var(--accent-fill); border-radius:5px }
h2 { font-size:1.34rem; line-height:1.5; text-wrap:balance }
.summary p { margin-top:7px; color:var(--muted); font-size:.94rem; line-height:1.65; text-wrap:pretty }
.review-cta { display:grid; justify-items:center; gap:12px }
.review-cta .ui-button { min-height:44px; padding-inline:22px }
.review-cta small { display:flex; gap:4px; align-items:center; color:var(--muted) }
.review-grid { display:grid; grid-template-columns:minmax(0,1.6fr) minmax(280px,1fr); margin-top:34px; gap:clamp(24px,4vw,54px) }
.review-next { border-left:1px solid var(--border); padding-left:clamp(18px,3vw,32px) }
.review-next h2 { font-size:1.02rem }
.status-counts { margin:18px 0 }
.status-counts button { display:flex; justify-content:space-between; width:100%; padding:12px 0; border:0; border-bottom:1px solid var(--border); color:var(--text); background:none; cursor:pointer }
@media(max-width:1100px){ .review-grid { grid-template-columns:1fr } .review-next { border-left:0; border-top:1px solid var(--border); padding:20px 0 0 } }
@media(max-width:1100px) {
  .first-review .review-next { order:-1; border-top:0; border-bottom:1px solid var(--border); padding:0 0 22px }
}
@media(max-width:600px){ .review-cta { width:100% } .review-cta .ui-button { width:100% } .goal-row .ui-button { padding-inline:0 } }
</style>
