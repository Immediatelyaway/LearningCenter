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
