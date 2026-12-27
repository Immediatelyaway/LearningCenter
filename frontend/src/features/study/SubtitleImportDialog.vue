<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { Captions } from 'lucide-vue-next'
import { api, errorText } from '../../api/http'
import type { Segment, Track } from '../../types/model'
import UiButton from '../../components/UiButton.vue'
import UiDialog from '../../components/UiDialog.vue'
import UiSelect from '../../components/UiSelect.vue'
import { subtitleLanguages } from './languages'
import { formatTimecode } from './timecode'

type Preview = { track: Track; items: Segment[]; total: number; errors: { entry: number; message: string }[] }
const BASE_URL = import.meta.env.BASE_URL

const props = defineProps<{ videoId: string; learningLanguage: string; nativeLanguage: string; replacesTrack?: boolean }>()
const emit = defineEmits<{ imported: [track: Track] }>()
const open = defineModel<boolean>({ required:true })
const file = ref<File>()
const title = ref('')
const learning = ref(props.learningLanguage)
const native = ref(props.nativeLanguage)
const charset = ref('UTF-8')
const mode = ref('BILINGUAL_LEARNING_FIRST')
const separator = ref('')
const raw = ref('')
const hasMoreSource = ref(false)
const preview = ref<Preview>()
const fatal = ref('')
const importError = ref('')

const loading = ref(false)
const preparing = ref(false)
const importing = ref(false)
const jsonFile = computed(() => !!file.value && /\.json$/i.test(file.value.name))
const valid = computed(() => !!preview.value?.items.length && !preview.value.errors.length && !fatal.value)
let request: AbortController | undefined
let preparation = 0
let timer: number | undefined

function form(snapshot: File) {
  const data = new FormData()
  data.set('file', snapshot)
  data.set('title', title.value)
  data.set('learningLanguage', learning.value)
  data.set('nativeLanguage', native.value)
  data.set('charset', charset.value)
  if (!jsonFile.value) {
    data.set('mode', mode.value)
    if (mode.value.startsWith('BILINGUAL') && separator.value) data.set('delimiter', separator.value)
  }
  return data
}
function stopPreview() {
  window.clearTimeout(timer)
  request?.abort()
}
function pick(event: Event) {
  const selected = (event.currentTarget as HTMLInputElement).files?.[0]
  if (!selected) return
  title.value = /\.json$/i.test(selected.name) ? '' : selected.name.replace(/\.[^.]+$/, '')
  learning.value = props.learningLanguage
  native.value = props.nativeLanguage
  file.value = selected
}
async function readSource(snapshot: File | undefined, encoding: string) {
  const operation = ++preparation
  raw.value = ''
  hasMoreSource.value = false
  preparing.value = !!snapshot && open.value
  if (!snapshot || !open.value) return
  try {
    if (!snapshot.size || snapshot.size > 12 * 1024 * 1024) return
    const limit = 12288
    const decoder = new TextDecoder(encoding)
    const buffer = await snapshot.slice(0,limit).arrayBuffer()
    if (operation!==preparation) return
    hasMoreSource.value = snapshot.size > limit
    raw.value = decoder.decode(buffer, {stream:hasMoreSource.value})
    if (/\.json$/i.test(snapshot.name)) {
      try {
        const value = JSON.parse(hasMoreSource.value ? new TextDecoder(encoding).decode(await snapshot.arrayBuffer()) : raw.value)
        if (operation!==preparation) return
        const track = value?.track
        if (typeof track?.title==='string') title.value = track.title
        if (typeof track?.learningLanguage==='string') learning.value = track.learningLanguage
        if (typeof track?.nativeLanguage==='string') native.value = track.nativeLanguage
      } catch { /* The server provides JSON validation in the parsed preview. */ }
    }
  } catch { /* The server reports unreadable files in the same preview. */ }
  finally { if (operation===preparation) preparing.value = false }
}
async function loadPreview(snapshot: File, signal: AbortSignal) {
  try {
    const result = await api<Preview>('/videos/' + props.videoId + '/subtitles/import-preview',
      {method:'POST', body:form(snapshot), signal})
    if (!signal.aborted) preview.value = result
  } catch (error) { if (!signal.aborted) fatal.value = errorText(error) }
  finally { if (!signal.aborted) loading.value = false }
}
watch([file, charset], ([snapshot, encoding]) => void readSource(snapshot, encoding), {flush:'sync'})
watch([open,file,title,learning,native,charset,mode,separator,preparing], () => {
  stopPreview()
  preview.value = undefined
  fatal.value = ''
  importError.value = ''
  const snapshot = file.value
  loading.value = !!(open.value && snapshot)
  if (!open.value || !snapshot || preparing.value) return
  if (!snapshot.size || snapshot.size > 12 * 1024 * 1024) {
    fatal.value = '请选择 1 字节至 12 MiB 的字幕文件。'
    loading.value = false
    return
  }
  const pending = request = new AbortController()
  timer = window.setTimeout(() => void loadPreview(snapshot, pending.signal), 180)
}, {flush:'sync'})
watch(open, visible => {
  if (visible) return
  ++preparation
  file.value = undefined
  preparing.value = false
})
onBeforeUnmount(() => { ++preparation; stopPreview() })

async function confirmImport() {
  const snapshot = file.value
  if (!valid.value || loading.value || importing.value || !snapshot) return
  importing.value = true
  importError.value = ''
  try {
    const saved = await api<Track>('/videos/' + props.videoId + '/subtitles/import', {method:'POST',body:form(snapshot)})
    open.value = false
    emit('imported', saved)
  } catch (error) { importError.value = errorText(error) }
  finally { importing.value = false }
}
</script>

<template>
  <UiDialog v-model="open" title="导入字幕" :description="replacesTrack ? '确认导入后，新字幕会替换当前轨道的内容。' : undefined" size="xl" stable :busy="importing">
    <form class="form-stack" @submit.prevent="confirmImport">
      <div class="import-file">
        <label class="import-file-picker inline-field">
          <Captions :size="19" aria-hidden="true" />
          <span>{{ file?.name || '选择字幕文件' }}</span>
          <input class="sr-only" type="file" accept=".json,.srt,.vtt" aria-label="选择字幕文件" :disabled="importing" @change="pick" />
        </label>
        <a class="bare-link" :href="BASE_URL + 'subtitle-import-guide.txt'" download="映语字幕导入说明.txt">导入说明</a>
      </div>
      <fieldset :disabled="importing" class="import-settings form-stack">
        <label>轨道名称<input v-model.trim="title" placeholder="沿用文件中的轨道名或文件名" maxlength="240" /></label>
        <div class="form-columns">
          <label>原文语言<UiSelect v-model="learning" aria-label="原文语言" :disabled="importing">
            <option v-if="!subtitleLanguages.some(([code])=>code===learning)" :value="learning">{{ learning }}</option>
            <option v-for="[code,name] in subtitleLanguages" :key="code" :value="code">{{ name }}</option>
          </UiSelect></label>
          <label>译文语言<UiSelect v-model="native" aria-label="译文语言" :disabled="importing">
            <option v-if="!subtitleLanguages.some(([code])=>code===native)" :value="native">{{ native }}</option>
            <option v-for="[code,name] in subtitleLanguages" :key="code" :value="code">{{ name }}</option>
          </UiSelect></label>
        </div>
        <div class="form-columns">
          <label v-if="!jsonFile">文本排列<UiSelect v-model="mode" :disabled="importing">
            <option value="BILINGUAL_LEARNING_FIRST">双语 · 原文在前</option><option value="BILINGUAL_NATIVE_FIRST">双语 · 译文在前</option>
            <option value="LEARNING">仅原文</option><option value="NATIVE">仅译文</option>
          </UiSelect></label>
          <label>字符编码<UiSelect v-model="charset" :disabled="importing"><option>UTF-8</option><option>GB18030</option><option>UTF-16LE</option><option>UTF-16BE</option></UiSelect></label>
        </div>
        <label v-if="!jsonFile && mode.startsWith('BILINGUAL')">双语分隔符（可选）<input v-model="separator" placeholder="默认按换行拆分" /></label>
      </fieldset>
      <div v-if="file" class="import-previews">
        <section aria-label="文件原文"><h3>文件原文</h3><pre v-if="raw">{{ raw }}{{ hasMoreSource ? '\n…' : '' }}</pre><p v-else class="muted">{{ loading ? '正在读取…' : '没有可显示的内容' }}</p></section>
        <section aria-label="导入效果"><h3>导入效果 <small v-if="preview">{{ preview.total }} 条</small></h3>
          <p v-if="loading" role="status" class="muted">正在解析…</p>
          <p v-if="fatal" role="alert" class="error-text">{{ fatal }}</p>
          <template v-if="preview">
            <p v-if="!preview.items.length && !preview.errors.length" class="muted">文件中没有字幕。</p>
            <p v-for="(error,index) in preview.errors" :key="index" class="error-text">第 {{ error.entry }} 条 · {{ error.message }}</p>
            <div v-for="(row,index) in preview.items.slice(0,5)" :key="index" class="import-cue">
              <small>{{ formatTimecode(row.startMs) }} – {{ formatTimecode(row.endMs) }}</small>
              <p v-if="row.learningText">{{ row.learningText }}</p><p v-if="row.nativeText" class="muted">{{ row.nativeText }}</p>
            </div>
          </template>
        </section>
      </div>
      <p v-if="importError" role="alert" class="error-text">{{ importError }}</p>
      <div class="dialog-footer"><UiButton :disabled="importing" @click="open=false">取消</UiButton>
        <UiButton type="submit" variant="primary" :disabled="!valid || loading || importing">{{ importing ? '正在导入…' : '确认导入' }}</UiButton></div>
    </form>
  </UiDialog>
</template>

<style scoped>
.import-file { display:flex; align-items:center; justify-content:space-between; gap:10px; }
.import-file-picker { display:flex; align-items:center; min-width:0; gap:8px; padding:8px 10px; border:1px solid var(--border); border-radius:7px; cursor:pointer; }
.import-file-picker:has(:focus-visible) { outline:2px solid var(--accent-fill); }
.import-file-picker span { overflow:hidden; text-overflow:ellipsis; white-space:nowrap; }
.import-file > a { flex:none; }
.import-settings { min-width:0; padding:0; border:0; }
.import-settings .form-columns { grid-template-columns:repeat(2,minmax(0,1fr)); }
.import-previews { display:grid; grid-template-columns:repeat(2,minmax(0,1fr)); gap:10px; }
.import-previews section { height:clamp(145px,27dvh,250px); overflow:auto; padding:0 10px 8px; background:var(--soft); border-radius:7px; }
.import-previews h3 { position:sticky; top:0; background:var(--soft); padding:8px 0; font-size:.89rem; }
.import-previews h3 small,.import-cue small { color:var(--muted); }
.import-previews pre,.import-cue p { margin:0; white-space:pre-wrap; overflow-wrap:anywhere; }
.import-previews pre { font-size:.78rem; }
.import-cue { padding-block:5px; border-bottom:1px solid var(--border); font-size:.84rem; }
@media(min-width:840px) {
  .import-settings { grid-template-columns:repeat(2,minmax(0,1fr)); }
  .import-settings > label { grid-column:1/-1; }
}
@media(max-width:570px) { .import-previews { grid-template-columns:minmax(0,1fr); } }
@media(max-width:400px) { .import-settings .form-columns { grid-template-columns:minmax(0,1fr); } }
</style>
