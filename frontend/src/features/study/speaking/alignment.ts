export interface WordDiff {
  expected?:string
  heard?:string
  state:'correct'|'different'|'missed'|'extra'
}
const expansions:Record<string,string> = {
  "i'm":"i am", "you're":"you are", "we're":"we are", "they're":"they are",
  "can't":"can not", "cannot":"can not", "won't":"will not", "shan't":"shall not",
  "let's":"let us", "what's":"what is", "it's":"it is", "that's":"that is",
}

function words(text:string) {
  return (text.normalize('NFKC').replaceAll('’',"'").toLowerCase().match(/[a-z0-9]+(?:'[a-z0-9]+)*/g)||[])
    .flatMap(word=>{
      if (Object.hasOwn(expansions,word)) return expansions[word].split(' ')
      if (word.endsWith("n't")) return [word.slice(0,-3),'not']
      if (word.endsWith("'ll")) return [word.slice(0,-3),'will']
      if (word.endsWith("'ve")) return [word.slice(0,-3),'have']
      return [word]
    })
}

// Word-level edit alignment, not an acoustic pronunciation score.
export function compareSpeech(reference:string, transcript:string) {
  const a=words(reference), b=words(transcript)
  if (!a.length || !b.length) throw new Error('没有足够的英文内容可以对照，请换一句或再录一次。')
  if (a.length>300 || b.length>300) throw new Error('请选一条较短的英语台词进行跟读。')
  const cost=Array.from({length:a.length+1},()=>new Uint16Array(b.length+1))
  for (let j=0;j<=b.length;j++) cost[0][j]=j
  for (let i=1;i<=a.length;i++) {
    cost[i][0]=i
    for (let j=1;j<=b.length;j++) {
      cost[i][j]=Math.min(cost[i-1][j]+1,cost[i][j-1]+1,cost[i-1][j-1]+Number(a[i-1]!==b[j-1]))
    }
  }
  let i=a.length,j=b.length
  const diff:WordDiff[]=[]
  while (i || j) {
    if (i && j && a[i-1]===b[j-1]) {
      diff.push({state:'correct',expected:a[--i],heard:b[--j]})
    } else if (j && cost[i][j]===cost[i][j-1]+1) {
      diff.push({state:'extra',heard:b[--j]})
    } else if (i && cost[i][j]===cost[i-1][j]+1) {
      diff.push({state:'missed',expected:a[--i]})
    } else diff.push({state:'different',expected:a[--i],heard:b[--j]})
  }
  return { diff:diff.reverse(), count:a.length, matched:diff.filter(d=>d.state==='correct').length,
    extra:diff.filter(d=>d.state==='extra').length }
}

export function pcmWav(samples:Float32Array) {
  const length=Math.min(samples.length,45*16000)
  if (length<4000) throw new Error('录音太短，请读完台词再停止。')
  const buffer=new ArrayBuffer(44+2*length)
  const data=new DataView(buffer)
  const tag=(p:number,text:string)=>Array.from(text).forEach((c,i)=>data.setUint8(p+i,c.charCodeAt(0)))
  tag(0,'RIFF');data.setUint32(4,buffer.byteLength-8,true);tag(8,'WAVEfmt ')
  data.setUint32(16,16,true);data.setUint16(20,1,true);data.setUint16(22,1,true)
  data.setUint32(24,16000,true);data.setUint32(28,32000,true)
  data.setUint16(32,2,true);data.setUint16(34,16,true);tag(36,'data');data.setUint32(40,length*2,true)
  for (let i=0;i<length;i++) data.setInt16(44+i*2, Math.max(-32768,Math.min(32767,samples[i]*32768)),true)
  return new Blob([buffer],{type:'audio/wav'})
}

export async function convertRecording(source:Blob) {
  const decoder=new OfflineAudioContext(1,1,16000)
  const audio=await decoder.decodeAudioData(await source.arrayBuffer())
  if (audio.duration>48) throw new Error('这段录音太长，请在 45 秒内读完。')
  const context=new OfflineAudioContext(1,Math.max(1,Math.ceil(audio.duration*16000)),16000)
  const node=context.createBufferSource()
  node.buffer=audio
  node.connect(context.destination)
  node.start()
  return pcmWav((await context.startRendering()).getChannelData(0))
}
