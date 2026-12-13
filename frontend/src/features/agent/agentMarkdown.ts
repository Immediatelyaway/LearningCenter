export type MarkdownInline =
  | { kind:'text'|'code'; text:string }
  | { kind:'strong'|'em'; children:MarkdownInline[] }
  | { kind:'link'; href:string; children:MarkdownInline[] }

type Delimiter = { kind:'delimiter'; marker:string; count:number }
type InlinePart = MarkdownInline | Delimiter
type OpenDelimiter = { delimiter:Delimiter; index:number }

type Alignment = 'left' | 'center' | 'right' | undefined
type Block =
  | { kind:'heading'; level:number; content:string }
  | { kind:'paragraph'|'quote'|'code'; content:string }
  | { kind:'rule' }
  | { kind:'list'; start?:number; items:string[] }
  | { kind:'table'; head:string[]; rows:string[][]; alignment:Alignment[] }

const headingPattern = /^(#{1,6})\s+(.+)$/
const listPattern = /^\s*([-+*]|\d{1,9}[.)])\s+(.+)$/
const fencePattern = /^ {0,3}(`{3,}|~{3,})/
const tableDivider = /^:?-{3,}:?$/
const rulePattern = /^ {0,3}(?:(?:-[ \t]*){3,}|(?:\*[ \t]*){3,}|(?:_[ \t]*){3,})$/
const internalRoute = /^\/(?:study|library|tasks|favorites|review|recent|corpus|vocabulary|dictionary|settings|agent|practice)(?:$|\/)/
const invalidUrl = /[\\\u0000-\u0020\u007f]/
const startsBlock = (line: string) => headingPattern.test(line) || listPattern.test(line)
  || fencePattern.test(line) || rulePattern.test(line) || /^>/.test(line)

function linkDestination(value: string) {
  if (invalidUrl.test(value)) return ''
  try {
    if (value.startsWith('/') && !value.startsWith('//')) {
      const base='https://workspace.invalid'
      const url=new URL(value,base)
      return url.origin===base && internalRoute.test(url.pathname) ? url.pathname+url.search+url.hash : ''
    }
    if (!/^https?:\/\//i.test(value)) return ''
    const url=new URL(value)
    return !url.username && !url.password ? url.href : ''
  } catch {
    return ''
  }
}

const toInline = (part: InlinePart): MarkdownInline => part.kind==='delimiter'
  ? {kind:'text',text:part.marker.repeat(part.count)} : part

function trimmed(parts: InlinePart[]) {
  const children=parts.map(toInline)
  const first=children[0]
  if (first?.kind==='text') children[0]={kind:'text',text:first.text.trimStart()}
  const last=children.at(-1)
  if (last?.kind==='text') children[children.length-1]={kind:'text',text:last.text.trimEnd()}
  return children.filter(part=>part.kind!=='text' || part.text)
}

const linkPattern = /^\[((?:\\.|[^\]\\\n])+)\]\((<[^<>\n]*>|(?:[^\s()]|\([^\s()]*\))+)\)/
const emphasisChar = /[\p{L}\p{N}]/u

export function parseMarkdownInline(content: string, allowLinks = true): MarkdownInline[] {
  const parts:InlinePart[]=[]
  const open:OpenDelimiter[]=[]
  const tokens=/\\([!"#$%&'()*+,./:;<=>?@[\]\\^`{|}~_\-])|`+|\[|\*+|_+|\n/g
  let cursor=0
  for (let match=tokens.exec(content); match; match=tokens.exec(content)) {
    const at=match.index
    let end=tokens.lastIndex
    if (at>cursor) parts.push({kind:'text',text:content.slice(cursor,at)})
    const token=match[0]
    if (token==='\n') {
      open.length=0
      parts.push({kind:'text',text:token})
    } else if (match[1]) {
      parts.push({kind:'text',text:match[1]})
    } else if (token.startsWith('`')) {
      const closing=new RegExp('(?<!`)'+token+'(?!`)','g')
      closing.lastIndex=end
      const close=closing.exec(content)
      if (close) {
        let code=content.slice(end,close.index).replace(/\n/g,' ')
        if (code.trim() && code.startsWith(' ') && code.endsWith(' ')) code=code.slice(1,-1)
        parts.push({kind:'code',text:code})
        end=closing.lastIndex
      } else parts.push({kind:'text',text:token})
    } else if (token==='[') {
      const link=allowLinks && linkPattern.exec(content.slice(at))
      if (link) {
        const href=linkDestination(link[2].replace(/^<|>$/g,''))
        const children=parseMarkdownInline(link[1],false)
        parts.push(...(href ? [{kind:'link',href,children} satisfies MarkdownInline] : children))
        end=at+link[0].length
      } else parts.push({kind:'text',text:token})
    } else if (token.length<=4) {
      let count=token.length
      const marker=token[0]
      const before=content[at-1] ?? '', after=content[end] ?? ''
      const inWord=marker==='_' && emphasisChar.test(before) && emphasisChar.test(after)
      const closes=!inWord && before && before!=='\n' && (count>=2 || !/\s/u.test(before))
      while (closes && count) {
        const index=open.findLastIndex(entry=>entry.delimiter.marker===marker)
        if (index<0) break
        const entry=open[index]
        const children=trimmed(parts.slice(entry.index+1))
        if (!children.length) break
        const used=Math.min(count,entry.delimiter.count)>=2 ? 2 : 1
        count-=used
        entry.delimiter.count-=used
        const keep=entry.delimiter.count>0
        parts.length=entry.index+Number(keep)
        parts.push({kind:used===2 ? 'strong' : 'em',children})
        open.length=index+Number(keep)
      }
      if (count) {
        const delimiter:Delimiter={kind:'delimiter',marker,count}
        if (open.length<24 && !inWord && after && after!=='\n' && (count>=2 || !/\s/u.test(after))) {
          open.push({delimiter,index:parts.length})
        }
        parts.push(delimiter)
      }
    } else parts.push({kind:'text',text:token})
    cursor=end
    tokens.lastIndex=end
  }
  if (cursor<content.length) parts.push({kind:'text',text:content.slice(cursor)})
  return parts.map(toInline)
}

function tableCells(line: string) {
  const text=line.trim()
  const separators=Array.from(text.matchAll(/\\.|`+[^`]*`+|\|/g)).filter(match=>match[0]==='|')
  if (!separators.length) return []
  const cells:string[]=[]
  let cursor=0
  for (const {index} of separators) {
    if (index) cells.push(text.slice(cursor,index).trim())
    cursor=index+1
  }
  if (cursor<text.length) cells.push(text.slice(cursor).trim())
  return cells
}

function tableAlignment(line: string, width: number) {
  const columns=tableCells(line)
  if (!width || columns.length!==width || !columns.every(cell=>tableDivider.test(cell))) return
  return columns.map<Alignment>(column=>column.endsWith(':') ? (column.startsWith(':') ? 'center' : 'right')
    : column.startsWith(':') ? 'left' : undefined)
}

export function parseAgentMarkdown(markdown: string): Block[] {
  const lines=markdown.replace(/\r\n?/g,'\n').split('\n')
  const result:Block[]=[]
  let cursor=0
  while (cursor<lines.length) {
    const line=lines[cursor++]
    if (!line.trim()) continue
    const fence=fencePattern.exec(line)?.[1]
    if (fence) {
      const code:string[]=[]
      const closing=new RegExp('^ {0,3}'+fence[0]+'{'+fence.length+',}[ \\t]*$')
      while (cursor<lines.length && !closing.test(lines[cursor])) code.push(lines[cursor++])
      if (cursor<lines.length) cursor++
      result.push({kind:'code',content:code.join('\n')})
      continue
    }
    if (rulePattern.test(line)) {
      result.push({kind:'rule'})
      continue
    }
    const heading=headingPattern.exec(line)
    if (heading) {
      result.push({kind:'heading',level:Math.min(4,heading[1].length+1),content:heading[2]})
      continue
    }
    const head=tableCells(line)
    const alignment=tableAlignment(lines[cursor] ?? '',head.length)
    if (alignment) {
      cursor++
      const rows:string[][]=[]
      while (cursor<lines.length && !startsBlock(lines[cursor])) {
        const row=tableCells(lines[cursor])
        if (!row.length) break
        rows.push(head.map((_,index)=>row[index] ?? ''))
        cursor++
      }
      result.push({kind:'table',head,rows,alignment})
      continue
    }
    const item=listPattern.exec(line)
    if (item) {
      const ordered=/^\d/.test(item[1])
      const items=[item[2]]
      while (cursor<lines.length && !rulePattern.test(lines[cursor])) {
        const next=listPattern.exec(lines[cursor])
        if (!next || /^\d/.test(next[1])!==ordered) break
        items.push(next[2])
        cursor++
      }
      result.push({kind:'list',start:ordered ? parseInt(item[1],10) : undefined,items})
      continue
    }
    if (line.startsWith('>')) {
      const quoted=[line.replace(/^>\s?/,'')]
      while (cursor<lines.length && lines[cursor].startsWith('>')) quoted.push(lines[cursor++].replace(/^>\s?/,''))
      result.push({kind:'quote',content:quoted.join('\n')})
      continue
    }
    const paragraph=[line]
    while (cursor<lines.length && lines[cursor].trim() && !startsBlock(lines[cursor])
      && !tableAlignment(lines[cursor+1] ?? '',tableCells(lines[cursor]).length)) paragraph.push(lines[cursor++])
    result.push({kind:'paragraph',content:paragraph.join('\n')})
  }
  return result
}
