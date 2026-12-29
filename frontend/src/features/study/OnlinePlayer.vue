<script setup lang="ts">
import {computed, ref, watch} from 'vue'
import { ArrowUpRight, FileInput, Link2, Sparkles, Square, RefreshCw, Crosshair } from 'lucide-vue-next'
import { api } from '../../api/http'
import { desktopLocalMedia, pickLocalMedia } from '../../app/localMedia'
import UiButton from '../../components/UiButton.vue'
import { useNotices } from '../../stores/notices'
import { useSession } from '../../stores/session'
import type { Video, OnlineVideo } from '../../types/model'
import OnlineVideoDialog from '../library/OnlineVideoDialog.vue'
import { formatTimecode, parseTimecode } from './timecode'
import { originalAt } from './onlineMedia'

const props=defineProps<{video:Video;source:OnlineVideo;position:number;opened:boolean;synced:boolean}>()
const emit=defineEmits<{updated:[];seek:[ms:number];import:[];recognize:[];close:[];reload:[]}>()
const session=useSession()
const notices=useNotices()
const time=ref('')
const attaching=ref(false)
const edit=ref(false)
const resolving=ref(false)
const short=computed(()=>/^https:\/\/(b23\.tv|v\.douyin\.com)\//.test(props.source.url))
watch(()=>props.position,value=>{ time.value=formatTimecode(value) },{immediate:true})
async function resolve(){
  resolving.value=true
  try{
    await api('/videos/'+props.video.id+'/online-link',{method:'PUT',body:{link:props.source.url,expandShortLink:true}})
    emit('updated')
  } catch(e){ notices.failed(e) }
  finally{ resolving.value=false }
}
function locate() {
  const ms = parseTimecode(time.value)
  if (ms === undefined || ms > 604800000) { notices.show('请输入有效时间，例如 02:15'); return }
  time.value = formatTimecode(ms)
  emit('seek', ms)
}

async function attach() {
  const account = session.user?.id
  if (!account || attaching.value) return
  attaching.value = true
  try {
    const files = await pickLocalMedia(account)
    if (!files?.length) return
    if (files.length !== 1) { notices.show('请只选择一个对应的本地视频'); return }
    const { key, filename, sizeBytes, durationMs } = files[0]
    await api('/videos/' + props.video.id + '/local-file', { method:'PUT', body:{ key, filename, sizeBytes, durationMs } })
    notices.show('已关联本地视频，可在简介中打开原站')
    emit('updated')
  } catch (e) { notices.failed(e) }
  finally { attaching.value = false }
}

</script>
<template>
  <div class="panel-head online-actions">
    <a :href="originalAt(source.url,position)" target="_blank" rel="noopener noreferrer" aria-label="原站打开" :title="source.platform+' · 原站打开或登录'">{{ source.platform }} <ArrowUpRight :size="14"/></a>
    <template v-if="short">
      <UiButton variant="ghost" size="small" :disabled="resolving" @click="resolve">{{ resolving?'正在解析…':'重新解析' }}</UiButton>
      <UiButton variant="ghost" size="small" @click="edit=true">补充完整链接</UiButton>
    </template>
    <form v-if="!synced && !short" class="position" @submit.prevent="locate">
      <input v-model="time" aria-label="学习位置" title="手动记录学习位置" placeholder="00:00" maxlength="14"/>
      <UiButton variant="icon" type="submit" aria-label="定位" title="定位到学习位置"><Crosshair :size="15"/></UiButton>
    </form>
    <span class="toolbar-spacer"/>
    <UiButton v-if="opened" variant="icon" title="重新加载播放器" aria-label="重新加载播放器" @click="emit('reload')"><RefreshCw :size="15"/></UiButton>
    <UiButton v-if="opened" variant="icon" title="关闭播放器" aria-label="关闭播放器" @click="emit('close')"><Square :size="15"/></UiButton>
    <UiButton v-if="desktopLocalMedia && !video.localFileKey" variant="icon" title="关联本地视频" aria-label="关联本地视频" :disabled="attaching" @click="attach"><Link2 :size="16"/></UiButton>
    <UiButton variant="icon" title="导入字幕" aria-label="导入字幕" @click="emit('import')"><FileInput :size="16"/></UiButton>
    <UiButton variant="ghost" size="small" @click="emit('recognize')"><Sparkles :size="15"/>在线识别</UiButton>
    <OnlineVideoDialog v-model="edit" :existing="video" @saved="emit('updated')"/>
  </div>
</template>
<style scoped>
.online-actions { display:flex; flex-wrap:wrap; gap:2px 4px; padding:3px 6px; font-size:13px; height:auto;flex:none }
.online-actions a,.position { display:inline-flex; align-items:center; gap:3px; color:var(--muted) }
.online-actions a { padding:4px 5px }
.online-actions a:hover { text-decoration:underline }
.online-actions .ui-button.icon {width:28px;height:30px}
.position input { width:76px;height:28px;font-size:13px;text-align:center;padding:0 4px;font-variant-numeric:tabular-nums;border-color:transparent;background:var(--soft) }
@media(max-width:540px){.online-actions{gap:1px}.position input{width:62px}}
</style>
