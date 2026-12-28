import { onMounted, onUnmounted } from 'vue'

// Returning from another device or tab is a good time to refresh read-only
// lists. Never replace the contents of an open form or resource editor.
export function useForeground(reload: () => void) {
  let last = Date.now()
  function resume() {
    if (document.hidden || !navigator.onLine || Date.now()-last < 3000 ||
        document.querySelector('[role=dialog],.choosing-items,.context-menu')) return
    last = Date.now()
    reload()
  }
  onMounted(() => {
    window.addEventListener('focus',resume)
    window.addEventListener('online',resume)
    document.addEventListener('visibilitychange',resume)
  })
  onUnmounted(() => {
    window.removeEventListener('focus',resume)
    window.removeEventListener('online',resume)
    document.removeEventListener('visibilitychange',resume)
  })
}

// A read-only panel may stay open while a linked resource is used in a separate tab.
// Callers must check for drafts before replacing any data.
export function useTabReturn(reload:()=>void,extraEvents:string[]=[]) {
  const events=['focus','lingua-tab-activated',...extraEvents]
  let timer:ReturnType<typeof setTimeout>
  function resume() {
    clearTimeout(timer)
    if (!document.hidden) timer=setTimeout(reload,120)
  }
  onMounted(()=>{
    events.forEach(event=>window.addEventListener(event,resume))
    document.addEventListener('visibilitychange',resume)
  })
  onUnmounted(()=>{
    clearTimeout(timer)
    events.forEach(event=>window.removeEventListener(event,resume))
    document.removeEventListener('visibilitychange',resume)
  })
}
