<script setup lang="ts">
import MediaGlyph from '../../components/MediaGlyph.vue'
import { isAudioFile } from '../../app/mediaFiles'
import { computed, ref } from 'vue'
import { ArrowUpRight, AudioLines, BookOpen, CalendarDays, Check, ChevronRight, ClipboardCheck, FileText, Folder, History, Search, Upload, Workflow } from 'lucide-vue-next'
import { fileSize, taskStageLabel, timestamp } from '../../app/format'
import ContextCover from '../../components/ContextCover.vue'
import AgentAttachmentPreview from './AgentAttachmentPreview.vue'
import AgentSubtitleFiles from './AgentSubtitleFiles.vue'
import { desktopLocalMedia } from '../../app/localMedia'
import AgentDocumentCard from './AgentDocumentCard.vue'
import AgentUserMessage from './AgentUserMessage.vue'
import AgentMarkdown from './AgentMarkdown.vue'
import AgentQuotes from './AgentQuotes.vue'
import type { ChatMessage } from './agentChat'

const props = defineProps<{ message: ChatMessage; chatId?: string; working?: boolean }>()
const toolNames: Record<string,string> = {
  LIST_DOCUMENTS:'查找文档', READ_DOCUMENT:'阅读文档', LIST_PLANS:'查找计划', PLAN_DETAILS:'查看学习路线',
  LOOKUP_WORD:'查询本地词库', SEARCH_LESSONS:'检索字幕讲解', TRANSLATE_SUBTITLES:'翻译现有字幕',
  LIST_WORDS:'查找收藏单词', LIST_FAVORITES:'查找收藏视频', SEARCH_NOTES:'搜索笔记', LIST_TASKS:'查看任务状态',
  LIST_TAGS:'查看标签', LIST_FILES:'列出附件', READ_FILE:'阅读附件', APPLY_CHANGES:'更新学习资料',
  SEARCH_VIDEOS:'查找资料库视频', LIBRARY_OVERVIEW:'统计资料库', LIST_VIDEOS:'读取视频列表',
  COUNT_VIDEOS:'统计视频', LIST_FOLDERS:'读取文件夹', FOLDER_CONTENTS:'查看目录内容', VIDEO_DETAILS:'查看视频详情',
  GET_VIDEO_DETAILS:'查看视频详情', STUDY_NOTES:'读取学习笔记', LIST_STUDY_NOTES:'读取学习笔记',
  RECENT_VIDEOS:'读取最近学习', READ_SUBTITLES:'读取字幕', FIND_SUBTITLES:'搜索字幕',
  SUMMARIZE_VIDEO:'总结视频', RECOGNIZE_VIDEO:'提交字幕识别', UPLOAD_VIDEO:desktopLocalMedia ? '链接本地资源' : '上传视频', IMPORT_SUBTITLES:'导入字幕',
  SUMMARIZE_ATTACHMENT:'整理学习附件', WRITE_DOCUMENT:'整理文档', ANSWER:'整理学习回答',
  SCAN_RECOGNITION_FOLDER:'扫描目录的字幕状态', BATCH_RECOGNIZE:'批量提交字幕识别',
  LEARNING_ANALYSIS:'分析最近学习', STUDY_PROGRESS:'读取学习进度', STUDY_MATERIALS:'统计学习笔记与收藏',
  VIDEO_VOCABULARY:'查看视频词汇',
  FIND_LOCAL_SOURCE:'查找本地源文件', RELINK_FOLDER:'批量重新链接', FAVORITE_VIDEO:'收藏视频', UNFAVORITE_VIDEO:'取消收藏视频',
  PRACTICE_ROUNDS:'读取自测记录',
  CREATE_PRACTICE:'创建自测', CREATE_PLAN:'创建学习计划',
  MODEL_RETRY:'重试模型请求',
}
const stages: Record<string,string> = {
  planning:'分析任务', PLAN:'分析任务', PLANNING:'分析任务', STARTED:'开始执行', SUCCESS:'成功',
  FAILED:'失败', CANCELLED:'已停止', COMPLETE:'成功', RUNNING:'执行中', RESULT:'执行结果', DENIED:'已拒绝', WAITING:'等待继续', RETRYING:'准备重试',
}
const toolIcons: Record<string,typeof Workflow> = {
  READ_SUBTITLES:BookOpen, STUDY_NOTES:BookOpen, STUDY_PROGRESS:BookOpen, SUMMARIZE_ATTACHMENT:FileText,
  WRITE_DOCUMENT:FileText, LIST_FOLDERS:Folder, FOLDER_CONTENTS:Folder, SEARCH_VIDEOS:Search,
  FIND_SUBTITLES:Search, LIBRARY_OVERVIEW:Search, SCAN_RECOGNITION_FOLDER:Search, UPLOAD_VIDEO:Upload,
  RECOGNIZE_VIDEO:AudioLines, BATCH_RECOGNIZE:AudioLines,
  CREATE_PRACTICE:ClipboardCheck, CREATE_PLAN:CalendarDays,
}
function object(value: unknown) {
  return value && typeof value==='object' && !Array.isArray(value) ? value as Record<string,unknown> : {}
}
function text(value: unknown) { return typeof value==='string' ? value : '' }
function id(value: unknown) { return /^\d+$/.test(String(value)) ? String(value) : '' }
function number(value: unknown) { return typeof value==='number' && Number.isFinite(value) ? value : undefined }
function cover(value: unknown) {
  const url=text(value)
  return /^\/api\/v1\/media\/\d+\/content(?:\?[\w.%=&-]+)?$/.test(url) ? url : undefined
}
const details = computed(()=>object(props.message.details))
const result = computed(()=>object(details.value.result))
const practices = computed(()=>{
  const data = details.value.practiceRoundId || details.value.practices ? details.value : result.value
  const rows = Array.isArray(data.practices) ? data.practices : [data]
  return rows.flatMap(value=>{
    const row=object(value)
    const round=id(row.practiceRoundId)
    return round ? [{round, title:text(row.title), count:number(row.questionCount)}] : []
  })
})
const plan = computed(()=>{
  const data = details.value.planId ? details.value : result.value
  const planId = id(data.planId)
  const startDate = text(data.startDate)
  const dueDate = text(data.dueDate)
  return planId ? { planId, title:text(data.title), startDate, dueDate } : undefined
})
const resourceLinks = computed(()=>['documents','plans'].flatMap(group=>{
  const rows=details.value[group]
  if (!Array.isArray(rows)) return []
  return rows.slice(0,12).flatMap(row=>{
    const item=object(row), key=id(item.id)
    if (!key) return []
    const doc=group==='documents'
    return [{key:group+key,title:text(item.title),doc,to:doc?'/documents/'+key:{path:'/plans',query:{plan:key,date:text(item.startDate)||undefined}}}]
  })
}))
const taskReferences = computed(()=>{
  const data = result.value.tasks ?? details.value.tasks
  const rows = new Map<string,string>()
  for (const item of Array.isArray(data) ? data : []) {
    const row = object(item)
    const taskId = id(row.taskId ?? row.id)
    if (taskId) rows.set(taskId,text(row.title))
  }
  const single = id(result.value.taskId ?? details.value.taskId)
  if (single && !rows.has(single)) rows.set(single,'')
  return [...rows].map(([id,title])=>({id,title}))
})
const mainVideoId = computed(()=>id(result.value.videoId ?? details.value.videoId))
const mainSource = computed(()=>({
  id:mainVideoId.value,locateLocal:false,recognizeAudio:false,onlineSetup:undefined,audio:false,
  title:text(details.value.videoTitle) || text(result.value.videoTitle) || '打开视频',
  coverUrl:cover(details.value.coverUrl ?? result.value.coverUrl),
  durationMs:number(details.value.durationMs ?? result.value.durationMs),
  trackId:id(details.value.trackId),positionMs:number(details.value.positionMs),
}))
const videos = computed(()=>{
  const data=result.value.videos ?? details.value.videos
  const rows = Array.isArray(data) ? data.map(object).flatMap(row => {
    const key=id(row.id ?? row.videoId)
    return key ? [{id:key,title:text(row.title)||text(row.name)||'打开视频',coverUrl:cover(row.coverUrl),
      onlineSetup:row.recognizeOnline===true ? {recognize:'online',strength:text(row.strength),spoken:text(row.language),translateTo:text(row.targetLanguage)} : undefined,
      durationMs:number(row.durationMs),locateLocal:row.locateLocal===true,recognizeAudio:row.recognizeAudio===true,audio:row.mediaKind==='AUDIO',trackId:id(row.trackId),positionMs:number(row.positionMs)}] : []
  }) : []
  return mainSource.value.id && !rows.some(video=>video.id===mainSource.value.id) ? [mainSource.value,...rows] : rows
})
const folders = computed(()=>{
  const data=result.value.folders ?? details.value.folders
  return Array.isArray(data) ? data.map(object).flatMap(row => {
    const key=id(row.id ?? row.folderId)
    return key ? [{id:key,name:text(row.name)||'文件夹',path:text(row.path)}] : []
  }).slice(0,12) : []
})
const showAllReferences = ref(false)
const visibleTasks = computed(()=>showAllReferences.value ? taskReferences.value : taskReferences.value.slice(0,6))
const visibleVideos = computed(()=>showAllReferences.value ? videos.value : videos.value.slice(0,Math.max(1,12-visibleTasks.value.length-folders.value.length)))
const otherReferences = computed(()=>taskReferences.value.length+videos.value.length-visibleTasks.value.length-visibleVideos.value.length)
const batchIssues = computed(()=>['skipped','failed'].flatMap(kind=>{
  const rows = result.value[kind] ?? details.value[kind]
  return Array.isArray(rows) ? rows.map(object).map(row=>({kind,videoId:id(row.videoId),title:text(row.title),reason:text(row.reason)})) : []
}))
const toolKey = computed(()=>text(details.value.tool))
const tool = computed(()=>toolNames[toolKey.value] || taskStageLabel(toolKey.value,details.value.mediaKind) || stages[text(details.value.stage)] || props.message.text || '执行记录')
const stage = computed(()=>text(details.value.status) || text(details.value.stage))
const status = computed(()=>stage.value==='RUNNING' && !props.working ? '结果未记录' : stages[stage.value])
const succeeded = computed(()=>['COMPLETE','SUCCESS'].includes(stage.value))
const running = computed(()=>props.working && ['STARTED','RUNNING','PLANNING'].includes(stage.value))
const cues = computed(()=>{
  const data=result.value.cues ?? details.value.cues
  if (!Array.isArray(data)) return []
  return data.map(object).flatMap(cue=>typeof cue.startMs==='number'
    ? [{startMs:Math.max(0,cue.startMs),endMs:number(cue.endMs),text:text(cue.text),translation:text(cue.translation),videoTitle:text(cue.videoTitle),
      videoId:id(cue.videoId)||mainVideoId.value,trackId:id(cue.trackId)||mainSource.value.trackId}] : []).slice(0,12)
})
const fields: Record<string,string> = {
  page:'页码', query:'搜索条件', resourceId:'资源编号', source:'资料来源', language:'源语言', targetLanguage:'目标语言', strength:'思考强度',
  startMs:'片段开始', endMs:'片段结束', attachmentCount:'附件数量', model:'基座模型',
  total:'结果数量', count:'处理数量', sampled:'使用的字幕条数', taskId:'任务编号', trackId:'字幕轨道编号',
  documentTitle:'生成的文档', segmentCount:'已保存字幕', progress:'任务进度',
  folderName:'目录', eligible:'可识别', active:'已有运行任务', hasSubtitles:'已有字幕或草稿', mediaNotReady:'视频未就绪',
  submittedCount:'已提交', skippedCount:'已跳过', failedCount:'提交失败', modelIdentifier:'基座模型',
  videoTitle:'视频', errorCode:'错误代码', attempt:'即将尝试次数', windowDays:'时间范围', videoCount:'学习视频', markedCompleted:'已完成',
  inProgress:'进行中', withoutSavedPosition:'无播放位置', newNotes:'新增笔记', newWordFavorites:'新增单词收藏',
  newLineFavorites:'新增台词收藏', wordsInReview:'复习中的单词', roundsWithActivity:'自测记录', submittedRounds:'已提交自测',
  correct:'答对', incorrect:'答错', known:'认识', unknown:'不认识', revealed:'查看答案',
  title:'名称', requested:'目标题数', questionCount:'实际题数', practiceRoundId:'自测编号',
  planId:'计划编号', startDate:'开始日期', dueDate:'结束日期', subplanCount:'子计划数',
  eligibleWords:'可用词汇', vocabularyLevels:'词表', sources:'题源', modes:'题型', levelCodes:'词表', topicCodes:'主题', videoIds:'资源编号',
}
const values: Record<string,string> = { FAST:'极速', BALANCED:'均衡', PRECISE:'精细',
  LIBRARY:'资料库', VIDEO:'视频字幕', ATTACHMENTS:'附件', BRIEF:'对话中的要求',
  DICTIONARY:'公共词库', VIDEO_WORDS:'视频词汇', FAVORITE_WORDS:'收藏单词', FAVORITE_LINES:'收藏台词',
  'en-zh':'英文选中文', 'zh-en':'中文选英文', fill:'首字母填空', self:'认识判断',
}
function describe(data: unknown) {
  return Object.entries(object(data)).flatMap(([key,value])=>{
    if (!(key in fields)) return []
    if (Array.isArray(value)) {
      const labels = value.filter((item):item is string=>typeof item==='string')
      return labels.length ? [{label:fields[key],value:labels.map(item=>values[item] || item).join('、')}] : []
    }
    if ((typeof value!=='number' && typeof value!=='string') || value==='') return []
    const shown = (key==='startMs' || key==='endMs') && typeof value==='number' ? timestamp(value)
      : key==='progress' ? value+'%' : key==='windowDays' ? value+' 天' : key==='attempt' ? '第 '+value+' 次' : values[String(value)] || String(value)
    return [{label:fields[key],value:shown}]
  })
}
const inputs = computed(()=>{
  const input = object(details.value.input)
  return describe({...input,...object(input.settings)})
})
const outputs = computed(()=>describe(details.value.output))
const target = computed(()=>{
  const input = object(details.value.input)
  const output = object(details.value.output)
  return text(input.query) || text(input.folderName) || text(output.videoTitle) || text(output.folderName)
})
const outputMessage = computed(()=>{
  const value = text(object(details.value.output).message)
  if (value) return value
  return !details.value.callId && !running.value && props.message.text!==tool.value && !props.message.text.startsWith('已完成')
    ? props.message.text : ''
})
const outputRows = computed(()=>{
  const output = object(details.value.output)
  const labels: Record<string,string> = { videos:'视频', folders:'目录', recentVideos:'最近学习', cues:'摘录', tasks:'任务' }
  return Object.entries(labels).flatMap(([key,label])=>{
    const rows = output[key]
    if (!Array.isArray(rows)) return []
    const items = rows.slice(0,12).map(object).flatMap(row=>{
      const value = text(row.text) || text(row.title) || text(row.name)
      if (!value) return []
      return [{ value, time:number(row.startMs), translation:text(row.translation), taskId:id(row.taskId) }]
    })
    return items.length ? [{label,items}] : []
  })
})
const document = computed(()=>object(details.value.document))
const documentTitle = computed(()=>text(document.value.title) || '学习文档')
const markdown = computed(()=>text(document.value.markdown))
const referencedText = computed(()=>{
  const data = details.value.notes ?? result.value.notes
  return Array.isArray(data) ? data.map(object).flatMap(note => {
    const excerpt = text(note.excerpt ?? note.content ?? note.text)
    if (!excerpt) return []
    return [{title:text(note.title ?? note.videoTitle)||'学习笔记',excerpt,videoId:id(note.videoId),
      startMs:number(note.startMs),trackId:id(note.trackId)}]
  }).slice(0,8) : []
})
const allFiles = ref(false)
const shownFiles=computed(()=>allFiles.value ? props.message.attachments : props.message.attachments?.slice(0,6))
</script>

<template>
  <AgentUserMessage v-if="message.role==='USER'" :text="message.text">
    <ul v-if="message.attachments?.length" class="agent-message-files" aria-label="附件">
      <li v-for="(file,index) in shownFiles" :key="file.name+index">
        <AgentAttachmentPreview v-if="file.kind!=='VIDEO' && chatId" :chat-id="chatId" :message-id="message.id" :index="index" :attachment="file" />
        <span v-else class="agent-file-chip"><MediaGlyph :audio="isAudioFile(file.name)" :size="15" /><span>{{ file.name }}</span><small>{{ fileSize(file.size) }}</small></span>
      </li>
    </ul>
    <button v-if="message.attachments && message.attachments.length>6" type="button" class="file-toggle" :aria-expanded="allFiles" @click="allFiles=!allFiles">
      {{ allFiles ? '收起附件' : '显示全部 '+message.attachments.length+' 个附件' }}
    </button>
  </AgentUserMessage>

  <article v-else :class="message.role==='TOOL' ? 'agent-event' : 'agent-reply'"
    :aria-label="message.role==='TOOL' ? '工具执行记录' : undefined">
    <details v-if="message.role==='TOOL'">
      <summary>
        <component :is="toolIcons[toolKey] || Workflow" :size="15" aria-hidden="true" />
        <span class="agent-event-label" :class="{'agent-sweep':running}">
          <span>{{ tool }}</span><span v-if="target" class="agent-event-target" :title="target">{{ target }}</span>
        </span>
        <small v-if="status && !succeeded && status!==tool" :class="{'error-text':stage==='FAILED'}">{{ status }}</small>
        <ChevronRight :size="13" class="agent-event-chevron" aria-hidden="true" />
      </summary>
      <div class="agent-event-content">
        <section v-if="inputs.length" class="agent-tool-fields" aria-label="调用参数">
          <strong>输入</strong>
          <dl><template v-for="item in inputs" :key="item.label"><dt>{{ item.label }}</dt><dd>{{ item.value }}</dd></template></dl>
        </section>
        <section v-if="!running || outputMessage || outputs.length || outputRows.length" class="agent-tool-fields agent-tool-output" aria-label="返回结果" tabindex="0">
          <strong>输出</strong>
          <p v-if="outputMessage">{{ outputMessage }}</p>
          <dl v-if="outputs.length"><template v-for="item in outputs" :key="item.label"><dt>{{ item.label }}</dt><dd>{{ item.value }}</dd></template></dl>
          <div v-for="group in outputRows" :key="group.label" class="agent-tool-entries">
            <span>{{ group.label }}</span>
            <ul>
              <li v-for="(item,index) in group.items" :key="index">
                <time v-if="item.time!=null">{{ timestamp(item.time) }} </time>{{ item.value }}
                <span v-if="item.translation" class="agent-tool-translation">{{ item.translation }}</span>
                <RouterLink target="_blank" rel="noopener" v-if="item.taskId" :to="{path:'/tasks',query:{task:item.taskId}}">查看任务</RouterLink>
              </li>
            </ul>
          </div>
          <AgentQuotes :cues="cues" :notes="referencedText" />
          <p v-if="!outputMessage && !outputs.length && !outputRows.length && !cues.length && !referencedText.length">无输出</p>
        </section>
        <footer v-if="status" :class="{'error-text':stage==='FAILED'}">
          <Check v-if="succeeded" :size="14" aria-hidden="true" />{{ status }}
        </footer>
      </div>
    </details>
    <template v-else>
      <AgentMarkdown collectible v-if="message.text" :text="message.text" />
      <AgentSubtitleFiles v-if="details.subtitleFiles" :rows="details.subtitleFiles" />
      <AgentDocumentCard v-if="markdown && chatId" :chat-id="chatId" :message-id="message.id" :title="documentTitle" :markdown="markdown" />
      <AgentQuotes :cues="cues" :notes="referencedText" />
    </template>

    <ul v-if="message.role!=='TOOL' && (practices.length || plan || resourceLinks.length || videos.length || folders.length || taskReferences.length)" class="agent-references" aria-label="任务引用">
      <li v-for="practice in practices" :key="practice.round">
        <RouterLink target="_blank" rel="noopener" class="agent-reference" :to="{path:'/practice',query:{round:practice.round}}">
          <span class="agent-reference-icon"><ClipboardCheck :size="17" aria-hidden="true" /></span>
          <div><strong>开始答题</strong><small>{{ [practice.title, practice.count == null ? '' : practice.count+' 题'].filter(Boolean).join(' · ') }}</small></div>
          <ArrowUpRight :size="15" aria-hidden="true" />
        </RouterLink>
      </li>
      <li v-if="plan">
        <RouterLink target="_blank" rel="noopener" class="agent-reference" :to="{path:'/plans',query:{plan:plan.planId,date:plan.startDate || undefined}}">
          <span class="agent-reference-icon"><CalendarDays :size="17" aria-hidden="true" /></span>
          <div><strong>查看计划</strong><small>{{ [plan.title, [plan.startDate,plan.dueDate].filter(Boolean).join(' 至 ')].filter(Boolean).join(' · ') }}</small></div>
          <ArrowUpRight :size="15" aria-hidden="true" />
        </RouterLink>
      </li>
      <li v-for="link in resourceLinks" :key="link.key">
        <RouterLink target="_blank" rel="noopener" class="agent-reference" :to="link.to">
          <span class="agent-reference-icon"><component :is="link.doc ? FileText : CalendarDays" :size="17" aria-hidden="true" /></span>
          <div><strong>{{ link.title }}</strong><small>{{ link.doc ? '打开文档' : '查看计划' }}</small></div>
          <ArrowUpRight :size="15" aria-hidden="true" />
        </RouterLink>
      </li>
      <li v-for="video in visibleVideos" :key="video.id">
        <RouterLink target="_blank" rel="noopener" class="agent-reference" :to="{path:'/study/'+video.id,query:{at:video.positionMs,track:video.trackId || undefined,locate:video.locateLocal ? '1' : undefined,recognize:video.recognizeAudio ? 'audio' : undefined,...video.onlineSetup}}">
          <ContextCover class="agent-reference-cover" :url="video.coverUrl" :audio="video.audio" />
          <div><strong>{{ video.title }}</strong><small>{{ video.onlineSetup ? '打开在线识别，分享标签页声音' : video.locateLocal ? '查找或重新定位源文件' : video.recognizeAudio ? '打开音频识别设置' : (video.audio ? '音频' : '视频')+(video.durationMs ? ' · '+timestamp(video.durationMs) : '') }}</small></div>
          <ArrowUpRight :size="15" aria-hidden="true" />
        </RouterLink>
      </li>
      <li v-for="folder in folders" :key="'folder-'+folder.id">
        <RouterLink target="_blank" rel="noopener" class="agent-reference" :to="'/library/'+folder.id">
          <span class="agent-reference-icon"><Folder :size="17" aria-hidden="true" /></span>
          <div><strong>{{ folder.name }}</strong><small>{{ folder.path || '资料库文件夹' }}</small></div>
          <ArrowUpRight :size="15" aria-hidden="true" />
        </RouterLink>
      </li>
      <li v-for="task in visibleTasks" :key="'task-'+task.id">
        <RouterLink target="_blank" rel="noopener" class="agent-reference" :to="{path:'/tasks',query:{task:task.id}}">
          <span class="agent-reference-icon"><History :size="17" aria-hidden="true" /></span>
          <div><strong>{{ task.title || '查看任务进度' }}</strong><small>{{ task.title ? '查看字幕识别进度' : '任务中心' }}</small></div>
          <ArrowUpRight :size="15" aria-hidden="true" />
        </RouterLink>
      </li>
    </ul>
    <button v-if="message.role!=='TOOL' && (otherReferences || showAllReferences)" class="agent-reference-more bare-link" type="button"
      :aria-expanded="showAllReferences" @click="showAllReferences=!showAllReferences">
      {{ showAllReferences ? '收起部分引用' : '显示其余 '+otherReferences+' 项引用' }}
    </button>
    <details v-if="batchIssues.length" class="agent-batch-issues">
      <summary>本批明细 · {{ batchIssues.length }} 项未提交</summary>
      <ul>
        <li v-for="(issue,index) in batchIssues" :key="issue.kind+'-'+issue.videoId+'-'+index">
          <strong>{{ issue.title }}</strong> · {{ issue.reason }}
        </li>
      </ul>
    </details>
  </article>
</template>

<style scoped>
.file-toggle { padding:3px 6px; font-size:.8rem; color:var(--muted); }
.file-toggle:hover { text-decoration:underline; }
.agent-message-files { max-height:25dvh; overflow:auto; display:flex; justify-content:flex-end; flex-wrap:wrap; max-width:100%; gap:6px; padding:0; margin:0; list-style:none; }
.agent-message-files li { min-width:0; max-width:100%; }
.agent-file-chip { display:flex; align-items:center; min-width:0; gap:7px; padding:7px 9px; border-radius:8px; background:var(--soft); font-size:.82rem; }
.agent-file-chip span { min-width:0; max-width:min(260px,40vw); overflow:hidden; text-overflow:ellipsis; white-space:nowrap; }
.agent-file-chip svg,.agent-file-chip small { flex:none; color:var(--muted); }
.agent-reply { min-width:0; }
.agent-reply .agent-references { margin-top:12px; }
.agent-reference-more,.agent-batch-issues { margin-top:8px; font-size:.88rem; }
.agent-batch-issues ul { max-block-size:220px; padding:6px 12px; overflow:auto; }
.agent-event { min-width:0; color:var(--muted); }
.agent-event summary { display:flex; align-items:center; gap:8px; width:fit-content; max-width:100%; min-height:29px; padding-inline:3px 8px; border-radius:6px; list-style:none; font-size:.85rem; cursor:pointer; }
.agent-event summary:hover { background:var(--hover); color:var(--text); }
.agent-event summary :is(svg,small) { flex:none; }
.agent-event summary::-webkit-details-marker { display:none; }
.agent-event-label { display:flex; min-width:0; gap:8px; align-items:baseline; }
.agent-event-label span { min-width:0; overflow:hidden; text-overflow:ellipsis; white-space:nowrap; }
.agent-event-label .agent-event-target { opacity:.75; }
.agent-event details[open] .agent-event-chevron { transform:rotate(90deg); }
.agent-event-content { margin:4px 0 6px; padding:10px 13px 9px; border-radius:9px; background:var(--soft); font-size:.83rem; overflow-wrap:anywhere; line-height:1.55; }
.agent-event-content p { margin:0; white-space:pre-wrap; }
.agent-event-content dl { display:grid; grid-template-columns:minmax(0,auto) minmax(0,1fr); gap:3px 12px; margin:4px 0 0; }
.agent-event-content dd { margin:0; color:var(--text); }
.agent-tool-fields + .agent-tool-fields { border-block-start:1px solid var(--border); margin-top:8px; padding-top:7px; }
.agent-tool-fields > strong { color:var(--text); font-weight:600; display:block; margin-bottom:3px; }
.agent-tool-output { max-height:220px; overflow:auto; scrollbar-width:thin; }
.agent-tool-entries { margin-top:5px; }
.agent-tool-entries ul { margin:1px 0 0; padding-inline-start:17px; color:var(--text); }
.agent-tool-entries li + li { margin-top:3px; }
.agent-tool-entries time,.agent-tool-translation { color:var(--muted); }
.agent-tool-translation { display:block; }
.agent-tool-entries a { margin-inline-start:8px; color:var(--accent-ink); }
.agent-event-content footer { display:flex; gap:4px; align-items:center; justify-content:flex-end; margin-top:6px; font-size:.78rem; }
.agent-references { display:grid; grid-template-columns:repeat(auto-fit,minmax(min(230px,100%),1fr)); list-style:none; gap:6px; margin:7px 0 0; padding:0; width:min(620px,100%); }
.agent-references li { min-width:0; }
.agent-reference { min-height:54px; padding:7px 9px; display:flex; align-items:center; gap:8px; border-radius:9px; background:var(--soft); color:var(--text); text-decoration:none; }
.agent-reference:hover { background:var(--hover); }
.agent-reference > div { display:grid; flex:1; min-width:0; gap:2px; }
.agent-reference :is(strong,small) { overflow:hidden; text-overflow:ellipsis; white-space:nowrap; }
.agent-reference strong { font-size:.87rem; }
.agent-reference small,.agent-reference > svg { color:var(--muted); }
.agent-reference > svg { flex:none; }
.agent-reference-cover { width:66px; }
.agent-reference-icon { display:grid; flex:none; place-items:center; width:34px; height:34px; border-radius:7px; background:var(--accent-wash); color:var(--accent-ink); }
.agent-sweep { background:linear-gradient(105deg,var(--muted) 36%,var(--text) 48%,var(--accent-ink) 52%,var(--muted) 64%); background-size:275% 100%; background-clip:text; color:transparent; animation:agent-sweep 3s ease-in-out infinite; }
@keyframes agent-sweep { 0%,16% { background-position:100% 0; } 66%,100% { background-position:0 0; } }
@media (prefers-reduced-motion:reduce) { .agent-sweep { color:var(--muted); background:none; animation:none; } }
</style>
