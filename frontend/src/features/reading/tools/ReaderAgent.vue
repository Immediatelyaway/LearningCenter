<script setup lang="ts">
import { copyText } from '../../../app/copyText'
import { computed, nextTick, onUnmounted, ref, watch } from 'vue'
import { ArrowUpRight, BookOpen, Check, Copy, MessageSquarePlus, NotebookPen, Sparkles, TextQuote, X } from 'lucide-vue-next'
import { api, errorText } from '../../../api/http'
import UiButton from '../../../components/UiButton.vue'
import UiSelect from '../../../components/UiSelect.vue'
import { useSession } from '../../../stores/session'
import { useNotices } from '../../../stores/notices'
import type { AgentModel } from '../../agent/agentChat'
import AgentComposerBox from '../../agent/AgentComposerBox.vue'
import AgentUserMessage from '../../agent/AgentUserMessage.vue'
import AgentProgress from '../../agent/AgentProgress.vue'
import AgentMarkdown from '../../agent/AgentMarkdown.vue'
import { chunks, newNote } from './documentTools'
import type { Passage, ReadingBlock, ReadingNote } from './types'

const props=defineProps<{
  documentId:string; title:string; selection:Passage|null; blocks:ReadingBlock[]
  models:AgentModel[]; loadingModels:boolean
}>()
const emit=defineEmits<{save:[ReadingNote];jump:[number,string?,number?]}>()
type Action='SUMMARY'|'ANNOTATE'|'ASK'
type Turn={request:string;response:string;passage?:Passage;model?:string;saved?:boolean}
const session=useSession()
const notices=useNotices()
const model=ref('')
const defaultLabel=computed(()=>props.models.find(item=>item.id===session.preferences.preferences.agentModelId)?.label || '默认智能体模型')
const wholeText=computed(()=>props.blocks.map(block=>block.text).join('\n\n'))
const whole=ref(false)
const scope=computed(()=>!whole.value && props.selection?.text ? props.selection : undefined)
const question=ref('')
const turns=ref<Turn[]>([])
const pending=ref<Turn>()
const busy=computed(()=>!!pending.value)
const displayedTurns=computed(()=>pending.value?[...turns.value,pending.value]:turns.value)
const status=ref('')
const error=ref('')
const thread=ref<HTMLElement>()
const composer=ref<InstanceType<typeof AgentComposerBox>>()
let request:AbortController|undefined
watch(()=>props.selection,()=>{ whole.value=false })
function save(turn:Turn) {
  if (turn.saved) return
  emit('save',newNote(turn.response,turn.passage))
  turn.saved=true
}
async function copy(turn:Turn) {
  try { await copyText(turn.response);notices.show('已复制回答') }
  catch { notices.show('无法访问剪贴板，请选择回答文字复制。',true) }
}
async function bottom() {
  await nextTick()
  if (thread.value) thread.value.scrollTop=thread.value.scrollHeight
}

async function send(action:Action) {
  if (busy.value) return
  const passage=scope.value ? {...scope.value} : undefined
  const text=passage?.text || wholeText.value
  if (!text.trim()) {error.value='请先输入正文或选中文字。';return}
  const prompt=action==='SUMMARY' ? (passage ? '总结选段' : '总结全文') : action==='ANNOTATE' ? '批注选段' : question.value.trim()
  if (!prompt) {composer.value?.focus();return}
  if (action==='ANNOTATE' && !passage) {error.value='请先选中要批注的原文。';return}
  const next=request=new AbortController()
  const modelId=model.value||undefined
  // Keep a short follow-up in the same model and scope. No other documents or notes enter the prompt.
  const last=turns.value.at(-1)
  let followUp=prompt
  if (action==='ASK' && last && last.model===modelId && last.passage?.text===passage?.text && prompt.length<1550) {
    const context=(last.request.slice(0,180)+'\n'+last.response).slice(0,Math.min(1100,1950-prompt.length))
    followUp='上轮问答摘录\n'+context+'\n\n本次提问\n'+prompt
  }
  const ask=async (source:string)=>{
    const result=await api<{text:string}>('/documents/'+props.documentId+'/assist',{
      method:'POST',body:{action,text:source,question:action==='ASK'?followUp:undefined,modelId},signal:next.signal,
    })
    next.signal.throwIfAborted()
    if (!result.text?.trim()) throw new Error('智能体未返回可用内容，请重试。')
    return result.text
  }
  pending.value={request:prompt,passage,model:modelId,response:''}
  error.value=''
  status.value=passage?'正在阅读选段…':'正在阅读文档…'
  if (action==='ASK') question.value=''
  void bottom()
  try {
    let context=text
    if (text.length>120_000) {
      const parts=chunks(text,115_000).filter(part=>part.trim())
      const notes=[]
      for (let i=0;i<parts.length;i++) {
        status.value='分段阅读中 · '+(i+1)+' / '+parts.length
        notes.push(await ask(parts[i]))
      }
      context=notes.join('\n\n')
      if (context.length>120_000) throw new Error('文档过长，请选择章节后重试。')
      status.value='正在整理全部段落…'
    }
    const response=await ask(context)
    turns.value.push({...pending.value,response})
    pending.value=undefined
    await nextTick()
    thread.value?.querySelector('.turn:last-of-type .agent-reply')?.scrollIntoView({block:'nearest'})
  } catch(err) {
    pending.value=undefined
    if (action==='ASK' && !question.value) question.value=prompt
    if (!next.signal.aborted) error.value=errorText(err)
    void bottom()
  }
}
onUnmounted(()=>request?.abort())
defineExpose({annotate:()=>send('ANNOTATE')})
</script>

<template>
  <section class="document-agent">
    <div ref="thread" class="tools-scroll" role="log" aria-label="阅读对话">
      <div v-if="!displayedTurns.length && !error" class="agent-welcome">
        <Sparkles :size="23" aria-hidden="true" />
        <strong>一起读这份文档</strong>
        <p>可以总结全文，也可以选中一段原文提问或添加批注。</p>
        <RouterLink target="_blank" rel="noopener" v-if="!loadingModels && !models.length" class="tools-link" to="/settings/ai">配置智能体模型 <ArrowUpRight :size="14" /></RouterLink>
      </div>
      <div v-for="(turn,index) in displayedTurns" :key="index" class="turn">
        <AgentUserMessage :text="turn.request">
          <button v-if="turn.passage" type="button" class="tools-quote" title="定位原文"
            @click="emit('jump',turn.passage.pos,turn.passage.text,turn.passage.from)">{{ turn.passage.text }}</button>
        </AgentUserMessage>
        <article v-if="turn.response" class="agent-reply">
          <AgentMarkdown collectible :text="turn.response" />
          <footer>
            <UiButton variant="ghost" size="small" :disabled="turn.saved" @click="save(turn)">
              <Check v-if="turn.saved" :size="14" /><NotebookPen v-else :size="14" />{{ turn.saved ? '已保存' : turn.passage ? '保存批注' : '存入笔记' }}
            </UiButton>
            <UiButton variant="icon" size="small" aria-label="复制回答" title="复制回答" @click="copy(turn)"><Copy :size="14" /></UiButton>
          </footer>
        </article>
        <AgentProgress v-else>{{ status }}</AgentProgress>
      </div>
      <p v-if="error" role="alert" class="error-text">{{ error }} <RouterLink target="_blank" rel="noopener" class="tools-link" to="/settings/ai">模型设置 <ArrowUpRight :size="13" /></RouterLink></p>
    </div>
    <div class="reading-composer">
      <div class="shortcuts">
        <button type="button" :disabled="busy || !blocks.length" @click="send('SUMMARY')">
          <Sparkles :size="14"/>{{ scope?'总结选段':'总结全文' }}
        </button>
        <button type="button" :disabled="busy || !scope" :title="scope?'批注选段':'请先选中文本'" @click="send('ANNOTATE')">
          <NotebookPen :size="14"/>批注选段
        </button>
        <UiButton variant="icon" size="small" :disabled="busy || !turns.length" aria-label="清空本次对话" title="清空本次对话" @click="turns=[];error=''">
          <MessageSquarePlus :size="16" />
        </UiButton>
      </div>
      <AgentComposerBox ref="composer" v-model="question" aria-label="文档对话" input-label="向阅读智能体提问"
        :placeholder="scope?'针对选段提问…':'针对全文提问…'" :max-length="2000" submit-label="发送阅读问题"
        :can-send="!!question.trim() && !!blocks.length && !busy" :can-stop="busy" @send="send('ASK')" @stop="request?.abort()">
        <template #context>
          <div class="context">
            <TextQuote v-if="scope" :size="15"/><BookOpen v-else :size="15" />
            <span :title="scope?.text || title">{{ scope ? '选段 · '+scope.text : '全文 · '+title }}</span>
            <UiButton v-if="scope" variant="icon" size="small" title="改为全文" aria-label="改为全文" @click="whole=true"><X :size="14" /></UiButton>
            <button v-else-if="selection" type="button" class="tools-link" @click="whole=false">使用选段</button>
          </div>
        </template>
        <template #tools>
          <div class="reader-model">
            <UiSelect v-model="model" :disabled="busy || loadingModels" aria-label="阅读智能体模型">
              <option value="">{{ defaultLabel }}</option>
              <option v-for="item in models" :key="item.id" :value="item.id">{{ item.label }}</option>
            </UiSelect>
          </div>
        </template>
      </AgentComposerBox>
      <small>发送时会将{{ scope?'选段':'全文' }}交给所选模型。</small>
    </div>
  </section>
</template>

<style scoped>
.document-agent { display:flex; flex-direction:column; flex:1; min-height:0; min-width:0; overflow:hidden; }
.document-agent .tools-scroll { min-height:50px; }
.agent-welcome { display:grid; justify-items:center; gap:7px; text-align:center; max-width:245px; margin:clamp(42px,15vh,180px) auto 0; color:var(--muted); font-size:.9rem; }
.agent-welcome strong { font-size:1.15rem; font-weight:660; color:var(--text); }
.agent-welcome p { margin:0; }
.turn + .turn { margin-top:20px; }
.turn .tools-quote { display:-webkit-box; overflow:hidden; max-width:90%; -webkit-line-clamp:2; -webkit-box-orient:vertical; }
.turn .tools-quote:hover { color:var(--text); }
.agent-reply { margin-top:16px; min-width:0; }
.agent-reply footer { display:flex; align-items:center; margin:4px 0 0 -7px; color:var(--muted); }
.agent-reply footer .ui-button { color:inherit; }
.reading-composer { padding:8px 12px 10px; max-height:65%; overflow:auto; --composer-max-height:clamp(56px,18dvh,160px); }
.reading-composer small { display:block; margin-top:6px; font-size:.77rem; text-align:center; color:var(--muted); }
.context,.shortcuts { display:flex; min-width:0; gap:6px; align-items:center; }
.context { min-height:25px; color:var(--muted); font-size:.84rem; padding-inline:3px; }
.context span { flex:1; white-space:nowrap; overflow:hidden; text-overflow:ellipsis; }
.context .tools-link { flex:none; }
.shortcuts { margin-bottom:9px; flex-wrap:wrap; }
.shortcuts button:not(.ui-button) { display:flex; align-items:center; gap:5px; padding:5px 9px; min-height:30px; border-radius:8px; color:var(--muted); background:var(--soft); font-size:.84rem; }
.shortcuts button:not(.ui-button):enabled:hover { background:var(--accent-wash); color:var(--accent-ink); }
.shortcuts button:not(.ui-button):disabled { opacity:.6; }
.shortcuts .ui-button { margin-inline-start:auto; }
.reader-model { min-width:0; max-width:calc(100% - 40px); margin-inline-start:auto; }
.reading-composer .reader-model :deep(.select-trigger) { min-width:0; width:auto; max-width:100%; border-color:transparent; border-radius:18px; min-height:32px; padding:5px 10px; box-shadow:none; font-size:.86rem; background:var(--soft); }
.reading-composer .reader-model :deep(.select-trigger:is(:hover,[data-state="open"])) { background:var(--hover); }
</style>
