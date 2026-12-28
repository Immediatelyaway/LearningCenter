import { embedded } from './edition'

export type TabState = {
  type:'workspace-tabs'; current:string; active:string; items:{id:string;title:string}[]
}
type NativeReply = { id: string; result?: unknown; error?: string }
type WebView = {
  postMessage(message: Record<string, unknown>): void
  addEventListener(event: 'message', listener: (event: MessageEvent<NativeReply | TabState>) => void): void
}
const host = embedded ? (window as Window & { chrome?: { webview?: WebView } }).chrome?.webview : undefined
const requests = new Map<string, {resolve: (value: unknown) => void; reject: (error: Error) => void}>()
host?.addEventListener('message', ({data}) => {
  if(data && 'type' in data) {
    if(data.type==='workspace-tabs') window.dispatchEvent(new CustomEvent('lingua-tabs',{detail:data}))
    return
  }
  const pending = requests.get(data?.id)
  if (!pending) return
  requests.delete(data.id)
  if (data.error) pending.reject(new Error(data.error))
  else pending.resolve(data.result)
})

export const windowsDesktop = host && {
  postMessage(request: Record<string, unknown>) {
    return new Promise<unknown>((resolve, reject) => {
      const id = crypto.randomUUID()
      requests.set(id, {resolve, reject})
      try { host.postMessage({...request, id}) }
      catch (error) { requests.delete(id); reject(error) }
    })
  },
}

export function openInTab(path:string,title:string) {
  return windowsDesktop?.postMessage({action:'tabOpen',url:new URL(path,location.origin).href,filename:title.slice(0,150)})
}

// Reka portals live outside the workspace. A tab command does not dismiss the active page's dialog.
export function isTabEvent(event:Event) {
  return event.target instanceof Element && !!event.target.closest('.desktop-tabs')
}
