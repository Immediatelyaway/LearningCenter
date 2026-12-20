export type AgentOptions = {
  temperature?:number
  capacity?:number
  budget?:number
  steps?:number
  nativeTools?:boolean
}

export function optionsKey(account:string|undefined,model:string) {
  return account && model ? 'lingua.agent.options.'+account+'.'+model : ''
}

export function agentOptions(key:string):AgentOptions|undefined {
  if (!key) return
  try {
    const saved=JSON.parse(localStorage.getItem(key) ?? 'null')
    if (!saved || typeof saved!=='object') return
    const result:AgentOptions={}
    for(const name of ['temperature','capacity','budget','steps'] as const){
      if(typeof saved[name]==='number') result[name]=saved[name]
    }
    if(typeof saved.nativeTools==='boolean') result.nativeTools=saved.nativeTools
    return result
  } catch { return }
}
