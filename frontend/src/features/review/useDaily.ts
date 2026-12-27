import { onUnmounted, ref, watch } from 'vue'
import { errorText } from '../../api/http'
import { useForeground } from '../../app/useForeground'
import { reviewApi, type Overview, type Report } from './review'

// Only the review page needs the full history. Refresh when a card becomes due
// or the learner's local day changes, including when returning from another tab.
export function useDaily(withHistory:boolean) {
  const overview = ref<Overview>()
  const report = ref<Report>()
  const error = ref('')
  const loading = ref(false)
  let timer:number|undefined
  let pending:AbortController|undefined
  let disposed = false
  async function refresh() {
    if (disposed) return
    clearTimeout(timer)
    pending?.abort()
    const request = pending = new AbortController()
    loading.value = true
    try {
      const data = withHistory ? await reviewApi.progress(request.signal) : await reviewApi.overview(request.signal)
      if (request.signal.aborted) return
      if ('overview' in data) {
        report.value = data
        overview.value = data.overview
      } else overview.value = data
      error.value = ''
      const {nextDueAt,midnight} = overview.value
      const next = Math.min(Date.parse(midnight),nextDueAt ? Date.parse(nextDueAt) : Infinity)
      if (Number.isFinite(next)) timer = window.setTimeout(refresh,Math.max(5000,next-Date.now()+500))
    } catch (e) {
      if (!request.signal.aborted) {
        error.value = errorText(e)
        if (!disposed && !document.hidden) timer=window.setTimeout(refresh,60000)
      }
    } finally {
      if (!request.signal.aborted) loading.value = false
    }
  }
  useForeground(refresh)
  onUnmounted(() => { disposed=true; clearTimeout(timer); pending?.abort() })
  void refresh()
  return { overview, report, error, loading, refresh }
}

// Abort superseded requests, never let a slower previous search replace a new page.
export function usePage<T>(load:(signal:AbortSignal)=>Promise<{ items:T[]; total:number }>, key:()=>unknown) {
  const items = ref<T[]>([]) as import('vue').Ref<T[]>
  const total = ref(0)
  const error = ref('')
  const busy = ref(true)
  const revision = ref(0)
  function refresh() { revision.value++ }
  watch([key,revision], async (_,__,cleanup)=>{
    const request = new AbortController()
    cleanup(()=>request.abort())
    busy.value=true
    error.value=''
    try {
      const result = await load(request.signal)
      if (!request.signal.aborted) {
        items.value=result.items
        total.value=result.total
      }
    } catch (e) {
      if (!request.signal.aborted) error.value=errorText(e)
    } finally { if (!request.signal.aborted) busy.value=false }
  },{immediate:true})
  return { items,total,error,busy,refresh }
}
