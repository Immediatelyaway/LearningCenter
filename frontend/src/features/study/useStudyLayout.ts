import { computed, onBeforeUnmount, ref } from 'vue'
import { useNotices } from '../../stores/notices'
import { useSession } from '../../stores/session'
import { layoutPreferences, normalizeLayout, storedLayout, type StudyLayout } from './studyLayout'

export function useStudyLayout() {
  const session = useSession()
  const notices = useNotices()
  const board = ref<HTMLElement>()
  const layout = ref(storedLayout(session.preferences.layoutVersion === 1 ? session.preferences.layout : {}))
  const stacked = computed(() => layout.value.position === 'bottom' || layout.value.position === 'top')
  let drag: AbortController | undefined

  function applyStudyLayout(next: StudyLayout) {
    layout.value = normalizeLayout(next)
    void session.save({
      layoutVersion: 1,
      layout: { ...session.preferences.layout, ...layoutPreferences(layout.value) },
    }).catch(notices.failed)
  }

  function nudge(ratio: number, height: number) {
    const current = layout.value
    applyStudyLayout({
      ...current,
      playerRatio: current.playerRatio + ratio,
      sidebarHeight: current.sidebarHeight + height,
    })
  }

  function resize(event: PointerEvent) {
    const element = event.currentTarget as HTMLElement
    const rect = board.value?.getBoundingClientRect()
    if (!rect?.width || !event.isPrimary || event.button !== 0) return
    drag?.abort()
    const controller = new AbortController()
    drag = controller
    const options = { signal: controller.signal }
    const start = layout.value
    element.setPointerCapture(event.pointerId)
    element.addEventListener('pointermove', next => {
      if (next.pointerId !== event.pointerId) return
      if (stacked.value) {
        const delta = (next.clientY - event.clientY) * (start.position === 'top' ? 1 : -1)
        layout.value = normalizeLayout({ ...start, sidebarHeight: start.sidebarHeight + delta })
      } else {
        const percent = (next.clientX - rect.left) * 100 / rect.width
        layout.value = normalizeLayout({ ...start, playerRatio: start.position === 'left' ? 100 - percent : percent })
      }
    }, options)
    const finish = (next: PointerEvent) => {
      if (next.pointerId !== event.pointerId) return
      controller.abort()
      applyStudyLayout(layout.value)
    }
    element.addEventListener('pointerup', finish, options)
    element.addEventListener('pointercancel', finish, options)
    element.addEventListener('lostpointercapture', finish, options)
  }

  onBeforeUnmount(() => drag?.abort())
  return { board, layout, stacked, resize, nudge, applyStudyLayout }
}
