<script setup lang="ts">
import { computed } from 'vue'
import { Volume2 } from 'lucide-vue-next'
import type { Entry } from '../../types/model'
import UiButton from '../../components/UiButton.vue'
import WordStar from './WordStar.vue'
import CorpusWordLink from './CorpusWordLink.vue'
import { formatPartOfSpeech } from './partOfSpeech'
import { wordTags, wordTagName } from './wordTags'
const props=defineProps<{entry:Entry; favorite?:boolean; favoriteDisabled?:boolean; pronouncing?:boolean}>()
defineEmits<{favorite:[];pronounce:[]}>()
const forms=computed(()=>[...new Set(props.entry.forms?.map(form=>form.form))])
const senses=computed(()=>props.entry.senses.map(sense=>({ ...sense, partOfSpeechLabel:formatPartOfSpeech(sense.partOfSpeech) })))
const spellings=computed(()=>props.entry.spellings?.filter(spelling=>spelling!==props.entry.lemma) ?? [])
const tags=computed(()=>wordTags(props.entry.categories))
const sources=computed(()=>Array.from(new Map([props.entry.source,...props.entry.senses.map(sense=>sense.source)]
  .flatMap(source=>source ? [[source.name + source.version,source] as const] : [])).values()))
function sourceUrl(url: string | null | undefined) {
  if (!url) return
  try {
    const parsed=new URL(url)
    return ['https:','http:'].includes(parsed.protocol) ? parsed.href : undefined
  } catch { return undefined }
}
</script>
<template>
  <div class="word-info">
    <div class="section-heading">
      <div>
        <h2>{{ entry.lemma }}</h2>
        <div class="word-phonetics muted">
          <small v-if="entry.phoneticUs">美 {{ entry.phoneticUs }}</small>
          <small v-if="entry.phoneticUk">英 {{ entry.phoneticUk }}</small>
          <small v-if="!entry.phoneticUs && !entry.phoneticUk && entry.phoneticUnspecified">{{ entry.phoneticUnspecified }}</small>
        </div>
      </div>
      <div class="heading-actions">
        <UiButton variant="icon" :title="pronouncing ? '正在发音' : '发音'" :aria-label="pronouncing ? '正在发音' : '发音'"
          :disabled="pronouncing" @click="$emit('pronounce')"><Volume2 :size="17" /></UiButton>
        <WordStar :active="favorite" :busy="favoriteDisabled" @toggle="$emit('favorite')" />
      </div>
    </div>
    <div v-if="tags.highlights.length" class="tag-list word-categories" role="group" aria-label="主要标签">
      <span v-for="category in tags.highlights" :key="category.code" class="tag" :title="category.description || category.name">{{ wordTagName(category) }}</span>
    </div>
    <p v-if="!entry.senses.length" class="muted">暂无释义。</p>
    <div v-for="(sense,index) in senses" :key="index" class="word-sense"><small v-if="sense.partOfSpeechLabel" :title="sense.partOfSpeech">{{ sense.partOfSpeechLabel }}</small><div><strong v-if="sense.definitionNative">{{ sense.definitionNative }}</strong><p v-if="sense.definitionLearning" class="muted">{{ sense.definitionLearning }}</p></div></div>
    <p v-if="spellings.length"><span class="muted">其他拼写</span> {{ spellings.join('、') }}</p>
    <p v-if="forms.length"><span class="muted">词形</span> {{ forms.join('、') }}</p>
    <blockquote v-for="(example,index) in entry.examples" :key="index" class="word-example"><p>{{ example.learningText }}</p><p class="muted">{{ example.nativeText }}</p></blockquote>
    <details v-if="tags.other.length" :key="entry.id" class="word-other-tags">
      <summary>其他标签（{{ tags.other.length }}）</summary>
      <div class="tag-list word-categories">
        <span v-for="category in tags.other" :key="category.code" class="tag" :title="category.description || category.name">{{ wordTagName(category) }}</span>
      </div>
    </details>
    <details v-if="sources.length" class="word-sources">
      <summary>词条来源</summary>
      <ul>
        <li v-for="source in sources" :key="source.name + source.version">
          <a v-if="sourceUrl(source.url)" class="bare-link" :href="sourceUrl(source.url)" target="_blank" rel="noopener noreferrer">{{ source.name }}</a>
          <strong v-else>{{ source.name }}</strong>
          <small v-if="source.version || source.license" class="muted">{{ [source.version,source.license].filter(Boolean).join(' · ') }}</small>
        </li>
      </ul>
    </details>
    <CorpusWordLink :term="entry.lemma" />
  </div>
</template>

<style scoped>
.word-info { min-width:0; overflow-wrap:anywhere; }
.word-info .section-heading,.word-info .heading-actions,.word-categories { flex-wrap:wrap; }
.word-phonetics { display:flex; flex-wrap:wrap; gap:7px; }
.word-sense > small { flex:none; max-width:125px; }
.word-sources { color:var(--muted); font-size:.84rem; }
.word-other-tags { color:var(--muted); font-size:.84rem; }
.word-other-tags .word-categories { margin-top:7px; }
.word-sources ul { display:grid; gap:8px; margin:7px 0 0; padding-left:17px; }
.word-sources li > small { display:block; }
</style>
