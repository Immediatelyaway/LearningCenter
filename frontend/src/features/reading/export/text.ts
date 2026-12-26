import { imageSource, marks, plain, safeLink, tableGrid, type Manuscript, type Node } from './content'
const escape=(s:string)=>s.replace(/([\\*_~\[\]`<>$])/g,'\\$1').replace(/^(\s*)([#>+-]|\d+[.)])(?=\s)/gm,(_,ws,value)=>ws+value.slice(0,-1)+'\\'+value.slice(-1))
const fence=(text:string,min=1)=>'`'.repeat(Math.max(min,...Array.from(text.matchAll(/`+/g),m=>m[0].length+1)))

function inline(node:Node):string{
  if(node.type==='image'){
    const alt=escape(plain(node)), src=imageSource(node)
    return src?'!['+alt+']('+src+')':alt
  }
  if(node.type==='hardBreak')return '  \n'
  if(node.type==='formula'){
    const tex=plain(node)
    return node.attrs?.display?'\n\n$$\n'+tex+'\n$$\n\n':'$'+tex+'$'
  }
  const text=node.text||''
  const m=marks(node)
  if(!text.trim())return text
  let body=escape(text.trim())
  if(m.code) {
    const tick=fence(text)
    body=tick+' '+text.trim()+' '+tick
  }
  if(m.bold)body='**'+body+'**'
  if(m.italic)body='*'+body+'*'
  if(m.strike)body='~~'+body+'~~'
  for(const [key,tag] of [['underline','u'],['highlight','mark'],['superscript','sup'],['subscript','sub']]){
    if(m[key])body='<'+tag+'>'+body+'</'+tag+'>'
  }
  const href=safeLink(m.link?.href)
  if(href)body='['+body+'](<'+href+'>)'
  return text.slice(0,text.length-text.trimStart().length)+body+text.slice(text.trimEnd().length)
}
function block(node:Node,md:boolean):string{
  const children=node.content||[]
  if(node.type==='horizontalRule')return md?'---':'────────'
  if(node.type==='table') {
    const rows=tableGrid(children).map(row=>row.map(c=>{
      const text=block(c,md).replace(/\n+/g,md?'<br>':' ')
      return md?text.replace(/\|/g,'\\|'):text
    }))
    if(!md)return rows.map(c=>c.join('\t')).join('\n')
    const cols=Math.max(1,...rows.map(r=>r.length))
    if(!children[0]?.content?.some(c=>c.type==='tableHeader'))rows.unshift([])
    rows.splice(1,0,Array<string>(cols).fill('---'))
    return rows.map(row=>'| '+Array.from({length:cols},(_,i)=>row[i]||'').join(' | ')+' |').join('\n')
  }
  if(node.type==='bulletList'||node.type==='orderedList')return children.map((child,i)=>{
    const prefix=node.type==='orderedList'?String((Number(node.attrs?.start)||1)+i)+'. ':'- '
    return prefix+block(child,md).replaceAll('\n','\n'+' '.repeat(prefix.length))
  }).join('\n')
  if(node.type==='blockquote')return children.map(c=>block(c,md)).join('\n\n').split('\n').map(s=>(md?'> ':'  ')+s).join('\n')
  if(node.type==='codeBlock' && md){
    const text=plain(node),f=fence(text,3)
    return f+String(node.attrs?.language||'').replace(/[^\w.+#-]/g,'')+'\n'+text+'\n'+f
  }
  if(node.type==='listItem'||node.type==='tableCell'||node.type==='tableHeader')return children.map(c=>block(c,md)).join('\n')
  if(!md)return plain(node)
  const prefix=node.type==='heading'?'#'.repeat(Math.max(1,Math.min(6,Number(node.attrs?.level)||1)))+' ':''
  return prefix+children.map(inline).join('')
}
export function textFile(doc:Manuscript,md:boolean){
  return doc.blocks.map(node=>block(node,md)).join('\n\n')+'\n'
}
