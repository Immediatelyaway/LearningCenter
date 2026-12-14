import { Activity, BarChart3, BookOpenText, CalendarDays, Captions, ClipboardCheck, Clock3, FileDown, FolderOpen, Search, Upload } from 'lucide-vue-next'
import { desktopLocalMedia } from '../../app/localMedia'
export { useLibrary } from '../../stores/library'
export { useUploads } from '../../stores/uploads'
export { isReadingFile } from '../reading/model'
export { useDocumentIntake } from '../reading/documentIntake'
export const workspaceMedia = true
export const agentName = '映语智能体'

export const quickActions = [
  { title:'生成自测', icon:ClipboardCheck, prompt:'帮我随机生成20个雅思单词测试的题' },
  { title:'创建计划', icon:CalendarDays, prompt:'创建一个从今天开始、持续 7 天的英语学习计划' },
  { title:'分析学习', icon:Activity, prompt:'分析我的最近学习情况' },
  { title:desktopLocalMedia ? '添加资源' : '上传视频', icon:Upload, prompt:'上传视频', pickFile:true },
]
export const moreActions = [
  { title:'查阅文档', icon:BookOpenText, prompt:'列出文档' },
  { title:'计划进度', icon:Clock3, prompt:'查看计划列表' },
  { title:'收藏单词', icon:BookOpenText, prompt:'查看生词本' },
  { title:'阅读附件', icon:FileDown, prompt:'列出附件', pickFile:true },
  { title:'整理资料', icon:FolderOpen, prompt:'查找视频「视频名称」，然后新建文件夹「复习」，把视频移入并添加标签「待复习」', example:'视频名称' },
  { title:'视频词汇自测', icon:ClipboardCheck, prompt:'用「视频名称」生成 10 道六级和雅思词汇自测',
    example:'视频名称' },
  { title:'资料库统计', icon:BarChart3, prompt:'目前我有多少视频？' },
  { title:'导入字幕', icon:Captions, prompt:'帮我导入字幕', pickFile:true },
  { title:'识别字幕', icon:Captions, prompt:'识别字幕：' },
  { title:'总结视频', icon:BookOpenText, prompt:'总结视频：' },
  { title:'搜索台词', icon:Search, prompt:'在台词中搜索 make progress', example:'make progress' },
  { title:'浏览资料库', icon:FolderOpen, prompt:'浏览资料库' },
  { title:'最近学习', icon:Clock3, prompt:'查看最近学习' },
  { title:'导出视频清单', icon:FileDown, prompt:'导出资料库视频清单为 Word' },
]
export { default as LibraryVideoPicker } from '../library/LibraryVideoPicker.vue'
