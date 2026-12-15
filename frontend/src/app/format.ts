export function timestamp(ms = 0) {
  const seconds = Math.max(0, Math.floor(ms / 1000))
  const h = Math.floor(seconds / 3600)
  const m = String(Math.floor(seconds / 60) % 60).padStart(2, '0')
  const s = String(seconds % 60).padStart(2, '0')
  return h ? `${h}:${m}:${s}` : `${m}:${s}`
}
export function fileSize(value = 0) {
  const unit = ['B', 'KB', 'MB', 'GB', 'TB']
  const index = value ? Math.min(unit.length - 1, Math.floor(Math.log(value) / Math.log(1024))) : 0
  return `${Number((value / 1024 ** index).toFixed(index ? 1 : 0))} ${unit[index]}`
}
export function dateTime(value?: string) {
  return value ? new Intl.DateTimeFormat('zh-CN', { dateStyle: 'medium', timeStyle: 'short' }).format(new Date(value)) : '—'
}
export const taskStatus: Record<string, string> = { QUEUED: '等待中', RUNNING: '进行中', SUCCEEDED: '已完成', CANCEL_REQUESTED: '正在取消', CANCELLED: '已取消', FAILED: '失败' }
export const taskStage: Record<string, string> = { PREPARING: '准备媒体', AGENT_EVIDENCE: '识别音视频', ASR_LOCAL_FALLBACK: '语音转写', AGENT_RECOGNITION: '整理对白', AGENT_VERIFY: '复核语音', AGENT_REVIEW: '复核字幕', ASR: '语音识别', OCR: '画面识别', FUSION: '合并结果', CORRECTION: '校对字幕', TRANSLATION: '生成译文', FINALIZING: '保存字幕', MERGING: '合并文件', PROBING: '读取媒体信息', TRANSCODING: '转换媒体格式', WAVEFORM: '生成音频波形', COVER: '生成封面' }
export function taskStageLabel(stage: string, mediaKind?: unknown) {
  if (stage==='DOCUMENT_LIMIT') return '供应商限流，等待重试'
  if (stage==='DOCUMENT_TIMEOUT') return '模型超时，等待重试'
  if (stage==='DOCUMENT_NETWORK') return '连接异常，等待重试'
  if (stage==='DOCUMENT_SCAN') return '识别文档'
  if (mediaKind==='AUDIO') {
    if (stage==='AGENT_EVIDENCE') return '分段转写音频'
    if (stage==='AGENT_RECOGNITION') return '校对文字与断句'
  }
  return taskStage[stage]
}
export const mediaStatus: Record<string, string> = { READY: '可播放', PENDING: '等待处理', QUEUED: '等待处理', PROCESSING: '处理中', FAILED: '处理失败', UPLOADING: '上传中' }
export const subtitleStatus: Record<string, string> = { READY: '有字幕', DRAFT: '草稿字幕', PARTIAL: '部分字幕', NONE: '无字幕', MISSING: '无字幕' }

export function relativeTime(value?: string) {
  if (!value) return ''
  const parsed = Date.parse(value)
  if (!Number.isFinite(parsed)) return ''
  const minutes = Math.round((parsed - Date.now()) / 60_000)
  const formatter = new Intl.RelativeTimeFormat('zh-CN', {numeric:'auto'})
  if (Math.abs(minutes) < 1) return '刚刚'
  if (Math.abs(minutes) < 60) return formatter.format(minutes,'minute')
  const hours = Math.round(minutes / 60)
  return Math.abs(hours) < 24 ? formatter.format(hours,'hour') : formatter.format(Math.round(hours / 24),'day')
}
