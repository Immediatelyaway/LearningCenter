<script setup lang="ts">
import { ref, watch } from 'vue'
import { Volume2 } from 'lucide-vue-next'
import { api, errorText, query } from '../../api/http'
import UiButton from '../../components/UiButton.vue'
import UiDialog from '../../components/UiDialog.vue'
import { useSession } from '../../stores/session'
import { useNotices } from '../../stores/notices'
import type { Entry, Page, Word } from '../../types/model'
import CorpusWordLink from '../vocabulary/CorpusWordLink.vue'
import WordInfo from '../vocabulary/WordInfo.vue'
import { speak, pronunciationBusy } from '../vocabulary/speech'
import { lookupWordFavorite, removeWordFavorite } from '../vocabulary/wordFavorites'
import type { PracticeCard } from './practiceSources'

const props = defineProps<{ item: PracticeCard; details?:boolean; wordId?:string; response?: string; fallbackFocus?: HTMLElement }>()
const open = defineModel<boolean>({required:true})
const session=useSession()
const notices=useNotices()
const entry=ref<Entry>()
const favorite=ref<string>()
const saving=ref(false)
const loading=ref(false)
const definition=ref('')
const note=ref('')
const failure=ref('')
watch([open,()=>props.item],async ([shown,item],_,cleanup) => {
  entry.value=undefined
  favorite.value=undefined
  failure.value=''
  definition.value=''
  note.value=''
  loading.value=false
  if (!shown || item.kind!=='word') return
  const request=new AbortController()
  cleanup(() => request.abort())
  loading.value=true
  try {
    const wordId=props.wordId || (props.details ? await lookupWordFavorite({lemma:item.english,language:'en'}) : undefined)
    if(request.signal.aborted)return
    if(wordId) {
      const saved=await api<Word>('/wordbook/'+wordId,{signal:request.signal})
      if(request.signal.aborted)return
      favorite.value=saved.id
      definition.value=saved.customDefinition || ''
      note.value=saved.note || ''
      if(saved.entry){entry.value=saved.entry;return}
    }
    const found=await api<Page<Entry>>('/dictionary/search'+query({q:item.english,match:'EXACT',language:'en',size:1}),{signal:request.signal})
    if (request.signal.aborted) return
    entry.value=found.items[0]
    if (entry.value && !favorite.value && !props.details) {
      const saved=await lookupWordFavorite({entryId:entry.value.id,lemma:entry.value.lemma,language:entry.value.language})
      if (!request.signal.aborted) favorite.value=saved
    }
  } catch(error) { if (!request.signal.aborted) failure.value=errorText(error) }
  finally { if (!request.signal.aborted) loading.value=false }
},{immediate:true})

async function toggleFavorite() {
  if (!entry.value || saving.value) return
  const word=entry.value
  saving.value=true
  try {
    if (favorite.value) { await removeWordFavorite(favorite.value); favorite.value=undefined }
    else favorite.value=(await api<Word>('/wordbook',{method:'POST',body:{entryId:word.id,lemma:word.lemma,language:word.language}})).id
  } catch(error) { notices.failed(error) }
  finally { saving.value=false }
}
function pronounce() {
  const preference=String(session.preferences.preferences.pronunciation || 'US')
  const audio=preference==='UK' ? entry.value?.audioUk || entry.value?.audioUs : entry.value?.audioUs || entry.value?.audioUk
  void speak(entry.value?.lemma ?? props.item.english,entry.value?.language ?? 'en',audio,preference).catch(notices.failed)
}
</script>

<template>
  <UiDialog v-model="open" :title="details?'单词详情':'学习提升'" :busy="saving" stable :fallback-focus="fallbackFocus" wide>
    <div v-if="!details" class="learning-comparison">
      <p v-if="response && response!=='unknown'"><span>你的答案</span> {{ response }}</p>
      <p><span>参考答案</span> <strong lang="en">{{ item.english }}</strong> · {{ item.chinese }}</p>
    </div>
    <p v-if="loading && !entry" class="muted" role="status">正在查找词典详情…</p>
    <p v-if="failure" class="muted">{{ failure }}</p>
    <WordInfo v-if="entry" :entry="entry" :favorite="!!favorite" :favorite-disabled="loading || saving" :pronouncing="pronunciationBusy"
      @favorite="toggleFavorite" @pronounce="pronounce" />
    <template v-else-if="!loading">
      <h2 v-if="details" lang="en">{{ item.english }}</h2>
      <p v-if="details" class="personal">{{ definition || item.chinese || '暂无释义' }}</p>
      <UiButton size="small" :disabled="pronunciationBusy" @click="pronounce"><Volume2 :size="16" /> 朗读英文</UiButton>
      <CorpusWordLink v-if="details && item.kind==='word'" :term="item.english" />
    </template>
    <p v-if="details && entry && definition" class="personal">个人释义 · {{ definition }}</p>
    <p v-if="details && note" class="personal">备注 · {{ note }}</p>
    <RouterLink v-if="details" class="bare-link" target="_blank" rel="noopener" :to="{path:'/dictionary',query:{q:item.english}}">打开词典 ↗</RouterLink>
    <div class="dialog-footer"><UiButton variant="primary" :disabled="saving" @click="open=false">继续答题</UiButton></div>
  </UiDialog>
</template>

<style scoped>
.personal { white-space:pre-line; overflow-wrap:anywhere; margin:12px 0 }
h2 { overflow-wrap:anywhere }
.learning-comparison { background:var(--soft); border-radius:8px; padding:10px 12px; margin-bottom:13px; display:grid; gap:5px; overflow-wrap:anywhere; }
.learning-comparison span { margin-inline-end:8px; color:var(--muted); font-size:.88rem; }
</style>
