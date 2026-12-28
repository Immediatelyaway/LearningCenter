<script setup lang="ts">
import { uniqueId } from '../../../app/uniqueId'
import { computed, nextTick, onUnmounted, ref, watch } from 'vue'
import { ArrowLeftRight, ArrowUpRight, Languages, NotebookPen, PanelTop, Columns2, BookOpen, Square } from 'lucide-vue-next'
import { api, errorText } from '../../../api/http'
import UiDialog from '../../../components/UiDialog.vue'
import UiButton from '../../../components/UiButton.vue'
import UiSelect from '../../../components/UiSelect.vue'
import { useSession } from '../../../stores/session'
import type { AgentModel } from '../../agent/agentChat'
import { subtitlePreferenceLanguages } from '../../settings/preferenceOptions'
import { subtitleLanguages } from '../../study/languages'
import { newNote, reusableTranslations, translateBlocks } from './documentTools'
import type { Passage, PlacedSelectionTranslation, ReadingBlock, ReadingNote, Translation, TranslationMode } from './types'

const props=defineProps<{
  active:boolean; modelsError:string; documentId:string; selection:Passage|null; blocks:ReadingBlock[]
  models:AgentModel[]; translations:Translation[]; selectedTranslations:PlacedSelectionTranslation[]
  notes:ReadingNote[]; translationMode:TranslationMode
}>()
const emit=defineEmits<{
  close:[]; translating:[boolean]
  'update:translations':[Translation[]]; 'update:translationMode':[TranslationMode]; save:[ReadingNote]; jump:[number,string?,number?]; locate:[id:string]
}>()
const defaults=subtitlePreferenceLanguages(useSession().preferences.preferences)
const from=ref(props.translations[0]?.sourceLanguage || defaults.source)
const to=ref(props.translations[0]?.targetLanguage || defaults.target)
const languages=computed(()=>({sourceLanguage:from.value,targetLanguage:to.value}))
const views=[
  {id:'off',label:'仅原文',icon:BookOpen},{id:'below',label:'原文下方',icon:PanelTop},{id:'parallel',label:'双语对照',icon:Columns2},
] as const
const free=ref(false)
const modelId=ref('')
const busy=ref<'selection' | 'all'>()
watch(busy,value=>emit('translating',!!value))
const error=ref('')
const status=ref('')
const processed=ref(0)
const total=ref(0)
const resultLimit=ref(5)
const recent=computed(()=>props.selectedTranslations.slice().reverse().slice(0,resultLimit.value))
const wholeCount=computed(()=>props.translations.filter(item=>!item.selection).length)
const notesWithTranslation=computed(()=>new Set(props.notes.map(note=>JSON.stringify([note.from,note.to,note.body]))))
function savedNote(item:PlacedSelectionTranslation) {
  return notesWithTranslation.value.has(JSON.stringify([item.selection.from,item.selection.to,item.text]))
}
const cached=computed(()=>reusableTranslations(props.blocks,props.translations,languages.value))
const alreadyTranslated=computed(()=>!!props.blocks.length && cached.value.length===props.blocks.length)
const blocked=computed(()=>!!busy.value || from.value===to.value || modelId.value==='free' && from.value==='auto')
let request:AbortController|undefined
let loaded=false

watch(()=>props.active,async active=>{
  if (!active || loaded) return
  try {
    free.value=(await api<{freeTranslationEnabled?:boolean}>('/ai/recognition-capabilities')).freeTranslationEnabled===true
    loaded=true
  } catch { free.value=false }
},{immediate:true})
watch([from,to,modelId],()=>{ status.value='';error.value='' })
function swap() { [from.value,to.value]=[to.value,from.value] }
function save(item:PlacedSelectionTranslation) {
  if (savedNote(item)) return
  emit('save',newNote(item.text,{...item.selection,pos:item.pos,text:item.source}))
}
async function locate(item:{id:string}) {
  showResult()
  await nextTick()
  emit('locate',item.id)
}
function showResult() {
  emit('update:translationMode',props.translationMode==='off'?'below':props.translationMode)
}
async function translate(onlySelection:boolean) {
  if (blocked.value) return
  const selection=onlySelection && props.selection ? {...props.selection} : undefined
  if (onlySelection && !selection?.text.trim()) { error.value='请先在原文中选择要翻译的内容。';return }
  const previous:Translation[]=alreadyTranslated.value && !selection ? [] : [...cached.value]
  const existing=new Set(previous.map(item=>item.pos))
  const todo=selection ? [selection] : props.blocks.filter(b=>!existing.has(b.pos))
  if (!todo.length) return
  const source=props.blocks
  const next=request=new AbortController()
  const params={action:'TRANSLATE',...languages.value,modelId:modelId.value||undefined}
  const translateBatch=async (texts:string[])=>{
    const response=await api<{texts:string[]}>('/documents/'+props.documentId+'/assist',{
      method:'POST',body:{...params,texts},signal:next.signal,
    })
    return response.texts
  }
  error.value=''
  status.value=''
  processed.value=0
  total.value=todo.length
  busy.value=selection?'selection':'all'
  try {
    await translateBlocks(todo,languages.value,next.signal,translateBatch,items=>{
      if (source!==props.blocks && (source.length!==props.blocks.length ||
        source.some((block,i)=>props.blocks[i].pos!==block.pos || props.blocks[i].text!==block.text))) {
        throw new Error('原文已有改动，请重新翻译。')
      }
      processed.value+=items.length
      if (selection) {
        const sameRange=(item:Translation)=>item.selection?.from===selection.from && item.selection.to===selection.to
        const id=props.translations.find(sameRange)?.selection?.id || uniqueId()
        emit('update:translations',[...props.translations.filter(item=>!sameRange(item)),{
          ...items[0],selection:{id,from:selection.from,to:selection.to},
        }])
        status.value='已将选段译文显示在正文，原文保持不变。'
        void locate({id})
      } else {
        previous.push(...items)
        emit('update:translations',[...previous,...props.translations.filter(item=>item.selection)])
        showResult()
      }
    })
    if (!selection) status.value='已翻译 '+source.length+' 段，译文已与原文对齐。'
  } catch(err) {
    if (next.signal.aborted) status.value='已停止翻译。'
    else error.value=errorText(err)
    if (processed.value && !selection) status.value+='已保留完成的译文，可继续翻译。'
  } finally { busy.value=undefined }
}
onUnmounted(()=>request?.abort())
defineExpose({translateSelection:()=>translate(true)})
</script>

<template>
  <UiDialog :model-value="active" title="翻译与对照" size="lg" @update:model-value="!$event && emit('close')">
  <section class="translate-options">
    <header class="tools-heading"><h3>译文显示</h3><small v-if="wholeCount || selectedTranslations.length">已译 {{ wholeCount+selectedTranslations.length }} 段</small></header>
    <div class="views">
      <button v-for="view in views" :key="view.id" type="button" :aria-pressed="translationMode===view.id"
        @click="emit('update:translationMode',view.id)">
        <component :is="view.icon" :size="18" />{{ view.label }}
      </button>
    </div>
    <p v-if="translationMode==='parallel'" class="tools-help pair-help">页面较窄时，译文自动显示在对应原文下方。</p>
    <div class="pair">
      <label>原文
        <UiSelect v-model="from" :disabled="!!busy">
          <option value="auto" :disabled="modelId==='free'">自动检测</option>
          <option v-for="[code,label] in subtitleLanguages" :key="code" :value="code">{{ label }}</option>
        </UiSelect>
      </label>
      <UiButton variant="icon" :disabled="!!busy || from==='auto'" title="交换语言" aria-label="交换语言" @click="swap"><ArrowLeftRight :size="15" /></UiButton>
      <label>译文
        <UiSelect v-model="to" :disabled="!!busy">
          <option v-for="[code,label] in subtitleLanguages" :key="code" :value="code">{{ label }}</option>
        </UiSelect>
      </label>
    </div>
    <label>翻译服务
      <UiSelect v-model="modelId" :disabled="!!busy">
        <option value="">使用设置中的翻译服务</option>
        <option v-for="model in models" :key="model.id" :value="model.id">{{ model.label }}</option>
        <option v-if="free" value="free">免费翻译（MyMemory）</option>
      </UiSelect>
    </label>
    <p v-if="modelsError" class="error-text" role="alert">{{modelsError}}</p>
    <p v-if="modelId==='free'" class="tools-help">原文将发送至 MyMemory。免费额度有限，建议只翻译选段。</p>
    <p v-else class="tools-help">翻译时，所选原文将发送给对应的翻译服务。</p>
    <p v-if="from===to" class="error-text">请将原文和译文设为不同的语言。</p>
    <p v-if="modelId==='free' && from==='auto'" class="error-text">使用 MyMemory 前请指定原文语言。</p>
    <blockquote v-if="selection" class="tools-quote selection-preview" dir="auto" aria-label="当前选段">{{selection.text}}</blockquote>
    <div class="actions">
      <UiButton v-if="!busy" :variant="selection?'default':'primary'" :disabled="blocked || !blocks.length" @click="translate(false)">
        <Languages :size="16" />{{ alreadyTranslated ? '重新翻译全文' : cached.length ? '继续翻译' : '翻译全文' }}
      </UiButton>
      <UiButton v-if="!busy && selection" variant="primary" :disabled="blocked" @click="translate(true)">翻译选段</UiButton>
      <UiButton v-if="busy" @click="request?.abort()"><Square :size="13" />停止翻译</UiButton>
    </div>
    <div v-if="busy" role="status">
      <p class="tools-help">{{ busy==='selection' ? '正在翻译选段…' : '正在翻译 '+processed+' / '+total+' 段' }}</p>
      <progress v-if="busy==='all'" :value="processed" :max="total" aria-label="全文翻译进度" />
    </div>
    <p v-if="status" role="status" class="tools-help">{{ status }}</p>
    <div v-if="error" role="alert" class="error-text">{{ error }} <RouterLink target="_blank" rel="noopener" class="tools-link" to="/settings/ai">模型设置<ArrowUpRight :size="13" /></RouterLink></div>
    <article v-for="item in recent" :key="item.selection.id">
      <header class="tools-heading"><h3>选段译文</h3>
        <button type="button" class="tools-link" @click="locate(item.selection)">查看正文译文 <ArrowUpRight :size="13" /></button>
      </header>
      <blockquote class="tools-quote" dir="auto">{{ item.source }}</blockquote>
      <p dir="auto">{{ item.text }}</p>
      <div class="tools-heading">
        <UiButton size="small" :disabled="savedNote(item)" @click="save(item)"><NotebookPen :size="14" />{{ savedNote(item)?'已存入笔记':'存入笔记' }}</UiButton>
        <button type="button" class="tools-link" @click="emit('close');emit('jump',item.pos,item.source,item.selection.from)">定位原文</button>
      </div>
    </article>
    <UiButton v-if="resultLimit<selectedTranslations.length" size="small" @click="resultLimit+=5">更多选段译文</UiButton>
  </section>
  <template #footer>
    <UiButton @click="emit('close')">{{busy?'在后台继续':'返回正文'}}</UiButton>
  </template>
  </UiDialog>
</template>

<style scoped>
.views { display:grid; grid-template-columns:repeat(3,minmax(0,1fr)); padding:3px; gap:3px; border-radius:9px; background:var(--soft); margin-bottom:20px; }
.views button { display:grid; justify-items:center; gap:4px; border:1px solid transparent; border-radius:7px; font-size:.84rem; padding:8px 0 6px; color:var(--muted); }
.views button[aria-pressed=true] { color:var(--accent-ink); background:var(--surface); border-color:var(--border); box-shadow:0 1px 3px #00000008; }
.views button:hover { color:var(--text); }
.translate-options .pair-help { margin:-10px 0 14px; }
.pair { display:grid; gap:4px; grid-template-columns:minmax(0,1fr) auto minmax(0,1fr); align-items:end; margin-bottom:12px; }
label { display:grid; min-width:0; grid-template-columns:minmax(0,1fr); gap:5px; color:var(--muted); font-size:.86rem; }
.actions { display:flex; flex-wrap:wrap; gap:6px; margin-block:12px; }
.actions .ui-button { flex:1; }
.translate-options { font-size:.92rem; line-height:1.6; min-width:0; }
.tools-heading { display:flex; align-items:center; justify-content:space-between; gap:6px; flex-wrap:wrap; margin-bottom:10px; }
.tools-heading h3 { font-size:.94rem; font-weight:650; }
.tools-heading small,.tools-help,.tools-link { color:var(--muted); font-size:.85rem; }
.tools-help,.error-text { margin-top:7px; overflow-wrap:anywhere; }
.tools-link { display:inline-flex; align-items:center; gap:4px; }
.tools-link:hover { color:var(--accent-ink); text-decoration:underline; }
.tools-quote { margin:0; padding-inline-start:10px; border-inline-start:2px solid var(--strong-border); color:var(--muted); overflow-wrap:anywhere; overflow:auto; max-height:8.5em; }
.selection-preview { margin-block:14px 10px; max-height:5em; white-space:pre-wrap; }
.translate-options :deep(.select-trigger) { min-height:34px; font-size:.89rem; }
article { border-top:1px solid var(--border); padding-top:15px; margin-top:16px; }
article p { overflow-wrap:anywhere; line-height:1.8; white-space:pre-wrap; margin-block:9px; }
@media(min-width:680px){
  .pair { gap:12px; }
  .actions { justify-content:flex-end; gap:10px; }
  .actions .ui-button { flex:none; min-width:132px; }
}
@media(max-width:400px){
  .pair :deep(.select-trigger) { padding-inline:7px; }
}
@media(prefers-reduced-motion:no-preference){
  .views button { transition:background-color 130ms ease,border-color 130ms ease,color 130ms ease; }
}
</style>
