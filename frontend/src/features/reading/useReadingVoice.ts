import { ref, onBeforeUnmount, type Ref } from 'vue'
import type { Passage,ReadingBlock } from './tools/types'
import { useNotices } from '../../stores/notices'

export function useReadingVoice(blocks:Ref<ReadingBlock[]>,navigate:(pos:number)=>void,foreign:string){
  const notices=useNotices()
  const synth=window.speechSynthesis
  const speaking=ref<number>()
  const paused=ref(false)
  const speed=ref(1)
  let job=0
  let queue:{text:string;pos:number}[]=[]
  let index=0
  let current:SpeechSynthesisUtterance|undefined
  function stop(){
    ++job
    if(current){
      synth.cancel()
      if(paused.value)synth.resume()
    }
    current=undefined
    speaking.value=undefined
    paused.value=false
  }
  function play(){
    const item=queue[index]
    if(!item){stop();return}
    const token=++job
    if(current)synth.cancel()
    const voice=current=new SpeechSynthesisUtterance(item.text)
    voice.lang=/[\u3040-\u30ff]/u.test(item.text)?'ja-JP':/[\uac00-\ud7af]/u.test(item.text)?'ko-KR':
      (item.text.match(/\p{Script=Han}/gu)?.length||0)>item.text.length*.19?'zh-CN':foreign==='en'?'en-US':foreign
    voice.rate=speed.value
    voice.onend=()=>{if(token===job){current=undefined;index++;play()}}
    voice.onerror=event=>{
      if(token!==job)return
      stop()
      if(!['canceled','interrupted'].includes(event.error))notices.show('系统语音不可用，请检查设备的朗读语音。',true)
    }
    if(speaking.value!==item.pos){
      speaking.value=item.pos
      navigate(item.pos)
    }
    paused.value=false
    synth.speak(voice)
  }
  function read(pos:number,selection?:Passage|null){
    stop()
    if(!synth || !window.SpeechSynthesisUtterance){notices.show('此设备没有可用的系统朗读服务。',true);return}
    const rows=selection?[selection]:blocks.value.filter(item=>item.pos>=pos)
    queue=rows.flatMap(row=>(row.text.match(/[^。？！!?；.\n]+[。？！!?；.]*/gu)||[]).flatMap(sentence=>{
      const chars=Array.from(sentence.trim())
      const parts=[]
      for(let i=0;i<chars.length;i+=180)parts.push({text:chars.slice(i,i+180).join(''),pos:row.pos})
      return parts
    }))
    if(!queue.length){notices.show('当前没有可朗读的文字。');return}
    index=0
    play()
  }
  function pause(){
    if(paused.value && current && Math.abs(current.rate-speed.value)>.001){
      ++job
      synth.cancel()
      synth.resume()
      current=undefined
      play()
      return
    }
    if(paused.value)synth.resume()
    else synth.pause()
    paused.value=!paused.value
  }
  function changeSpeed(value:number){
    speed.value=value
    if(current && !paused.value)play()
  }
  onBeforeUnmount(stop)
  return {speaking,paused,speed,changeSpeed,stop,pause,read}
}
