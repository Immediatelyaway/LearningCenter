import { onMounted, onUnmounted } from 'vue'

// WebView tabs have separate JS contexts, so re-read on activation as well as on local mutations.
export function useFavoriteRefresh(reload:()=>void) {
  let timer:ReturnType<typeof setTimeout>
  function dispatch() {
    clearTimeout(timer)
    if (!document.hidden) timer=setTimeout(reload,120)
  }
  const events=['focus','online','pageshow','lingua-tab-activated','study-favorites-changed']
  onMounted(()=>{
    events.forEach(event=>window.addEventListener(event,dispatch))
    document.addEventListener('visibilitychange',dispatch)
  })
  onUnmounted(()=>{
    clearTimeout(timer)
    events.forEach(event=>window.removeEventListener(event,dispatch))
    document.removeEventListener('visibilitychange',dispatch)
  })
}
