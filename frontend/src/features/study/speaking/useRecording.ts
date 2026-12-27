import { computed, onBeforeUnmount, onMounted, ref } from 'vue'

export function useRecording() {
  const supported=!!navigator.mediaDevices?.getUserMedia && typeof MediaRecorder!=='undefined'
  const pending=ref(false)
  const recording=ref(false)
  const finishing=ref(false)
  const elapsed=ref(0)
  const unavailable=ref('')
  const take=ref<Blob>()
  const url=ref('')
  const busy=computed(()=>pending.value || recording.value || finishing.value)
  let generation=0
  let recorder:MediaRecorder|undefined
  let timer:number|undefined
  let started=0

  function release() {
    window.clearInterval(timer)
    recorder?.stream.getTracks().forEach(track=>track.stop())
    recorder=undefined
    pending.value=recording.value=finishing.value=false
  }
  function discard() {
    if (url.value) URL.revokeObjectURL(url.value)
    url.value=''
    take.value=undefined
  }
  function stop() {
    if (!recorder || recorder.state==='inactive') return
    window.clearInterval(timer)
    elapsed.value=Math.min(45,(performance.now()-started)/1000)
    finishing.value=true
    recording.value=false
    recorder.stop()
    recorder.stream.getTracks().forEach(track=>track.stop())
  }
  function hide() {
    if (pending.value) { generation++; pending.value=false }
    stop()
  }
  function visibility() { if (document.hidden) hide() }
  function changeTab(event:Event) {
    const {current,active}=(event as CustomEvent<{current:string;active:string}>).detail
    if (current!==active) hide()
  }

  async function record() {
    if (!supported || busy.value) return
    unavailable.value=''
    pending.value=true
    const token=++generation
    let stream:MediaStream|undefined
    try {
      stream=await navigator.mediaDevices.getUserMedia({audio:{channelCount:1,echoCancellation:true},video:false})
      if (token!==generation || document.hidden) {
        stream.getTracks().forEach(t=>t.stop())
        if (token===generation) release()
        return
      }
      const current=recorder=new MediaRecorder(stream)
      const chunks:Blob[]=[]
      current.ondataavailable=e=>{ if(e.data.size) chunks.push(e.data) }
      current.onstop=()=>{
        if (token!==generation) return
        release()
        const result=new Blob(chunks,{type:current.mimeType || chunks[0]?.type})
        if (!result.size) {
          unavailable.value='没有录到声音，请检查麦克风后重试。'
          return
        }
        discard()
        take.value=result
        url.value=URL.createObjectURL(result)
      }
      current.onerror=()=>{
        if (token!==generation) return
        generation++
        release()
        unavailable.value='录音中断，请检查麦克风后重试。'
      }
      current.start()
      started=performance.now()
      elapsed.value=0
      pending.value=false
      recording.value=true
      timer=window.setInterval(()=>{
        elapsed.value=(performance.now()-started)/1000
        if (elapsed.value>=45) stop()
      },100)
    } catch(e) {
      stream?.getTracks().forEach(t=>t.stop())
      if (token!==generation) return
      release()
      unavailable.value=e instanceof DOMException && e.name==='NotAllowedError'
        ? '没有麦克风权限。请在系统或站点设置中允许映语使用麦克风。'
        : '无法打开麦克风，请检查设备是否连接或被其他应用占用。'
    }
  }
  onMounted(()=>{
    document.addEventListener('visibilitychange',visibility)
    window.addEventListener('pagehide',hide)
    window.addEventListener('lingua-tabs',changeTab)
  })
  onBeforeUnmount(()=>{
    generation++
    document.removeEventListener('visibilitychange',visibility)
    window.removeEventListener('pagehide',hide)
    window.removeEventListener('lingua-tabs',changeTab)
    hide()
    release()
    discard()
  })
  return {supported,pending,recording,finishing,elapsed,busy,unavailable,take,url,record,stop,discard}
}
