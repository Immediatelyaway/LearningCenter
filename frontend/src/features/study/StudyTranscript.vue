<script setup lang="ts">
import { nextTick, ref, watch } from 'vue'
import { Captions, Crosshair, Download, ScanLine } from 'lucide-vue-next'
import { timestamp } from '../../app/format'
import type { Segment } from '../../types/model'
import EmptyState from '../../components/EmptyState.vue'
import UiSelect from '../../components/UiSelect.vue'
import UiButton from '../../components/UiButton.vue'
import StudyWordLine from './StudyWordLine.vue'
import { scrollCueToTop } from './timeline'

type Cue = Segment & { ownerTrackId: string }
const props = defineProps<{
  rows: Cue[]
  activeId?: string
  loading: boolean
  canExport: boolean
  savedTerms: (row: Cue) => ReadonlySet<string> | undefined
}>()
const display = defineModel<string>('display', { required:true })
const emit = defineEmits<{
  seek: [row: Cue]
  lookup: [word: string, row: Cue, event: MouseEvent]
  export: []
}>()
const follow = ref(true)
const viewport = ref<HTMLElement>()

function jumpToCurrent() {
  const page = viewport.value
  const active = page?.querySelector<HTMLElement>('[data-current="true"]')
  if (!page || !active) return
  scrollCueToTop(page, active)
}
function seekParagraph(row: Cue, event: MouseEvent) {
  if ((event.target as Element)?.closest('button,a') || window.getSelection()?.type==='Range') return
  emit('seek',row)
}
watch(() => props.activeId, () => { if (follow.value) void nextTick(jumpToCurrent) })
void nextTick(jumpToCurrent)
</script>

<template>
  <section class="study-transcript" aria-label="视频文字稿">
    <div class="transcript-actions">
      <slot name="mode"/>
      <div class="transcript-tools">
        <UiButton variant="icon" aria-label="自动跟随文字稿" title="自动跟随文字稿" :aria-pressed="follow"
          @click="follow=!follow; follow && jumpToCurrent()"><ScanLine :size="17" /></UiButton>
        <UiButton variant="icon" aria-label="回到当前台词" title="回到当前台词" :disabled="!activeId"
          @click="jumpToCurrent"><Crosshair :size="17" /></UiButton>
        <UiSelect v-model="display" aria-label="文字稿字幕语言"><option value="BILINGUAL">双语</option><option value="LEARNING">原文</option><option value="NATIVE">译文</option></UiSelect>
      </div>
      <UiButton variant="icon" aria-label="导出" title="导出" :disabled="!canExport" @click="emit('export')"><Download :size="16" /></UiButton>
    </div>
    <div ref="viewport" class="transcript-viewport">
      <p v-if="loading && !rows.length" class="muted transcript-loading">正在读取文字稿…</p>
      <EmptyState v-else-if="!rows.length" :icon="Captions" title="暂无文字稿" message="字幕就绪后会显示在这里。" />
      <article v-else class="transcript-document">
        <div v-for="row in rows" :key="row.resourceId" class="transcript-paragraph" :data-current="row.resourceId===activeId"
          role="group" :aria-label="'定位到 '+timestamp(row.startMs)" :aria-current="row.resourceId===activeId ? 'true' : undefined"
          tabindex="0" @click="seekParagraph(row,$event)" @keydown.enter.self.prevent="emit('seek',row)"
          @keydown.space.self.prevent="emit('seek',row)">
          <div class="transcript-text">
              <p v-if="display!=='NATIVE' && row.learningText">
                <StudyWordLine :text="row.learningText" :saved="savedTerms(row)"
                  @lookup="(word,event)=>emit('lookup',word,row,event)" />
              </p>
              <p v-if="display!=='LEARNING' && row.nativeText" :class="{ muted:display!=='NATIVE' }" class="transcript-translation">{{ row.nativeText }}</p>
          </div>
        </div>
      </article>
      <div data-scroll-room aria-hidden="true" />
    </div>
  </section>
</template>

<style scoped>
.study-transcript { height:100%; display:flex; flex-direction:column; min-height:0; }
.transcript-actions,.transcript-tools { display:flex; align-items:center; gap:4px; }
.transcript-actions { flex-wrap:wrap; justify-content:space-between; padding:7px 12px; border-bottom:1px solid var(--border); }
.transcript-tools [aria-pressed="true"] { color:var(--accent-ink); background:var(--accent-wash); }
.transcript-viewport { overflow:auto; min-height:0; flex:1; overscroll-behavior:contain; overflow-anchor:none; }
.transcript-loading { padding:18px; }
.transcript-document { width:100%; padding:10px clamp(12px,1.6vw,22px) 22px; }
.transcript-paragraph { padding:9px 8px; border-radius:6px; cursor:pointer; }
.transcript-paragraph:hover { background:var(--hover); }
.transcript-paragraph[data-current="true"] { background:var(--accent-wash); }
.transcript-text { line-height:1.65; font-size:var(--caption-size); }
.transcript-translation { white-space:pre-wrap; font-size:.91em; margin-top:3px; overflow-wrap:anywhere; }
</style>
