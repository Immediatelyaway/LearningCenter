import { createServer } from 'node:http'
import { setTimeout as delay } from 'node:timers/promises'

createServer(async (request, response) => {
  function json(status, body) {
    if (response.destroyed) return
    response.writeHead(status, {'Content-Type':'application/json'})
    response.end(JSON.stringify(body))
  }

  try {
    if (request.method==='GET' && request.url==='/v1/models') {
      json(200,{ data:[{id:'fixture-vision'},{id:'fixture-vision-slow'}] })
      return
    }
    if (request.method!=='POST' || request.url!=='/v1/chat/completions') {
      json(404,{error:'Unsupported fixture endpoint'})
      return
    }

    let payload = ''
    for await (const chunk of request) payload += chunk
    const {model,messages} = JSON.parse(payload)
    const parts = messages?.[0]?.content
    if (typeof parts==='string' && parts.includes('Translate these') && parts.includes('Practice makes progress') && !parts.includes('GRUNT')) {
      json(200,{choices:[{message:{content:'{"translations":["熟能生巧"]}'}}],usage:{prompt_tokens:120,completion_tokens:30,total_tokens:150}})
      return
    }
    if (model==='fixture-audio-text' && typeof parts==='string' && parts.includes('audio interval')) {
      const speech = JSON.parse(parts.split('Observed speech: ').at(-1))
      if (speech.some(item=>item.kind!=='ASR')) return json(422,{error:'Expected timed speech only'})
      const cues = speech.map(item=>({startMs:item.startMs,endMs:item.endMs,text:item.text,
        translation:'音频转写测试',evidence:[item.id],uncertain:false}))
      return json(200,{choices:[{message:{content:JSON.stringify({cues})}}],usage:{prompt_tokens:25,completion_tokens:16,total_tokens:41}})
    }
    // Linked videos also ask the planner for a tool before opening the desktop audio settings.
    if (model==='fixture-audio-text' && messages.some(m=>m.role==='user' && typeof m.content==='string' && m.content.includes('识别字幕 英语访谈'))) {
      const content=JSON.stringify({tool:'RECOGNIZE_VIDEO',query:'英语访谈',args:{query:'英语访谈'},language:'en',strength:'FAST',finish:false})
      return json(200,{choices:[{message:{content}}],usage:{prompt_tokens:25,completion_tokens:16,total_tokens:41}})
    }
    const frames = Array.isArray(parts) && parts.filter(part => part.type==='image_url')
    if (!frames?.length || frames.some(frame => !frame.image_url?.url.startsWith('data:image/jpeg;base64,'))) {
      json(422,{error:'Expected inline JPEG frame evidence'})
      return
    }
    const timing = parts.map(part => /^f(\d+) at (\d+) ms$/.exec(part.text || '')).filter(Boolean)
    let content
    if (parts.some(part => part.text?.includes('dominant color'))) content = {color:'red'}
    else if (!timing.length) {
      json(422,{error:'Expected video frame times'})
      return
    } else {
      const frame = timing.find(match => Number(match[2])>=1000 && Number(match[2])<=3750)
      const at = Number(frame?.[2])
      const cues = frame ? [{
        startMs:at-230,endMs:at+850,text:'[GRUNT] Practice makes progress',translation:'',
        speaker:'身份未明',evidence:['f'+frame[1]],uncertain:true,
        explanation:'进步来自练习。',terms:[{term:'progress',explanation:'表示进展或进步。'}],
      }, {startMs:at-230,endMs:at+850,text:'GRUNT',evidence:['f'+frame[1]]}] : []
      content = {cues}
      await delay(model==='fixture-vision-slow' ? 15_000 : 400)
    }
    json(200,{choices:[{message:{content:JSON.stringify(content)}}],usage:{prompt_tokens:120,completion_tokens:30,total_tokens:150}})
  } catch {
    json(400,{error:'Invalid fixture request'})
  }
}).listen(18182,'0.0.0.0')
