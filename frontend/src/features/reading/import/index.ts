import { escapeHtml } from './format'

export type ImportedReading = {
  title: string
  format: 'DOCX'|'MD'|'PDF'|'TXT'
  html: string
  warnings: string[]
  sourceText?: string
  protectedBreaks?:number[]
  pageBlocks?:number[]
}

function decodeText(bytes: Uint8Array) {
  const encoding = bytes[0]===0xff && bytes[1]===0xfe ? 'utf-16le'
    : bytes[0]===0xfe && bytes[1]===0xff ? 'utf-16be' : 'utf-8'
  let text: string
  try {
    text = new TextDecoder(encoding, {fatal:true}).decode(bytes)
  } catch {
    try { text = new TextDecoder('gb18030', {fatal:true}).decode(bytes) }
    catch { throw new Error('无法识别文字编码，请另存为 UTF-8 后重试。') }
  }
  if (text.includes('\0')) throw new Error('这个文件不是纯文本，请检查格式。')
  return text.replace(/\r\n?/g,'\n')
}

export async function importReadingFile(file: File): Promise<ImportedReading> {
  const extension = file.name.split('.').pop()?.toLowerCase()
  const title = file.name.replace(/\.[^.]+$/,'').trim().slice(0,160) || '未命名文档'
  if (!file.size) throw new Error('文件为空，请选择含有文字的文件。')
  if (extension==='doc') throw new Error('请先用 Word 将旧版 .doc 文件另存为 .docx。')
  if (file.size>50*1024*1024) throw new Error('文档超过 50 MiB，请拆分后导入。')
  let format: ImportedReading['format']
  let html: string
  let protectedBreaks:number[]|undefined
  let pageBlocks:number[]|undefined
  let sourceText: string | undefined
  const capture=(value:string)=>{sourceText=value}
  const warnings = new Set<string>()
  if (extension==='pdf') {
    format='PDF'
    const { readPdf } = await import('./pdf')
    pageBlocks=[]
    protectedBreaks=[]
    html=await readPdf(file, warnings, capture,undefined,pageBlocks,protectedBreaks)
  } else if (extension==='docx') {
    format='DOCX'
    const { readWord } = await import('./word')
    html=await readWord(file, warnings, capture)
  } else if (extension==='md' || extension==='markdown' || extension==='txt') {
    if (file.size>4*1024*1024) throw new Error('文本文件超过 4 MiB，请拆分后导入。')
    const source = decodeText(new Uint8Array(await file.arrayBuffer()))
    if (source.split('\n',50001).length>50000) throw new Error('文档超过五万行，请拆分后导入。')
    if (extension==='txt') {
      format='TXT'
      sourceText=source
      html=source.split('\n').map(line=>'<p>'+escapeHtml(line)+'</p>').join('')
    } else {
      format='MD'
      const { readMarkdown } = await import('./markdown')
      html=readMarkdown(source, warnings, capture)
    }
  } else {
    throw new Error('请选择 Word（.docx）、PDF、Markdown 或纯文本文件。')
  }
  if (html.length>16*1024*1024 || new Blob([html]).size>16*1024*1024) throw new Error('转换后的文档过大，请分成多份导入。')
  if (!/<img |data-latex=/.test(html) && !html.replace(/<[^>]*>/g,'').trim()) throw new Error('没有可导入的正文。')
  return {title,format,html,sourceText,pageBlocks,protectedBreaks,warnings:[...warnings]}
}

