import { ApiError } from '../../../api/http'

const maxWait=15*60_000
const temporary=new Set([408,425,429,500,502,503,504])

// Only retry idempotent requests for the current page or batch. The caller validates the response
// and saves the document outside this loop. The server handles JSON repair itself.
function retryable(error:unknown) {
  if (error instanceof TypeError || error instanceof SyntaxError) return true // fetch failed before receiving an HTTP response
  if (!(error instanceof ApiError)) return false
  if (error.code==='AI_REMOTE_ERROR') {
    const status=error.message.match(/HTTP\s+(\d{3})/i)?.[1]
    return !!status && temporary.has(Number(status))
  }
  if (['DOCUMENT_BUSY','AI_DNS_ERROR','AI_CONNECTION_FAILED','AI_RATE_LIMITED','DOCUMENT_ORGANIZE_TIMEOUT','AI_RESPONSE_TIMEOUT'].includes(error.code)) return true
  return temporary.has(error.status) && (error.status!==502 || error.code==='NETWORK_ERROR')
}

export function waitForRetry(ms:number,signal:AbortSignal) {
  signal.throwIfAborted()
  return new Promise<void>((resolve,reject)=>{
    const onAbort=()=>{ clearTimeout(timer);reject(signal.reason) }
    const timer=setTimeout(()=>{ signal.removeEventListener('abort',onAbort);resolve() },ms)
    signal.addEventListener('abort',onAbort,{once:true})
  })
}

export async function importModelRequest<T>(signal:AbortSignal, stage:string, progress:(message:string)=>void,
  request:(extendedTimeout:boolean)=>Promise<T>, retries=10):Promise<T> {
  let waited=0, timeouts=0
  for(let attempt=0;;attempt++) {
    signal.throwIfAborted()
    progress(stage)
    try {
      const result=await request(timeouts>0)
      signal.throwIfAborted()
      return result
    } catch(error) {
      signal.throwIfAborted()
      if(attempt>=retries || !retryable(error))throw error
      const limited=error instanceof ApiError && (error.status===429 || error.code==='AI_RATE_LIMITED')
      const timeout=error instanceof ApiError && (['AI_RESPONSE_TIMEOUT','DOCUMENT_ORGANIZE_TIMEOUT'].includes(error.code)
        || [408,504].includes(error.status))
      if(timeout && ++timeouts>2)throw error
      const reason=limited?'供应商限流':timeout?'响应超时':error instanceof ApiError && error.code==='DOCUMENT_BUSY'
        ? '仍在处理上一请求':error instanceof ApiError && (error.code==='AI_REMOTE_ERROR'||error.status>=503)
          ? '服务暂时不可用':'网络连接异常'
      const hint=error instanceof ApiError ? error.retryAfterMs : 0
      const delay=(hint || Math.min(120_000,(limited?5000:1000)*2**attempt))+Math.floor(Math.random()*250)
      waited+=delay
      if(waited>maxWait)throw error
      const until=Date.now()+delay
      let remaining=delay
      while(remaining>0) {
        progress(stage+' · '+reason+'，'+Math.ceil(remaining/1000)+' 秒后重试')
        await waitForRetry(Math.min(remaining,1000),signal)
        remaining=until-Date.now()
      }
    }
  }
}
