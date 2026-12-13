import MarkdownIt from 'markdown-it'
type Token=ReturnType<InstanceType<typeof MarkdownIt>['parse']>[number]
import { equation, escapeHtml, safeLink } from './format'

// Derive an independent text stream from tokens before generating any HTML.
function visibleText(tokens:Token[]):string{
  return tokens.map(token=>{
    if(token.type==='inline')return visibleText(token.children || [])
    if(token.type==='fence' && /^(math|latex|tex)$/i.test(token.info.trim()))return ''
    if(token.type==='image')return /^data:image\//i.test(String(token.attrGet('src') || ''))?'':token.content
    if(token.type==='html_inline')return token.meta?.readingText || ''
    return ['text','code_inline','fence','code_block','text_special'].includes(token.type)?token.content:''
  }).join('')
}

export function readMarkdown(source: string, warnings = new Set<string>(),onSource?:(text:string)=>void) {
  const md = new MarkdownIt({html:false, maxNesting:32})
  // Parse display math before Markdown turns line breaks or matrix rows into escapes.
  md.block.ruler.before('fence','display_math',(state,start,end,silent)=>{
    if(state.sCount[start]-state.blkIndent>=4)return false
    const line=(n:number)=>state.src.slice(state.bMarks[n]+state.tShift[n],state.eMarks[n])
    const opener=line(start).trim()
    if(opener!=='$$' && opener!=='\\[')return false
    const close=opener==='$$'?'$$':'\\]'
    let stop=start+1
    while(stop<end && line(stop).trim()!==close && state.bMarks[stop]-state.bMarks[start]<9000)stop++
    if(stop>=end || line(stop).trim()!==close || stop===start+1)return false
    if(silent)return true
    const item=state.push('fence','code',0)
    item.content=state.getLines(start+1,stop,state.blkIndent,false)
    item.info='math'
    item.map=[start,stop+1]
    state.line=stop+1
    return true
  },{alt:['paragraph','reference','blockquote','list']})
  // Parse extensions as tokens so that fenced code, backticks and escapes stay literal.
  md.inline.ruler.before('escape', 'reading_notation', (state,silent)=>{
    const {src,pos,posMax} = state
    const pair = src.slice(pos,pos+2)
    if (src[pos]==='<') {
      const tag=src.slice(pos,pos+16).match(/^<\/?(?:u|mark|sub|sup|s|br|em|strong|b|i)\s*\/?>/i)?.[0]
      if (!tag) return false
      if (!silent) state.push('html_inline','',0).content=tag
      state.pos+=tag.length
      return true
    }
    const mark = pair==='==' || pair==='++'
    const open = mark || pair==='$$' || pair==='\\(' || pair==='\\[' ? pair : src[pos]==='$' ? '$' : ''
    if (!open) return false
    const close = pair==='\\(' ? '\\)' : pair==='\\[' ? '\\]' : open
    const start = pos + open.length
    if (open==='$' && /\s/.test(src[start])) return false
    const limit = Math.min(posMax,start+8192)
    let end=start
    while (end<limit && !src.startsWith(close,end)) end += src[end]==='\\' ? 2 : 1
    if (end<=start || end>=limit || end+close.length>posMax) return false
    if (open==='$' && (/\s/.test(src[end-1]) || /\d/.test(src[end+1]))) return false
    const content = src.slice(start,end)
    if (!content.trim() || (open==='$' && /[\x60\n]/.test(content))) return false
    if (!silent) {
      const token=state.push('html_inline','',0)
      if (mark) {
        const depth = Number(state.env.depth || 0)
        const env={depth:depth+1}
        const inner=depth<4?md.parseInline(content,env):null
        const html=inner?md.renderer.render(inner,md.options,env):escapeHtml(content)
        token.meta={readingText:inner?visibleText(inner):content}
        token.content=pair==='==' ? '<mark data-color="#fff09a">'+html+'</mark>' : '<u>'+html+'</u>'
      } else token.content=equation(content, open==='$$' || open==='\\[')
    }
    state.pos=end+close.length
    return true
  })

  const fence=md.renderer.rules.fence!
  md.renderer.rules.fence=(tokens,i,options,env,renderer)=>{
    const token=tokens[i]
    if (/^(math|latex|tex)$/i.test(token.info.trim())) return '<p>'+equation(token.content,true)+'</p>\n'
    return fence(tokens,i,options,env,renderer)
  }
  const link=md.renderer.rules.link_open
  md.renderer.rules.link_open=(tokens,i,options,env,renderer)=>{
    const token=tokens[i]
    if (!safeLink(String(token.attrGet('href') || ''))) {
      token.attrs=[]
      warnings.add('未导入指向本机文件或跳转地址无效的链接。')
    }
    return link ? link(tokens,i,options,env,renderer) : renderer.renderToken(tokens,i,options)
  }
  md.renderer.rules.image=(tokens,i)=>{
    const token=tokens[i]
    const url=String(token.attrGet('src') || '')
    const alt=escapeHtml(token.content)
    if (/^data:image\/(?:png|jpe?g|gif|webp);base64,[A-Za-z0-9+/]+=*$/i.test(url)) {
      return '<img src="'+url+'" alt="'+alt+'">'
    }
    warnings.add('为保护隐私，未读取引用的本地或网络图片，已保留图片说明。')
    return alt
  }
  const env={}
  const tokens=md.parse(source,env)
  onSource?.(visibleText(tokens))
  return md.renderer.render(tokens,md.options,env)
}

