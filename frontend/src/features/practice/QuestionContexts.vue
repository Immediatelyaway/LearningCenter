<script setup lang="ts">
import ClipButton from '../../components/ClipButton.vue'
import { ref } from 'vue'
import { ArrowUpRight } from 'lucide-vue-next'
import { api,errorText } from '../../api/http'
import { timestamp } from '../../app/format'
import type { Word,Context } from '../../types/model'
import { lookupWordFavorite } from '../vocabulary/wordFavorites'
import type { PracticeCard } from './practiceSources'

const props=defineProps<{item:PracticeCard}>()
const extra=ref<Context[]>()
const busy=ref(false),error=ref('')
async function open(event:Event) {
  if(!(event.target as HTMLDetailsElement).open || busy.value || extra.value)return
  busy.value=true
  error.value=''
  try {
    const id=await lookupWordFavorite({lemma:props.item.english,language:'en'})
    const word=id?await api<Word>('/wordbook/'+id):null
    const first=props.item.origin
    extra.value=(word?.contexts??[]).filter(c=>c.learningText && !(first?.learningText &&
      c.videoId===first.videoId && c.startMs===first.startMs && c.learningText===first.learningText))
  } catch(e) {error.value=errorText(e)}
  finally {busy.value=false}
}
</script>

<template>
  <div class="contexts">
    <template v-if="item.origin">
      <p v-if="item.origin.learningText" lang="en">{{ item.origin.learningText }}</p>
      <p v-if="item.origin.nativeText" class="muted">{{ item.origin.nativeText }}</p>
      <ClipButton :source="item.origin" :text="item.origin.learningText" :translation="item.origin.nativeText" />
      <RouterLink target="_blank" rel="noopener" :to="{path:'/study/'+item.origin.videoId,query:{at:item.origin.startMs,track:item.origin.trackId}}">
        {{ item.origin.videoTitle }}<template v-if="item.origin.startMs!=null"> · {{ timestamp(item.origin.startMs) }}</template> <ArrowUpRight :size="14" />
      </RouterLink>
    </template>
    <details @toggle="open">
      <summary>{{ item.origin?.learningText?'其他收藏原句':'查看收藏原句' }}</summary>
      <p v-if="busy">正在查询…</p>
      <p v-else-if="error" class="error-text">{{ error }}</p>
      <p v-else-if="extra && !extra.length" class="muted">{{ item.origin?.learningText?'暂无其他收藏原句':'该词没有保存过原句。' }}</p>
      <div v-for="context in extra" :key="context.id">
        <p lang="en">{{ context.learningText }}</p>
        <p v-if="context.nativeText" class="muted">{{ context.nativeText }}</p>
        <ClipButton :source="context" :text="context.learningText" :translation="context.nativeText" />
        <RouterLink target="_blank" rel="noopener" v-if="context.videoId" :to="{path:'/study/'+context.videoId,query:{at:context.startMs,track:context.trackId}}">
          {{ context.videoTitle }} · {{ timestamp(context.startMs) }} <ArrowUpRight :size="14" />
        </RouterLink>
      </div>
    </details>
  </div>
</template>
<style scoped>
.contexts { margin-block:10px;font-size:.92rem;overflow-wrap:anywhere;line-height:1.65 }
.contexts a,summary { color:var(--accent-ink);cursor:pointer;font-size:.85rem }
.contexts a:hover { text-decoration:underline }
.contexts svg { display:inline;vertical-align:middle }
details,details div { margin-top:7px }
</style>
