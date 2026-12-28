import type { ChatMessage } from './agentChat'

// A retry re-submits the user's goal through normal planning and approval.
// Decisions and assistant output must never supply a path or grant access.
export function recentRelink(messages:ChatMessage[]) {
  for (let i=messages.length-1;i>=0;i--) {
    const message=messages[i]
    if(message.role!=='USER' || (message.details as {phase?:string})?.phase==='DECISION') continue
    const text=message.text.trim()
    if(retryRelink(text) || /^(decline|approve|批准|跳过|先跳过|已选择本地目录并完成匹配)$/.test(text)) continue
    return /重新(?:链接|连接|定位)|重连|恢复链接|relink/i.test(text) && !message.attachments?.length ? text : ''
  }
  return ''
}

export function retryRelink(text:string) {
  return /^(?:再次执行|再执行一次|重新执行|重试|再试一次|重新尝试|retry|try again)[。！!]?$/i.test(text)
}

export function windowsFolder(text:string) {
  const paths=text.match(/[a-z]:\\[^:\r\n"“”「」<>|?*，。；]+/ig)
  if(paths?.length!==1)return ''
  const path=paths[0].trim().replace(/[,'\x60]+$/,'')
  return /\.(?:mp4|mov|webm|mkv|m4v|srt|vtt)$/i.test(path)?'':path
}
