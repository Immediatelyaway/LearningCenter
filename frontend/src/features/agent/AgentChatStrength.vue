<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { PopoverContent, PopoverPortal, PopoverRoot, PopoverTrigger } from 'reka-ui'
import { Check, ChevronLeft, ChevronRight, RotateCcw, Zap } from 'lucide-vue-next'
import AgentOptions from './AgentOptions.vue'
import type { AgentModel, ChatStrength } from './agentChat'

const props = defineProps<{ models: AgentModel[]; disabled?: boolean; clearable?: boolean; modal?: boolean }>()
const strength = defineModel<ChatStrength>({ required:true })
const modelId = defineModel<string>('modelId', { required:true })
const levels = [
  {value:'FAST',label:'极速',captions:'本地视频优先听写，省去画面校对。'},
  {value:'BALANCED',label:'均衡',captions:'本地听写时尝试每秒采样 2 次，核对英文对白。'},
  {value:'PRECISE',label:'精细',captions:'本地听写时尝试每秒采样 4 次，交叉核对文字和换句时间。'},
] as const
const windows = import.meta.env.VITE_DESKTOP_EDITION && /Windows/i.test(navigator.userAgent)
const open = ref(false)
const picking = ref(false)
const trigger = ref<InstanceType<typeof PopoverTrigger>>()
const portalTarget = ref<HTMLElement | string>('body')
const modelButton = ref<HTMLButtonElement>()
const modelList = ref<HTMLElement>()
const modelConfig = ref<HTMLElement>()
const index = computed(()=>Math.max(0,levels.findIndex(level=>level.value===strength.value)))
const current = computed(()=>levels[index.value])
const model = computed(()=>props.models.find(item=>item.id===modelId.value))
const label = computed(()=>model.value?.label || (modelId.value ? '当前模型不可用' : '选择模型'))
watch(open,value=>{
  if (!value) { picking.value=false; return }
  const fullscreen = document.fullscreenElement
  portalTarget.value = fullscreen instanceof HTMLElement && fullscreen.contains(trigger.value?.$el) ? fullscreen : 'body'
}, {flush:'sync'})

function showModels() {
  picking.value=true
  void nextTick(()=>{
    const list = modelList.value
    const choice = list?.querySelector<HTMLButtonElement>('[aria-selected="true"]')
      ?? list?.querySelector<HTMLButtonElement>('button')
      ?? modelConfig.value?.querySelector('a')
    choice?.focus()
  })
}
function back() {
  picking.value=false
  void nextTick(()=>modelButton.value?.focus())
}
function choose(id: string) {
  modelId.value=id
  back()
}
function move(event: KeyboardEvent) {
  if (event.key!=='ArrowDown' && event.key!=='ArrowUp' && event.key!=='Home' && event.key!=='End') return
  const choices = [...(modelList.value?.querySelectorAll<HTMLElement>('button,a') ?? [])]
  if (!choices.length) return
  event.preventDefault()
  const index=choices.indexOf(document.activeElement as HTMLElement)
  const target=event.key==='Home' ? 0 : event.key==='End' ? choices.length-1 :
    Math.max(0,Math.min(choices.length-1,index+(event.key==='ArrowDown' ? 1 : -1)))
  choices[target].focus()
}
</script>

<template>
  <PopoverRoot v-model:open="open" :modal="modal">
    <PopoverTrigger ref="trigger" class="chat-strength-trigger" :disabled="disabled"
      :aria-label="modelId ? '思考强度：'+current.label : '选择模型'" :aria-description="modelId ? label : '也可设置思考强度'">
      <Zap :size="15" aria-hidden="true" /><span class="model-pill">{{ label }}</span>
      <span class="strength-pill">{{ current.label }}</span>
    </PopoverTrigger>
    <PopoverPortal :to="portalTarget">
      <PopoverContent class="chat-strength-panel" side="top" align="end" :side-offset="10" :collision-padding="12"
        @escape-key-down="event=>{ if (picking) { event.preventDefault(); back() } }">
        <template v-if="!picking">
          <div class="chat-strength-heading">
            <Zap class="strength-icon" :size="18" aria-hidden="true" />
            <button ref="modelButton" class="chat-model-button" type="button" aria-label="选择基座模型"
              aria-haspopup="listbox" :disabled="disabled" @click="showModels">
              <strong>{{ current.label }}</strong>
              <span>{{ label }} <ChevronRight :size="14" aria-hidden="true" /></span>
            </button>
            <button class="icon-button" type="button" aria-label="重置思考强度" title="重置为均衡"
              :disabled="disabled || strength==='BALANCED'" @click="strength='BALANCED'"><RotateCcw :size="16" /></button>
          </div>
          <div class="chat-strength-range" :style="{'--strength-position':index*50+'%'}">
            <div class="chat-strength-track" aria-hidden="true"><span /></div>
            <span class="chat-strength-thumb-path" aria-hidden="true"><span /></span>
            <input type="range" min="0" max="2" step="1" :value="index" aria-label="思考强度" :disabled="disabled"
              :aria-valuetext="current.label" @input="strength=levels[($event.target as HTMLInputElement).valueAsNumber].value" />
          </div>
          <p v-if="windows" class="caption-hint muted">{{ current.captions }}<template v-if="strength!=='FAST'"> 自动定位画面中的英文字幕。需 Windows 英文 OCR，未找到可靠字幕时沿用听写结果。</template></p>
          <AgentOptions v-if="model && clearable" :key="modelId" :model="modelId" />
        </template>
        <template v-else>
          <div class="chat-model-heading">
            <button type="button" class="icon-button" aria-label="返回思考强度" @click="back"><ChevronLeft :size="17" /></button>
            <span>选择模型</span>
          </div>
          <div ref="modelList" class="chat-model-list" role="listbox" aria-label="可用模型" @keydown="move">
            <button v-for="item in models" :key="item.id" type="button" role="option" :aria-selected="modelId===item.id" @click="choose(item.id)">
              <span>{{ item.label }}<small v-if="item.vision">支持视觉输入</small></span>
              <Check v-if="modelId===item.id" :size="17" aria-hidden="true" />
            </button>
          </div>
          <div v-if="!models.length" ref="modelConfig"><RouterLink target="_blank" rel="noopener" class="chat-model-config" to="/settings/ai?view=provider">前往设置添加模型</RouterLink></div>
          <button v-if="clearable && modelId" class="chat-model-clear" type="button" @click="choose('')">清除模型选择</button>
        </template>
      </PopoverContent>
    </PopoverPortal>
  </PopoverRoot>
</template>

<style scoped>
.chat-strength-trigger { display:inline-flex; min-width:0; max-width:min(290px,47vw); gap:6px; align-items:center; padding:5px 10px; min-height:32px; border-radius:18px; background:var(--soft); font-size:.86rem; }
.chat-strength-trigger:is(:hover,[data-state="open"]) { background:var(--hover); }
.chat-strength-trigger:disabled { opacity:.58; }
.chat-strength-trigger svg,.strength-pill { flex:none; }
.model-pill { min-width:0; overflow:hidden; text-overflow:ellipsis; white-space:nowrap; }
.strength-pill,.strength-icon { color:var(--accent-ink); }
.strength-icon { margin:6px 0 0 2px; }
:global(.chat-strength-panel) { z-index:70; max-height:min(88dvh,var(--reka-popover-content-available-height,88dvh)); overflow-y:auto; pointer-events:auto; width:min(320px,calc(100vw - 24px)); color:var(--text); background:var(--surface); border:1px solid var(--border); border-radius:20px; padding:10px 14px 14px; box-shadow:0 8px 30px #0003; }
.chat-strength-heading { display:grid; grid-template-columns:32px minmax(0,1fr) 32px; gap:2px; justify-items:center; align-items:start; }
.chat-model-button { display:grid; justify-items:center; width:max-content; max-width:100%; min-width:0; gap:2px; padding:5px 11px; border-radius:11px; }
.chat-model-button:is(:hover,:focus-visible) { background:var(--hover); }
.chat-model-button strong { color:var(--accent-ink); font-size:1.05rem; font-weight:650; }
.chat-model-button span { max-width:100%; min-width:0; overflow:hidden; white-space:nowrap; text-overflow:ellipsis; color:var(--muted); font-size:.86rem; }
.chat-model-button span svg { display:inline; vertical-align:middle; }
.chat-strength-heading button:disabled { opacity:.45; }
.caption-hint { font-size:.8rem; line-height:1.5; margin:6px 3px 2px; }
.chat-strength-range { position:relative; height:36px; margin-top:8px; }
.chat-strength-track { position:absolute; inset:5px 0; overflow:hidden; border-radius:18px; background:var(--soft); box-shadow:inset 0 0 0 1px var(--border); }
.chat-strength-track > span { position:relative; display:block; height:100%; width:calc(var(--strength-position) * .93 + 7%); border-radius:inherit; background:linear-gradient(110deg,color-mix(in srgb,var(--accent-fill) 79%,black),var(--accent-fill) 55%,color-mix(in srgb,var(--accent-fill) 70%,white)); transition:width 320ms cubic-bezier(.22,.7,.3,1); }
.chat-strength-track > span::after { content:""; position:absolute; inset:0; background:radial-gradient(circle at 12% 24%,#fff9 0 1px,transparent 2px),radial-gradient(circle at 23% 81%,#fff6 0 1px,transparent 2px),radial-gradient(circle at 36% 44%,#fff9 0 1px,transparent 2px),radial-gradient(circle at 57% 71%,#fff8 0 1px,transparent 2px),radial-gradient(circle at 72% 32%,#fff8 0 1px,transparent 2px),radial-gradient(circle at 89% 74%,#fff7 0 1px,transparent 2px); }
.chat-strength-thumb-path { position:absolute; inset:0 15px; pointer-events:none; }
.chat-strength-thumb-path > span { position:absolute; top:50%; left:var(--strength-position); width:30px; height:30px; border:1px solid #0002; border-radius:50%; transform:translate(-50%,-50%); background:#fff; box-shadow:0 1px 4px #0003; transition:left 320ms cubic-bezier(.22,.7,.3,1); }
.chat-strength-range input { position:absolute; inset:0; appearance:none; width:100%; height:100%; min-height:0; margin:0; opacity:0; }
.chat-strength-range:has(input:focus-visible) { outline:2px solid var(--accent-fill); border-radius:18px; }
.chat-strength-range input::-webkit-slider-thumb { appearance:none; width:30px; height:30px; }
.chat-strength-range input::-moz-range-thumb { width:30px; height:30px; }
.chat-model-heading { display:flex; align-items:center; gap:4px; margin-bottom:4px; font-size:.86rem; color:var(--muted); }
.chat-model-list { display:grid; max-height:min(48dvh,330px); overflow:auto; }
.chat-model-list button,.chat-model-config,.chat-model-clear { display:flex; justify-content:space-between; gap:8px; align-items:center; text-align:left; width:100%; padding:9px 10px; border-radius:10px; overflow-wrap:anywhere; }
.chat-model-list button:is(:hover,[aria-selected="true"]) { background:var(--hover); }
.chat-model-clear { color:var(--muted); }
.chat-model-clear:hover { background:var(--hover); }
.chat-model-list svg { flex:none; color:var(--accent-ink); }
.chat-model-list small { display:block; font-size:.76rem; color:var(--muted); }
.chat-model-config { color:var(--accent-ink); }
@media (prefers-reduced-motion:reduce) { .chat-strength-track > span,.chat-strength-thumb-path > span { transition:none; } }
</style>
