import type { StructTreeNode } from 'pdfjs-dist/types/src/display/api'
import type { PdfLine } from './pdfLayout'

export type TaggedCell = { tag:'td'|'th'; lines:PdfLine[] }
type TaggedRow=TaggedCell[]
type TaggedTable=TaggedRow[]

/** Resolve marked-content IDs to their nearest logical cell and heading. */
export function pdfStructure(tree:StructTreeNode|null) {
  const headings=new Map<string,number>(),cells=new Map<string,TaggedCell>()
  const tables:TaggedTable[]=[]
  const paragraphs=new Map<string,number>()
  let nextParagraph=0
  function visit(node:StructTreeNode,level=0,table?:TaggedTable,row?:TaggedRow,cell?:TaggedCell,depth=0,paragraph=0) {
    if (depth>60) return
    if (node.role==='P' || node.role==='LI' || /^H[1-6]$/.test(node.role)) paragraph=++nextParagraph
    if (/^H[1-6]$/.test(node.role)) level=Number(node.role[1])
    if (node.role==='Table' && !cell && tables.length<200) {
      table=[]
      tables.push(table)
      row=undefined
    } else if (node.role==='TR' && table && !cell) {
      row=[]
      table.push(row)
    } else if ((node.role==='TH' || node.role==='TD') && row && !cell) {
      cell={tag:node.role==='TH'?'th':'td',lines:[]}
      row.push(cell)
    }
    for (const child of node.children || []) {
      if ('role' in child) visit(child,level,table,row,cell,depth+1,paragraph)
      else {
        if (paragraph) paragraphs.set(child.id,paragraph)
        if (level) headings.set(child.id,level)
        if (cell) cells.set(child.id,cell)
      }
    }
  }
  if (tree) visit(tree)
  return {headings,cells,tables,paragraphs}
}

/** Render a rectangular tagged table only when every row has a known cell
 * count and recoverable content. Otherwise keep the original text and geometry. */
export function restoreTaggedTables(lines:PdfLine[],tables:TaggedTable[],warnings:Set<string>) {
  if (!tables.length) return lines
  const replacements=new Map<PdfLine,PdfLine|null>()
  for (const table of tables) {
    const hasText=(row:TaggedRow)=>row.some(cell=>cell.lines.length)
    const firstRow=table.findIndex(hasText),lastRow=table.findLastIndex(hasText)
    if(firstRow<0)continue
    // PDF.js exposes the complete structure for a table spanning pages. The
    // marked text on this page only fills its visible range of rows.
    const rows=table.slice(firstRow,lastRow+1)
    const columns=rows[0]?.length
    const members=rows.flat().flatMap(cell=>cell.lines)
    if(!columns || rows.length*columns>4000 || rows.some(row=>row.length!==columns))continue
    const inOrder=rows.flatMap(row=>row.flatMap(cell=>cell.lines.map(line=>line.text)))
    const x=Math.min(...members.map(line=>line.x)),right=Math.max(...members.map(line=>line.right))
    const y=Math.max(...members.map(line=>line.y+line.size)),endY=Math.min(...members.map(line=>line.y))
    const html=rows.map(row=>'<tr>'+row.map(cell=>{
      const tag=cell.tag==='th' || row===table[0] && row.every(c=>c.lines.length && c.lines.every(l=>l.bold))?'th':'td'
      return '<'+tag+'><p>'+cell.lines.map(line=>line.html).join('<br>')+'</p></'+tag+'>'
    }).join('')+'</tr>').join('')
    const first=members[0]
    const element:PdfLine={...first,table:true,heading:undefined,x,right,y,endY,
      text:inOrder.join('\n'),html:'<table><tbody>'+html+'</tbody></table>'}
    for(const line of members) replacements.set(line,line===first?element:null)
  }
  if (replacements.size) warnings.add('已按 PDF 结构标签还原表格，保留单元格原文和强调样式。')
  return lines.flatMap(line=>replacements.has(line)?replacements.get(line)||[]:line)
}

// Some East Asian fonts substitute radical glyphs without an NFKC mapping.
const equivalentRadicals:Record<string,string>={'⻅':'见','⻚':'页','⻛':'风','⻣':'骨','⻬':'齐'}
export function normalizePdfText(text:string) {
  return text.replace(/\u0001/g,' ').replace(/[\u0000\u0002-\u0008\u000B\u000C\u000E-\u001F]/g,'')
    .replace(/[\u2E80-\u2FDF\uF900-\uFAFF]/g,glyph=>equivalentRadicals[glyph]||glyph.normalize('NFKC'))
}
