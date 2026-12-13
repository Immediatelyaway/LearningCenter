import { ApiError } from '../../../api/http'

const delays=[1000,2000,4000]
const temporary=new Set([408,425,429,500,502,503,504])

// Only retry the current read-only model request. The caller validates the response
// and saves the document outside this loop. The server handles JSON repair itself.
function retryable(error:unknown) {
  if (error instanceof TypeError) return true // fetch failed before receiving an HTTP response
  if (!(error instanceof ApiError)) return false
  if (error.code==='AI_REMOTE_ERROR') {
    const status=error.message.match(/HTTP\s+(\d{3})/i)?.[1]
    return !!status && temporary.has(Number(status))
  }
  if (['AI_CONNECTION_FAILED','AI_RATE_LIMITED','DOCUMENT_ORGANIZE_TIMEOUT'].includes(error.code)) return true
  return temporary.has(error.status) && (error.status!==502 || error.code==='NETWORK_ERROR')
}

function waitForRetry(ms:number,signal:AbortSignal) {
  signal.throwIfAborted()
  return new Promise<void>((resolve,reject)=>{
    const onAbort=()=>{ clearTimeout(timer);reject(signal.reason) }
    const timer=setTimeout(()=>{ signal.removeEventListener('abort',onAbort);resolve() },ms)
    signal.addEventListener('abort',onAbort,{once:true})
  })
}

export async function importModelRequest<T>(signal:AbortSignal, stage:string, progress:(message:string)=>void,
  request:()=>Promise<T>):Promise<T> {
  for(let attempt=0;;attempt++) {
    signal.throwIfAborted()
    progress(stage+(attempt?' · 正在重试 '+attempt+' / '+delays.length:''))
    try {
      const result=await request()
      signal.throwIfAborted()
      return result
    } catch(error) {
      signal.throwIfAborted()
      if(attempt>=delays.length || !retryable(error))throw error
      const delay=delays[attempt]
      progress(stage+' · '+delay/1000+' 秒后重试 '+(attempt+1)+' / '+delays.length)
      await waitForRetry(delay,signal)
    }
  }
}
