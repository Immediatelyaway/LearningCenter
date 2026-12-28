<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { RouterLink, useRoute } from 'vue-router'
import { ChevronDown, ChevronRight, Download, Folder, Pencil, Star } from 'lucide-vue-next'
import { api, errorText } from '../../api/http'
import { dateTime, fileSize, timestamp } from '../../app/format'
import MediaThumbnail from '../../components/MediaThumbnail.vue'
import MoreRows from '../../components/MoreRows.vue'
import { appendPage } from '../../components/appendPage'
import UiButton from '../../components/UiButton.vue'
import UiSelect from '../../components/UiSelect.vue'
import { useLibrary } from '../../stores/library'
import type { Page, Video } from '../../types/model'
import { libraryFolderPath } from '../library/folderPath'

const props = defineProps<{ video: Video; downloadUrl?: string | null }>()
const audio = computed(() => props.video.mediaKind==='AUDIO')
const resourceLabel = computed(() => audio.value ? '音频' : '视频')
const emit = defineEmits<{ favoriteChange: [favorited: boolean]; noteChange: [note: string] }>()
const library = useLibrary()
const route = useRoute()
const folderId = ref(props.video.folderId || library.tree.rootId)
const page = ref(1)
const size = 16
const reload = ref(0)
const result = ref<Page<Video>>({ items:[], total:0 })
const loading = ref(false)
const listError = ref('')
const detailsOpen = ref(false)
const favorited = ref(props.video.favorited)
const favoriting = ref(false)
const favoriteError = ref('')
const noteEditing = ref(false)
const noteDraft = ref('')
const noteField = ref<HTMLTextAreaElement>()
const noteButton = ref<InstanceType<typeof UiButton>>()
const noteSaving = ref(false)
const noteError = ref('')

const folderIndex = computed(() => new Map(library.tree.items.map(folder => [folder.id, folder])))
const folderPath = computed(() => {
  const path = libraryFolderPath(folderIndex.value, library.tree.rootId, folderId.value)
  if (folderId.value && path.at(-1)?.id !== folderId.value) path.push({ id:folderId.value, name:'当前目录' })
  return path
})
const folders = computed(() => {
  const rootId = library.tree.rootId
  const options = library.tree.items
    .filter(folder => folder.id !== rootId)
    .map(folder => ({ id:folder.id, name:libraryFolderPath(folderIndex.value, rootId, folder.id)
      .filter(segment => segment.id !== rootId).map(segment => segment.name).join(' / ') }))
    .sort((a,b) => a.name.localeCompare(b.name, 'zh-CN'))
  if (rootId) options.unshift({ id:rootId, name:'我的资料库' })
  if (folderId.value && !options.some(folder => folder.id === folderId.value)) {
    options.push({ id:folderId.value, name:'当前目录' })
  }
  return options
})

watch(() => props.video.id, () => {
  favoriting.value = false
  favoriteError.value = ''
  detailsOpen.value = false
  noteEditing.value = false
  noteSaving.value = false
  noteError.value = ''
})
watch([() => props.video.id, () => props.video.folderId], () => {
  folderId.value = props.video.folderId || library.tree.rootId
  page.value = 1
})
watch([() => library.tree.rootId, folderIndex], ([rootId, index]) => {
  if (rootId && folderId.value !== rootId && !index.has(folderId.value)) {
    const initial = props.video.folderId
    folderId.value = initial && index.has(initial) ? initial : rootId
  }
})
watch([() => props.video.id, () => props.video.favorited], () => { favorited.value = props.video.favorited })
watch([folderId,()=>library.version], () => { page.value = 1 })
watch([folderId, page, () => library.version, reload], async ([folder, currentPage], _, onCleanup) => {
  if (!folder) return
  const request = new AbortController()
  onCleanup(() => request.abort())
  if(currentPage===1) result.value={items:[],total:0}
  loading.value = true
  listError.value = ''
  try {
    const videos = await api<Page<Video>>('/library/search', {
      method:'POST',
      signal:request.signal,
      body:{ folderId:folder, recursive:false, mediaStatus:'READY', sort:'name,asc', page:currentPage, size },
    })
    if (!request.signal.aborted) {
      result.value = appendPage(result.value,videos,currentPage,row=>row.id)
    }
  } catch (error) {
    if (!request.signal.aborted) listError.value = errorText(error)
  } finally {
    if (!request.signal.aborted) loading.value = false
  }
}, { immediate:true })

async function toggleFavorite() {
  const videoId = props.video.id
  if (favoriting.value) return
  favoriting.value = true
  favoriteError.value = ''
  try {
    const saved = await api<{ favorited:boolean }>('/videos/' + videoId + '/favorite', {
      method:'PUT',
      body:{ favorited:!favorited.value },
    })
    if (videoId === props.video.id) {
      favorited.value = saved.favorited
      emit('favoriteChange', saved.favorited)
    }
  } catch (error) {
    if (videoId === props.video.id) favoriteError.value = errorText(error)
  } finally {
    if (videoId === props.video.id) favoriting.value = false
  }
}

async function editNote() {
  noteDraft.value = props.video.note || ''
  noteError.value = ''
  noteEditing.value = true
  await nextTick()
  noteField.value?.focus()
}

async function finishNote() {
  noteEditing.value = false
  await nextTick()
  const button = noteButton.value?.$el
  if (button instanceof HTMLElement) button.focus()
}

async function saveNote() {
  const videoId = props.video.id
  if (noteSaving.value) return
  noteSaving.value = true
  noteError.value = ''
  try {
    const saved = await api<Video>('/videos/' + videoId, {
      method: 'PATCH', body: { note: noteDraft.value },
    })
    if (videoId === props.video.id) {
      emit('noteChange', saved.note || '')
      await finishNote()
    }
  } catch (error) {
    if (videoId === props.video.id) noteError.value = errorText(error)
  } finally {
    if (videoId === props.video.id) noteSaving.value = false
  }
}
</script>

<template>
  <section class="study-overview" :aria-label="audio ? '音频详情' : '视频简介'">
    <div class="overview-summary">
    <div class="study-overview-info">
      <div class="study-overview-title">
        <h2>{{ video.title }}</h2>
        <div class="study-overview-actions">
          <UiButton variant="icon" :aria-label="'收藏'+resourceLabel" :title="(favorited ? '取消收藏' : '收藏')+resourceLabel" :aria-pressed="favorited"
            :disabled="favoriting" @click="toggleFavorite">
            <Star :size="18" :fill="favorited ? 'currentColor' : 'none'" />
          </UiButton>
          <a v-if="downloadUrl" :href="downloadUrl" class="ui-button icon" title="下载原文件" aria-label="下载原文件">
            <Download :size="17" />
          </a>
        </div>
      </div>
      <p class="study-overview-meta muted">
        <time :datetime="video.createdAt">{{ dateTime(video.createdAt) }}</time>
      </p>
      <p v-if="favoriteError" class="error-text" role="alert">{{ favoriteError }}</p>
      <component :is="audio ? 'div' : 'details'" :open="audio ? undefined : detailsOpen" @toggle="detailsOpen = ($event.currentTarget as HTMLDetailsElement).open">
        <summary v-if="!audio"><ChevronDown :size="15" /> 更多信息</summary>
        <dl class="study-overview-details">
          <template v-if="video.online"><dt>在线来源</dt><dd><a :href="video.online.url" target="_blank" rel="noopener noreferrer">{{ video.online.platform }} ↗</a></dd></template>
          <template v-if="!video.online || video.localFileKey"><dt>原文件</dt><dd>{{ video.originalFilename }}</dd></template>
          <template v-if="video.durationMs">
            <dt>时长</dt><dd>{{ timestamp(video.durationMs) }}</dd>
          </template>
          <template v-if="video.width && video.height">
            <dt>分辨率</dt><dd>{{ video.width }} × {{ video.height }}</dd>
          </template>
          <template v-if="!video.online || video.localFileKey"><dt>文件大小</dt><dd>{{ fileSize(video.sizeBytes) }}</dd></template>
          <template v-if="audio && video.audioSampleRate"><dt>采样率</dt><dd>{{ video.audioSampleRate.toLocaleString('zh-CN') }} Hz</dd></template>
          <template v-if="audio && video.audioChannels"><dt>声道</dt><dd>{{ video.audioChannels }} 声道</dd></template>
          <template v-if="video.tags?.length">
            <dt>标签</dt><dd>{{ video.tags.map(tag => tag.name).join(' · ') }}</dd>
          </template>
        </dl>
      </component>
    </div>
    <section class="study-overview-note">
      <div class="study-overview-title">
        <h3>{{ resourceLabel }}备注</h3>
        <UiButton v-if="!noteEditing" ref="noteButton" variant="icon" size="small" :title="'编辑'+resourceLabel+'备注'" :aria-label="'编辑'+resourceLabel+'备注'" @click="editNote"><Pencil :size="15" /></UiButton>
      </div>
      <form v-if="noteEditing" class="study-overview-note-form" @submit.prevent="saveNote">
        <textarea ref="noteField" v-model="noteDraft" :aria-label="resourceLabel+'备注'" rows="4" maxlength="15000" :disabled="noteSaving" />
        <p v-if="noteError" class="error-text" role="alert">{{ noteError }}</p>
        <div class="study-overview-actions">
          <UiButton size="small" :disabled="noteSaving" @click="finishNote">取消</UiButton>
          <UiButton size="small" type="submit" variant="primary" :disabled="noteSaving">保存备注</UiButton>
        </div>
      </form>
      <p v-else-if="video.note" class="study-overview-note-text">{{ video.note }}</p>
      <p v-else class="muted">暂无备注</p>
    </section>
    <slot name="extras" />
    </div>
    <section class="study-related" :aria-label="audio ? '目录中的资源' : '目录中的视频'">
      <h3>{{ audio ? '目录资源' : '目录视频' }}</h3>
      <nav class="study-folder-path" :aria-label="audio ? '目录资源路径' : '目录视频路径'">
        <Folder :size="15" aria-hidden="true" />
        <template v-for="segment in folderPath.slice(0, -1)" :key="segment.id">
          <button type="button" class="study-path-ancestor" :title="segment.name" @click="folderId=segment.id">{{ segment.name }}</button>
          <ChevronRight :size="13" aria-hidden="true" />
        </template>
        <UiSelect v-model="folderId" :display-label="folderPath.at(-1)?.name" :aria-label="audio ? '查看目录资源' : '查看目录视频'" title="切换目录">
          <option v-for="folder in folders" :key="folder.id" :value="folder.id">{{ folder.name }}</option>
        </UiSelect>
      </nav>
      <div class="directory-scroll" :key="folderId" tabindex="0" aria-label="目录列表">
      <p v-if="loading && page===1" class="muted" role="status">正在读取目录…</p>
      <div v-else-if="listError && page===1" class="study-related-error">
        <p role="alert" class="error-text">{{ listError }}</p>
        <UiButton size="small" @click="reload++">重试</UiButton>
      </div>
      <p v-else-if="!result.items.length" class="muted">这个目录暂无可播放资源。</p>
      <template v-else>
        <ul class="study-related-list">
          <li v-for="item in result.items" :key="item.id">
            <RouterLink :to="item.id === video.id ? route.fullPath : '/study/' + item.id"
              :class="['study-related-link', { selected:item.id===video.id }]"
              :aria-current="item.id === video.id ? 'page' : undefined">
              <MediaThumbnail class="study-related-thumb" :item="item"
                :duration="item.durationMs ? timestamp(item.durationMs) : undefined"
                :progress="item.durationMs && item.positionMs ? Math.min(100,item.positionMs / item.durationMs * 100) : undefined" />
              <div class="study-related-label">
                <strong>{{ item.title }}</strong>
                <small v-if="item.id===video.id">当前{{ resourceLabel }}</small>
                <small v-else-if="item.completed">已学完</small>
                <small v-else-if="item.positionMs">上次播放到 {{ timestamp(item.positionMs) }}</small>
              </div>
            </RouterLink>
          </li>
        </ul>
        <UiButton v-if="listError" @click="reload++">{{listError}} · 重试</UiButton>
        <MoreRows v-else :page="page" :total="result.total" :size="size" :busy="loading" @next="page++"/>
      </template>
      </div>
    </section>
  </section>
</template>

<style scoped>
.study-overview { display:flex; flex-direction:column; height:100%; min-height:0; min-width:0; gap:16px; padding:16px 14px; }
.study-overview-info { display:grid; gap:9px; min-width:0; }
.study-overview-info h2 { margin:0; font-size:1.15rem; overflow-wrap:anywhere; }
.study-overview-title { display:flex; justify-content:space-between; gap:9px; align-items:start; }
.study-overview-actions { display:flex; flex:none; align-items:center; gap:5px; }
.study-overview-meta { font-size:.84rem; }
.study-overview-info summary { display:inline-flex; align-items:center; gap:4px; border-radius:4px; color:var(--muted); font-size:.84rem; }
.study-overview-info summary::-webkit-details-marker { display:none; }
.study-overview-info details[open] summary svg { transform:rotate(180deg); }
.study-overview-details { display:grid; grid-template-columns:auto minmax(0,1fr); gap:6px 10px; margin:9px 0 0; font-size:.87rem; }
.study-overview-details dt { color:var(--muted); }
.study-overview-details dd { margin:0; overflow-wrap:anywhere; }
.study-overview-note,.study-related { min-width:0; display:grid; gap:8px; border-top:1px solid var(--border); padding-top:10px; }
.study-overview-note .study-overview-title { align-items:center; min-height:30px; }
.study-overview-note h3 { font-size:.92rem; }
.study-overview-note p { font-size:.87rem; }
.study-overview-note-text { white-space:pre-wrap; overflow-wrap:anywhere; }
.study-overview-note-form { display:grid; gap:8px; min-width:0; }
.study-overview-note-form .study-overview-actions { justify-content:flex-end; }
.overview-summary { display:grid; gap:14px; flex:0 1 auto; overflow:auto; min-height:0; overscroll-behavior:contain }
.study-related { flex:1; min-height:min(48%,145px); grid-template-rows:auto auto minmax(0,1fr) }
.directory-scroll { min-height:0; overflow:auto; overscroll-behavior:contain; scrollbar-gutter:stable }
.study-related h3 { margin:0; font-size:.92rem; }
.study-related-error { display:flex; flex-wrap:wrap; align-items:center; gap:8px; justify-content:space-between; }
.study-folder-path { display:flex; flex-wrap:wrap; align-items:center; gap:3px; min-height:30px; color:var(--muted); font-size:.81rem; }
.study-folder-path > svg { flex:none; }
.study-path-ancestor { max-width:100%; overflow:hidden; text-overflow:ellipsis; white-space:nowrap; padding:3px 4px; border-radius:4px; }
.study-folder-path :deep(.select-trigger) { max-width:100%; min-height:28px; min-width:0; border-color:transparent; background:transparent; padding:3px 4px; font-size:inherit; color:var(--text); }
.study-folder-path button:hover,.study-folder-path :deep(.select-trigger:hover) { background:var(--hover); color:var(--accent-ink); }
.study-related-list { display:grid; gap:5px; list-style:none; padding:0; margin:0; }
.study-related-link { display:grid; grid-template-columns:minmax(68px,34%) minmax(0,1fr); align-items:center; gap:9px; padding:5px; border-radius:8px; }
.study-related-link:hover { background:var(--hover); }
.study-related-link.selected { background:var(--accent-wash); }
.study-related-thumb { border-radius:6px; border:1px solid var(--border); overflow:hidden; }
.study-related-thumb.no-cover { border-color:transparent; row-gap:1px; }
.study-related-thumb.no-cover :deep(.media-glyph) { width:20px; height:20px; }
.study-related-thumb :deep(.thumb-duration) { bottom:3px; right:3px; font-size:.72rem; }
.study-related-thumb :deep(.thumbnail-progress) { position:absolute; bottom:0; height:2px; border-radius:0; }
.study-related-label { display:grid; gap:4px; min-width:0; }
.study-related-label strong { display:-webkit-box; overflow:hidden; -webkit-box-orient:vertical; -webkit-line-clamp:2; line-height:1.3; font-size:.88rem; overflow-wrap:anywhere; }
.study-related-link.selected small { color:var(--accent-ink); }
</style>
