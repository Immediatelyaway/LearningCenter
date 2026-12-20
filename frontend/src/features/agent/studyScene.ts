import { windowsDesktop } from '../../app/windowsDesktop'
import type { PickedLocalMedia } from '../../app/localMedia'

export type StudyScene = {
  id:string; title:string; time?:string; caption?:string; before?:string; after?:string
  selection?:string; playback?:string; player?:boolean; capturedAt?:number
}
type Snapshot = { account:string; scene:StudyScene; at:number }
let latest:Snapshot | undefined
// Only in memory. Share on leaving a study tab, never store captions in localStorage.
const channel = typeof window !== 'undefined' && typeof BroadcastChannel !== 'undefined'
  ? new BroadcastChannel('lingua-study-scene') : undefined
if (channel) channel.onmessage = ({data}:MessageEvent<Snapshot>) => {
  if (data?.at > (latest?.at || 0) && /^\d+$/.test(data.scene?.id)) latest=data
}
export function rememberScene(account:string,scene:StudyScene) {
  latest={account,scene:{...scene,player:false,capturedAt:Date.now()},at:Date.now()}
  channel?.postMessage(latest)
}
export function recentScene(account:string,text:string) {
  if (!latest || latest.account!==account || Date.now()-latest.at>10*60_000) return
  if (/这句|这个词|这段|这个短语|刚才|这里|这条|选中|当前|这个视频|这个音频|生词本|这部|这集|刚刚|这首|太快了|太慢了/.test(text)) return latest.scene
}

export function mediaPath(text:string) {
  const paths=text.match(/[a-z]:\\[^:*?"<>|\r\n]+?\.(?:mp4|m4v|mov|webm|mkv|mp3|m4a|wav|aac|flac|opus|ogg|srt|vtt)(?=$|[\s"'”’」\x60，。！？,;；]|[\u4e00-\u9fff])/gi)
  if (paths && paths.length>1) throw new Error('一次只能授权一个本地路径。批量添加请使用附件按钮。')
  return paths?.[0]
}

export async function openPath(account:string,path:string) {
  if (!windowsDesktop) throw new Error('当前客户端不能按 Windows 路径读取文件。请用 Windows 桌面版打开，或添加附件。')
  const result=await windowsDesktop.postMessage({action:'linkPath',account,filename:path}) as
    PickedLocalMedia | {filename:string;subtitle:string} | null
  if (!result) throw new Error('未授权读取，文件未添加。')
  if ('subtitle' in result) return new File([result.subtitle],result.filename,{type:'text/plain'})
  return result
}

export function speedIntent(text:string) {
  if (/^(?:播放)?(?:太快了?|慢一点|慢点|放慢(?:一点)?|减速)[！!。]?$/.test(text)) return -1
  if (/^(?:播放)?(?:太慢了?|快一点|快点|加速)[！!。]?$/.test(text)) return 1
  return 0
}
