<script setup lang="ts">
import { ref, watch } from 'vue'
import { Volume2 } from 'lucide-vue-next'
import { api, errorText, query } from '../../api/http'
import UiButton from '../../components/UiButton.vue'
import UiDialog from '../../components/UiDialog.vue'
import { useSession } from '../../stores/session'
import { useNotices } from '../../stores/notices'
import type { Entry, Page, Word } from '../../types/model'
import WordInfo from '../vocabulary/WordInfo.vue'
import { speak, pronunciationBusy } from '../vocabulary/speech'
import { lookupWordFavorite, removeWordFavorite } from '../vocabulary/wordFavorites'
import type { PracticeCard } from './practiceSources'

const props = defineProps<{ item: PracticeCard; response?: string; fallbackFocus?: HTMLElement }>()
const open = defineModel<boolean>({required:true})
const session=useSession()
const notices=useNotices()
const entry=ref<Entry>()
const favorite=ref<string>()
const saving=ref(false)
const loading=ref(false)
const failure=ref('')
watch([open,()=>props.item],async ([shown,item],_,cleanup) => {
  entry.value=undefined
  favorite.value=undefined
  failure.value=''
  loading.value=false
  if (!shown || item.kind!=='word') return
  const request=new AbortController()
  cleanup(() => request.abort())
  loading.value=true
  try {
    const found=await api<Page<Entry>>('/dictionary/search'+query({q:item.english,match:'EXACT',language:'en',size:1}),{signal:request.signal})
    if (request.signal.aborted) return
    entry.value=found.items[0]
    if (entry.value) {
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
  <UiDialog v-model="open" title="学习提升" stable :fallback-focus="fallbackFocus" wide>
    <div class="learning-comparison">
      <p v-if="response && response!=='unknown'"><span>你的答案</span> {{ response }}</p>
      <p><span>参考答案</span> <strong lang="en">{{ item.english }}</strong> · {{ item.chinese }}</p>
    </div>
    <p v-if="loading && !entry" class="muted" role="status">正在查找词典详情…</p>
    <p v-if="failure" class="muted">{{ failure }}</p>
    <WordInfo v-if="entry" :entry="entry" :favorite="!!favorite" :favorite-disabled="loading || saving" :pronouncing="pronunciationBusy"
      @favorite="toggleFavorite" @pronounce="pronounce" />
    <UiButton v-else-if="!loading" size="small" :disabled="pronunciationBusy" @click="pronounce"><Volume2 :size="16" /> 朗读英文</UiButton>
    <div class="dialog-footer"><UiButton variant="primary" @click="open=false">继续答题</UiButton></div>
  </UiDialog>
</template>

<style scoped>
.learning-comparison { background:var(--soft); border-radius:8px; padding:10px 12px; margin-bottom:13px; display:grid; gap:5px; overflow-wrap:anywhere; }
.learning-comparison span { margin-inline-end:8px; color:var(--muted); font-size:.88rem; }
</style>
