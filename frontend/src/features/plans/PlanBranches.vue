<script setup lang="ts">
import { computed, ref } from 'vue'
import { timestamp } from '../../app/format'
import MediaGlyph from '../../components/MediaGlyph.vue'
import { ArrowUpRight, ChevronDown, ChevronRight } from 'lucide-vue-next'
import { directVideos, playbackPercent, type VideoDrag, type LearningPlan } from './plans'

const props=defineProps<{
  plan:LearningPlan
  back:string
  cancelled:boolean
  branches:Record<string, LearningPlan[]>
  today:string
  dropTarget?:string
  busy:boolean
}>()
const emit=defineEmits<{
  inspect:[plan:LearningPlan]
  dragVideo:[source:VideoDrag]
  completion:[videoId:string,completed:boolean]
}>()
const items=computed(()=>props.branches[props.plan.id] || [])
const videos=computed(()=>directVideos(props.plan,items.value))
const isCancelled=computed(()=>props.cancelled || props.plan.status==='CANCELLED')
const expanded=ref(new Set<string>())
// After a canvas drag, WebView may deliver a tap without a synthesized click.
let tap:Touch | undefined
function finishTap(event:TouchEvent,id:string) {
  const start=tap
  tap=undefined
  const end=event.changedTouches[0]
  if(!start || !end || event.touches.length || start.identifier!==end.identifier || !event.cancelable) return
  if(Math.hypot(start.clientX-end.clientX,start.clientY-end.clientY)>8) return
  event.preventDefault()
  toggle(id)
}
function toggle(id:string) {
  if (!expanded.value.delete(id)) expanded.value.add(id)
}
</script>

<template>
  <ul v-if="items.length" class="plan-tree">
    <li v-for="child in items" :key="child.id">
      <div class="branch-row" :class="{ receiving:dropTarget===child.id }"
        :data-drop-plan="!isCancelled && child.status!=='CANCELLED' && !busy ? child.id : undefined">
        <button v-if="child.videos.length || branches[child.id]?.length" class="branch-toggle" type="button"
          :aria-label="(expanded.has(child.id) ? '收起' : '展开')+child.title" :aria-expanded="expanded.has(child.id)"
          @touchstart="tap=$event.touches.length===1?$event.touches[0]:undefined" @touchcancel="tap=undefined"
          @touchend="finishTap($event,child.id)" @click="toggle(child.id)">
          <ChevronDown v-if="expanded.has(child.id)" :size="15" /><ChevronRight v-else :size="15" />
        </button>
        <button type="button" class="plan-child-link" :aria-label="'查看子计划：'+child.title" :disabled="busy"
          @click="$emit('inspect',child)">
          <span class="branch-copy">
            <strong>{{ child.title }}</strong>
            <small>
              <time :datetime="child.startDate">{{ child.startDate }}</time>
              <template v-if="child.startDate!==child.dueDate"> 至 <time :datetime="child.dueDate">{{ child.dueDate }}</time></template>
              <span v-if="child.videos.length"> · {{ child.videos.length }} 个视频</span>
              <span v-if="child.status==='PLANNED' && child.dueDate<today" class="overdue"> · 已逾期</span>
            </small>
          </span>
          <span v-if="child.status==='CANCELLED'" class="muted">已取消</span>
          <span v-else class="branch-progress" :class="{ done:child.status==='COMPLETED' }">
            <progress :aria-label="child.title+'学习进度'" :value="child.progressPercent" max="100" />
            <span>{{ child.progressPercent }}%</span>
          </span>
          <ChevronRight class="muted" :size="15" aria-hidden="true" />
        </button>
      </div>
      <PlanBranches v-if="expanded.has(child.id)" :plan="child" :branches="branches"
        :drop-target="dropTarget" :today="today" :busy="busy" :back="back" :cancelled="isCancelled"
        @inspect="emit('inspect',$event)" @drag-video="emit('dragVideo',$event)"
        @completion="(id,done)=>emit('completion',id,done)" />
    </li>
  </ul>
  <div v-if="items.length && videos.length" class="ungrouped">未分组 · {{ videos.length }}</div>
  <ul v-if="videos.length" class="plan-detail-videos">
    <li v-for="video in videos" :key="video.id" :class="{ done:video.completed }">
      <label class="video-check" :title="video.completed ? '取消完成' : '标为完成'">
        <input type="checkbox" :checked="video.completed" :disabled="isCancelled" :aria-disabled="busy || undefined"
          :aria-label="'完成视频：'+video.title" @click.prevent="!busy && emit('completion',video.id,!video.completed)" />
      </label>
      <component :is="video.available ? 'RouterLink' : 'span'" v-bind="video.available ? {target:'_blank',rel:'noopener',to:{path:'/study/'+video.id,query:{back}}} : {}"
        class="plan-video-row" draggable="false" @dragstart.prevent
        @pointerdown="!busy && !isCancelled && emit('dragVideo',{event:$event,planId:plan.id,videoId:video.id})" :title="video.title">
        <MediaGlyph class="drag-grip" :audio="video.mediaKind==='AUDIO'" :size="18" />
        <span class="video-copy">
          <span class="plan-video-title">{{ video.title }}</span>
          <span v-if="video.available" class="playback">
            <progress :aria-label="video.title+'播放进度'" :value="playbackPercent(video)" max="100" />
            <span>{{ timestamp(video.positionMs) }} / {{ video.durationMs ? timestamp(video.durationMs) : '––:––' }}</span>
          </span>
          <small v-else class="muted">不可用</small>
        </span>
        <ArrowUpRight v-if="video.available" :size="15" class="muted" aria-hidden="true" />
      </component>
    </li>
  </ul>
</template>

<style scoped>
.branch-row.receiving { background:var(--accent-wash); outline:2px dashed var(--accent); outline-offset:-2px; border-radius:9px; }
.plan-tree { list-style:none; margin:0; padding:0; min-width:0; }
.plan-tree > li { position:relative; padding-left:16px; min-width:0; }
.plan-tree > li::before,.branch-row::before { content:""; position:absolute; left:9px; border-left:1px solid var(--strong-border); pointer-events:none; }
.plan-tree > li:not(:last-child)::before { inset-block:0; }
.branch-row { display:flex; align-items:center; position:relative; margin-left:-16px; padding-left:32px; }
.branch-row::before { top:0; height:50%; width:14px; border-bottom:1px solid var(--strong-border); border-bottom-left-radius:5px; }
.branch-toggle { position:absolute; left:13px; background:var(--surface); display:grid; place-items:center; flex:none; width:22px; height:26px; border-radius:5px; color:var(--muted); }
.plan-child-link { display:flex; flex:1; min-width:0; align-items:center; text-align:start; padding:8px; border-radius:7px; gap:10px; }
.plan-child-link:hover,.branch-toggle:hover { background:var(--hover); }
.plan-child-link:disabled { opacity:1; }
.branch-copy { flex:1; display:grid; min-width:0; gap:3px; overflow-wrap:anywhere; }
.branch-copy strong { font-weight:600; font-size:.94rem; }
.branch-copy small { color:var(--muted); font-size:.79rem; font-variant-numeric:tabular-nums; }
.overdue { color:var(--danger); }
.branch-progress { display:flex; align-items:center; gap:8px; width:min(32%,152px); font-size:.84rem; font-variant-numeric:tabular-nums; color:var(--muted); }
.branch-progress span { min-width:4ch; text-align:end; }
.branch-progress progress { min-width:0; height:5px; }
.done { color:var(--success); --accent-fill:var(--success); }
@media(max-width:560px) {
  .plan-tree > li { padding-left:13px; }
  .branch-row { margin-left:-13px; padding-left:21px; }
  .plan-tree > li::before,.branch-row::before { left:4px; }
  .branch-row::before { width:9px; }
  .branch-toggle { left:6px; width:17px; }
  .plan-child-link { display:grid; grid-template-columns:minmax(0,1fr) 15px; gap:5px; padding-inline:5px; }
  .plan-child-link > svg { grid-area:1/2/3; }
  .branch-progress { width:100%; }
}
.plan-detail-videos { list-style:none; margin:0; padding:0; }
.plan-detail-videos li { display:flex; align-items:center; }
.plan-detail-videos li + li { border-top:1px solid var(--border); }
.video-check { align-self:stretch; display:grid; place-items:center; flex:none; width:31px; min-height:42px; cursor:pointer; }
.video-check input { width:16px; height:16px; margin:0; accent-color:var(--success); }
.video-check:has(input:is(:disabled,[aria-disabled='true'])) { cursor:not-allowed; }
.plan-video-row { display:flex; gap:8px; flex:1; align-items:center; min-width:0; padding:10px 6px; border-radius:7px; }
a.plan-video-row:hover { background:var(--hover); }
.video-copy { display:grid; flex:1; min-width:0; grid-template-columns:minmax(0,1fr); gap:4px; align-items:center; }
.plan-video-title { font-size:.91rem; font-weight:560; }
.playback { font-size:.79rem; gap:8px; }
.playback progress { min-width:0; flex:1; height:4px; }

.ungrouped { padding:12px 6px 5px; font-size:.85rem; color:var(--muted); font-weight:600; }
.plan-video-row { cursor:grab; touch-action:pan-y; user-select:none; -webkit-user-select:none; -webkit-touch-callout:none; }
.plan-video-row:active { cursor:grabbing; }
.plan-video-row :deep(svg) { flex:none; }
.plan-video-title { overflow:hidden; white-space:nowrap; text-overflow:ellipsis; }
.playback { display:flex; align-items:center; color:var(--muted); font-variant-numeric:tabular-nums; }
.drag-grip { touch-action:none; }
@media(pointer:coarse) {
  .drag-grip { padding:10px 6px; box-sizing:content-box; }
  .branch-toggle { width:28px; height:36px; left:0; }
}
</style>
