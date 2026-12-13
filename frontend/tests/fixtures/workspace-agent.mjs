import { createServer } from 'node:http'
import { setTimeout as delay } from 'node:timers/promises'

const interruptedAnswers = new Set()

// Stable excerpts let browser tests assert the selection, paragraph order and saved notes.
const readingExamples = new Map([
  ['Light in the garden','花园里的光'],
  ['A leaf turns toward the sunlight. Keep the first reading and the second reading in your notebook.',
    '叶片朝向阳光。请在笔记本中记下第一次和第二次读数。'],
  ['Comparing measurements','比较测量结果'],
  ['Choose two leaves.','选取两片叶子。'],
  ['Record the light level.','记录光照强度。'],
  ['Calculate the difference.','计算差值。'],
  ['How a leaf measures light','叶片如何感知光照'],
  ['A small change in sunlight can change how a leaf grows. The leaves facing east catch the first light of the day.',
    '光照的细微变化会影响叶片的生长。朝东的叶子会最早迎来晨光。'],
  ['The first light of day','一天中的第一缕光'],
  ['The garden is quiet at dawn. Sunlight reaches the upper leaves first.','黎明时花园很安静。阳光先照到上层的叶片。'],
  ['Practice makes progress.','练习带来进步。'],
])

function readingFixture(message) {
  if (Array.isArray(message) && message[0]?.text?.startsWith('你是映语的扫描页识别助手')) {
    if (message.length!==3 || !/^PDF page [1-9][0-9]*$/.test(message[1]?.text)
      || !message[2]?.image_url?.url?.startsWith('data:image/jpeg;base64,/9j/')) throw new Error('Expected one JPEG page')
    return JSON.stringify({markdown:'# A scanned page\n\nAn image with text.'})
  }
  if (typeof message!=='string') return
  if (message.startsWith('你是映语的文档导入整理助手')) {
    const blocks=JSON.parse(message.split('\n').find(line=>line.startsWith('[')))
    const changes=[]
    for (const [i,block] of blocks.entries()) {
      if (block.text.includes('INVALID_IMPORT_INDEX')) return JSON.stringify({changes:[{index:-1,action:'heading',level:1,reason:'无效编号'}]})
      if (block.type!=='paragraph') continue
      if (block.text.trim()==='Chapter 1: Observation') changes.push({index:block.index,action:'heading',level:1,reason:'章节编号明确'})
      if (block.text.trim()==='a new sentence.' && /原始格式为 (PDF|TXT)/.test(message)
          && blocks[i-1]?.type==='paragraph' && blocks[i-1].index===block.index-1
          && !changes.some(c=>c.index===block.index-1 && c.action==='heading')) {
        changes.push({index:block.index,action:'join',reason:'上一行的句子尚未结束'})
      }
    }
    return JSON.stringify({changes})
  }
  const assistant=message.startsWith('你是映语的阅读助手')
  const translation=message.startsWith('Translate every string from the source language')
  if (!assistant && !translation) return
  // The optional repair prompt follows the one-line JSON payload.
  const raw=message.split('\n').findLast(line=>line.startsWith('{'))
  const data=JSON.parse(raw)
  if (translation) {
    const {texts,targetLanguage,sourceLanguage}=data
    if (!targetLanguage || !sourceLanguage || !Array.isArray(texts) || !texts.length ||
      texts.some(text=>typeof text!=='string'||!text.trim())) throw new Error('Missing reading paragraphs')
    return JSON.stringify({texts:texts.map(text=>{
      if (targetLanguage.startsWith('zh') && readingExamples.has(text.trim())) return readingExamples.get(text.trim())
      return '测试译文（'+targetLanguage+'）· '+text
    })})
  }
  const source=data.source ?? data.sectionNotes?.join('\n')
  if (typeof source!=='string' || !source.trim()) throw new Error('Missing reading content')
  const excerpt=Array.from(source.trim()).slice(0,70).join('')
  const instruction=message.slice(0,message.indexOf(raw))
  if (instruction.includes('长文中的一节')) return '分节摘记 · '+excerpt
  if (instruction.includes('中心观点')) return '文档总结 · '+excerpt
  if (instruction.includes('学习批注')) return '选段批注 · '+excerpt
  if (instruction.includes('根据资料回答提问') && data.question?.trim()) return '资料问答 · '+data.question+'\n原文依据 · '+excerpt
  throw new Error('Unknown reading operation')
}

createServer(async (request,response) => {
  function json(status,body) {
    response.writeHead(status,{'content-type':'application/json'})
    response.end(JSON.stringify(body))
  }
  if (request.method!=='POST' || request.url!=='/v1/chat/completions') {
    json(404,{error:'Unexpected endpoint'})
    return
  }
  try {
    let body = ''
    for await (const chunk of request) body += chunk
    const payload = JSON.parse(body)
    const message = payload.messages[0].content
    let result
    const reading = readingFixture(message)
    if (reading !== undefined) {
      result = reading
    } else if (typeof message === 'string' && message.includes('intent router')) {
      const latest = JSON.parse(message.split('Conversation: ')[1].split('\nAttachments: ')[0])
        .filter(item => item.role==='USER').at(-1).text
      const tool = latest.includes('运行终端') ? 'HELP'
        : latest.includes('文档') ? 'WRITE_DOCUMENT'
        : latest.includes('总结附件') ? 'SUMMARIZE_ATTACHMENT'
        : latest.includes('总结') ? 'SUMMARIZE_VIDEO'
        : latest.includes('识别') ? 'RECOGNIZE_VIDEO'
        : 'SEARCH_VIDEOS'
      result = JSON.stringify({tool,query:tool==='WRITE_DOCUMENT' ? '' : '对话测试视频',language:'en',targetLanguage:'',
        strength:'FAST',source:tool==='WRITE_DOCUMENT' ? 'ATTACHMENTS' : undefined})
      if (latest.includes('核对第一句字幕')) {
        if (payload.response_format?.type==='json_object') {
          json(400,{error:{param:'response_format',message:'json mode unsupported'}})
          return
        }
        if (!message.includes('Correction:')) result = '{"tool":'
        else result = `<think>Consider the real sources before reading.</think>\n计划如下\n\`\`\`json\n${result}\n\`\`\``
      }
    } else if (typeof message === 'string' && message.includes('You decide the next tool')) {
      const evidence = JSON.parse(message.split('Observations: ')[1].split('\nRemaining reads: ')[0])
      const videoId = evidence[0].data.videos[0].id
      const tool = evidence.some(item => item.tool==='STUDY_NOTES') ? 'FINISH'
        : evidence.some(item => item.tool==='READ_SUBTITLES') ? 'STUDY_NOTES' : 'READ_SUBTITLES'
      const goal = JSON.parse(message.split('Goal: ')[1].split('\nObservations: ')[0]).split('\nEarlier conversation')[0]
      if (goal.includes('然后新建文件夹')) {
        result=JSON.stringify({tool:'APPLY_CHANGES',business:{actions:[
          {op:'CREATE_FOLDER',name:'专项复习'},
          {op:'MOVE_VIDEO',videoId,folderId:'$new'},
          {op:'TAG_VIDEO',videoId,name:'待巩固'},
          {op:'ADD_NOTE',videoId,text:'跟读一次',positionMs:1200},
          {op:'CREATE_DOCUMENT',name:'复习清单',text:'跟读一次',folderId:'$new'},
        ]}})
      } else if (goal.includes('然后收藏')) {
        result = JSON.stringify({tool:'FAVORITE_VIDEO',resourceId:videoId,query:''})
      } else {
        result = JSON.stringify({tool,resourceId:videoId,query:''})
        if (tool==='READ_SUBTITLES' && !message.includes('Correction:')) result = JSON.stringify({tool:'UPLOAD_VIDEO'})
      }
    } else if (typeof message === 'string' && message.includes('Use the actual observations that follow')) {
      if (!message.includes('Practice makes progress') || !message.includes('需要复述这一句')) {
        json(422,{error:'Actual subtitle and note observations are both required'})
        return
      }
      result = '字幕第一句是 **Practice makes progress**。学习笔记也说需要复述这一句，所以先听原声，再合上字幕复述。'
      const execution = message.slice(message.indexOf('Observations: '))
      if (payload.stream && !interruptedAnswers.has(execution)) {
        interruptedAnswers.add(execution)
        response.writeHead(200,{'Content-Type':'text/event-stream'})
        response.end('data: '+JSON.stringify({choices:[{delta:{content:'被中断的片段'}}]})+'\n\n')
        return
      }
    } else if (typeof message === 'string' && message.includes('Create a language-learning document to serve the request.')) {
      if (!message.includes('实践笔记附件') && !message.includes('把一个目标拆成几次短练习')) {
        json(422,{error:'The Word attachment must be read into the document materials'})
        return
      }
      result = JSON.stringify({title:'练习课学习手册',markdown:'## 课堂练习\n\n把一个目标拆成几次短练习。\n\n- **Practice makes progress.**\n- 先听原声，再复述。'})
    } else if (typeof message === 'string' && message.includes('用中文总结')) {
      if (!message.includes('Practice makes progress')) {
        json(422,{error:'The checked learning source must be provided'})
        return
      }
      result = '学习要点：持续练习有助于进步。Practice makes progress.'
      if (payload.stream) {
        response.writeHead(200,{'Content-Type':'text/event-stream'})
        response.write('data: '+JSON.stringify({choices:[{delta:{content:'学习要点：持续练习'}}]})+'\n\n')
        await delay(3500)
        response.write('data: '+JSON.stringify({choices:[{delta:{content:'有助于进步。Practice makes progress.'},finish_reason:'stop'}]})+'\n\n')
        response.write('data: '+JSON.stringify({choices:[],usage:{prompt_tokens:60,completion_tokens:30,total_tokens:90}})+'\n\n')
        response.end('data: [DONE]\n\n')
        return
      }
    } else if (Array.isArray(message)) {
      const match = message.map(item => /^(f[0-9]+) at ([0-9]+) ms$/.exec(item.text || ''))
        .find(item => item && Number(item[2])>=800 && Number(item[2])<=4500)
      if (!match || !message.some(item=>item.type==='image_url')) {
        json(422,{error:'Timed JPEG evidence expected'})
        return
      }
      const at = Number(match[2])
      result = JSON.stringify({cues:[{startMs:at-200,endMs:at+420,text:'Practice makes progress',translation:'',evidence:[match[1]],uncertain:true}]})
    } else {
      json(422,{error:'Unexpected prompt'})
      return
    }
    json(200,{choices:[{message:{content:result}}],usage:{prompt_tokens:60,completion_tokens:30,total_tokens:90}})
  } catch {
    json(400,{error:'Invalid test input'})
  }
}).listen(18184,'0.0.0.0')
