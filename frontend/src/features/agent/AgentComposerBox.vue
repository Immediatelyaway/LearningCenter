<script setup lang="ts">
import { onMounted, onUnmounted, ref, watch } from 'vue'
import { ArrowUp, Square } from 'lucide-vue-next'

const props=withDefaults(defineProps<{
  canSend?:boolean
  disabled?:boolean
  landing?:boolean
  canStop?:boolean
  placeholder:string
  inputLabel?:string
  submitLabel?:string
  maxLength?:number
}>(),{inputLabel:'聊天消息',submitLabel:'发送消息',maxLength:10000})
const draft=defineModel<string>({required:true})
const emit=defineEmits<{send:[];stop:[]}>()
const field=ref<HTMLTextAreaElement>()
function focus(example?:string){
  if(!field.value)return
  field.value.focus()
  const end=draft.value.length
  const start=example ? draft.value.lastIndexOf(example) : -1
  field.value.setSelectionRange(start<0 ? end : start,start<0 ? end : start+(example?.length ?? 0))
}
defineExpose({focus,isInput:(target:EventTarget|null)=>field.value===target})
function submit(){
  if(props.canSend && !props.disabled && !props.canStop)emit('send')
}
function key(event:KeyboardEvent){
  if(event.shiftKey || event.altKey || event.isComposing || event.keyCode===229)return
  event.preventDefault()
  submit()
}
function resize(){
  const el=field.value
  if(!el?.clientWidth)return
  el.style.height='auto'
  el.style.height=el.scrollHeight+'px'
}
let observer:ResizeObserver|undefined
onMounted(()=>{
  resize()
  if(!field.value || typeof ResizeObserver==='undefined')return
  // Dragging the document divider can change line wrapping without changing the draft.
  let width=field.value.clientWidth
  observer=new ResizeObserver(()=>{
    if(!field.value || width===field.value.clientWidth)return
    width=field.value.clientWidth
    resize()
  })
  observer.observe(field.value)
})
onUnmounted(()=>observer?.disconnect())
watch(draft,resize,{flush:'post'})
</script>

<template>
  <form class="agent-composer" :class="{'agent-composer-landing':landing}" @submit.prevent="submit">
    <slot name="context" />
    <textarea ref="field" v-model="draft" :disabled="disabled" :maxlength="maxLength" rows="1"
      :aria-label="inputLabel" :placeholder="placeholder" @keydown.enter="key" />
    <div class="agent-composer-tools">
      <slot name="tools" />
      <button v-if="canStop" type="button" class="composer-send" aria-label="停止等待" title="停止等待" @click="emit('stop')">
        <Square :size="14" fill="currentColor" aria-hidden="true" />
      </button>
      <button v-else type="submit" class="composer-send" :aria-label="submitLabel" :title="submitLabel" :disabled="!canSend || disabled">
        <ArrowUp :size="20" aria-hidden="true" />
      </button>
    </div>
  </form>
</template>

<style scoped>
.agent-composer { display:grid; grid-template-columns:minmax(0,1fr); min-width:0; gap:7px; padding:12px 12px 10px; border:1px solid var(--border); background:var(--surface); border-radius:16px; box-shadow:0 4px 16px #00000009; }
form.agent-composer > textarea { width:100%; min-width:0; min-height:44px; max-height:var(--composer-max-height,230px); resize:none; padding:4px 4px 8px; line-height:1.6; border:0; box-shadow:none; background:transparent; }
.agent-composer textarea:focus { outline:0; }
.agent-composer-landing { padding:14px 14px 11px; border-radius:20px; }
form.agent-composer-landing > textarea { min-height:60px; }
.agent-composer:focus-within { border-color:color-mix(in srgb,var(--accent-fill) 24%,var(--border)); }
.agent-composer-tools { display:flex; min-width:0; gap:4px; align-items:center; }
.composer-send { display:grid; flex:none; width:34px; height:34px; place-items:center; border-radius:50%; background:var(--accent-fill); color:var(--on-accent); }
.composer-send:disabled { color:var(--muted); background:var(--soft); opacity:.68; }
@media(max-width:560px) { .agent-composer-tools { flex-wrap:wrap; } }
</style>
