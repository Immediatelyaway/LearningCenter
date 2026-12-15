import type { CheckedImport } from './audit'
import { applySuggestions, type Suggestion } from './organize'
import type { PageTranscript } from './vision'

export type Review = {
  original:CheckedImport
  suggestions:Suggestion[]
  accepted:number[]
  agent?:boolean
  message?:string
}
export type ImportItem = {
  file:File; error?:string; status?:string; review?:Review; pages?:PageTranscript[]; task?:import('./vision').ScanTask
  warnings?:string[]; result?:import('../model').DocumentInfo
}
export function reviewedDoc(review:Review){
  const {original,suggestions,accepted}=review
  const keep=new Set(accepted)
  return applySuggestions(original.doc,original.format,suggestions.filter(item=>keep.has(item.index)),original.pageBlocks,original.protectedBreaks)
}
export const riskyWarning=(message:string)=>/未提取|无文字|没有可提取|跳过|未展开|失真|无法读取|缺少文字|扫描页|扫描件|没有文字层|未导入这些页面|无可提取|无法确认的字符|正文缺失|未保留|未导入。|简化为|无法还原|已简化|已提取为可编辑文本|不规则|级显示|无法提取字体|无法渲染|超过嵌入上限|原始读取顺序/.test(message)
export const risky=(source:CheckedImport)=>source.checks.some(item=>item.issue) || source.warnings.some(riskyWarning)

