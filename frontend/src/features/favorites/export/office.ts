import { strToU8, zipSync } from 'fflate'
import type { Book, Paragraph, Sheet } from './book'
import { canvasMeasure, wrapRow, type Measure } from './layout'

const rels='http://schemas.openxmlformats.org/officeDocument/2006/relationships'
const types='application/vnd.openxmlformats-officedocument.'
const xmlHeader='<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
function escape(value:string) {
  return value.replace(/[^\t\n\r\u0020-\uD7FF\uE000-\uFFFD\u{10000}-\u{10FFFF}]/gu,'')
    .replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;').replace(/"/g,'&quot;')
}
function relationships(parts:[string,string][]) {
  return '<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'+
    parts.map(([type,path],i)=>`<Relationship Id="rId${i+1}" Type="${rels}/${type}" Target="${path}"/>`).join('')+'</Relationships>'
}
function archive(main:string, parts:Record<string,[string,string]>, links?:string) {
  const files:Record<string,Uint8Array>={}
  const put=(name:string,xml:string)=>{ files[name]=strToU8(xmlHeader+xml) }
  put('_rels/.rels',relationships([['officeDocument',main]]))
  if(links) put('xl/_rels/workbook.xml.rels',links)
  let overrides=''
  for(const [path,[type,xml]] of Object.entries(parts)){
    put(path,xml)
    overrides+=`<Override PartName="/${path}" ContentType="${types}${type}+xml"/>`
  }
  put('[Content_Types].xml',`<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/>${overrides}</Types>`)
  return zipSync(files,{level:5})
}

export function wordFile(book:Book) {
  const ink=book.theme.ink.slice(1), tint=book.theme.tint.slice(1)
  function para(value:string, size:number, color:string, bold=false, center=false, before=0, after=0) {
    const content=value.split(/\r?\n/).map(s=>`<w:t xml:space="preserve">${escape(s)}</w:t>`).join('<w:br/>')
    return `<w:p><w:pPr><w:spacing w:before="${before}" w:after="${after}" w:line="280" w:lineRule="auto"/>${center?'<w:jc w:val="center"/>':''}</w:pPr><w:r><w:rPr><w:rFonts w:ascii="Calibri" w:hAnsi="Calibri" w:eastAsia="微软雅黑"/>${bold?'<w:b/>':''}<w:color w:val="${color}"/><w:sz w:val="${size}"/></w:rPr>${content}</w:r></w:p>`
  }
  function paragraph({text,role}:Paragraph) {
    if(role==='number'||role==='check') return para(text,18,ink,false,true)
    if(role==='muted') return para(text,17,'56687A',false,false,42)
    return para(text,21,'213952',role==='main')
  }
  function section(sheet:Sheet) {
    const widths=sheet.widths.map(w=>w*105)
    const grid=widths.map(w=>`<w:gridCol w:w="${w}"/>`).join('')
    const borders=['bottom','insideH','insideV'].map(side=>`<w:${side} w:val="single" w:sz="4" w:color="D6DFE7"/>`).join('')
    const padding=['top','left','bottom','right'].map(side=>`<w:${side} w:w="104" w:type="dxa"/>`).join('')
    const cell=(i:number,fill:string,body:string)=>`<w:tc><w:tcPr><w:tcW w:w="${widths[i]}" w:type="dxa"/><w:shd w:val="clear" w:fill="${fill}"/><w:vAlign w:val="center"/></w:tcPr>${body||'<w:p/>'}</w:tc>`
    const header=sheet.labels.map((s,i)=>cell(i,ink,para(s,18,'FFFFFF',true))).join('')
    const minHeight=widths.length===4?1500:sheet.exercise?960:580
    const body=sheet.rows.map((row,i)=>{
      const cells=row.map((c,j)=>cell(j,i%2?'FFFFFF':tint,c.map(paragraph).join(''))).join('')
      // Word clips a non-splittable row taller than a page, even though the XML has the full text.
      const keep=row.every(c=>c.map(p=>p.text).join('\n').split(/\r?\n/).reduce((n,s)=>n+1+Math.floor(s.length/10),0)<26)
      return `<w:tr><w:trPr>${keep?'<w:cantSplit/>':''}<w:trHeight w:val="${minHeight}" w:hRule="atLeast"/></w:trPr>${cells}</w:tr>`
    }).join('')
    return para('映语   /   '+book.theme.label+'       '+book.date,18,ink,true)+
      para(book.title,38,'172D47',true,false,90,30)+para(sheet.name+'    /    '+book.count+' 条',18,ink,false,false,0,180)+
      `<w:tbl><w:tblPr><w:tblW w:w="10500" w:type="dxa"/><w:tblBorders>${borders}</w:tblBorders><w:tblLayout w:type="fixed"/><w:tblCellMar>${padding}</w:tblCellMar></w:tblPr><w:tblGrid>${grid}</w:tblGrid><w:tr><w:trPr><w:tblHeader/></w:trPr>${header}</w:tr>${body}</w:tbl>`
  }
  const body=book.sheets.map(section).join('<w:p><w:r><w:br w:type="page"/></w:r></w:p>')
  const doc=`<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>${body}<w:sectPr><w:pgSz w:w="11906" w:h="16838"/><w:pgMar w:top="780" w:right="703" w:bottom="780" w:left="703" w:header="360" w:footer="360" w:gutter="0"/></w:sectPr></w:body></w:document>`
  return archive('word/document.xml',{'word/document.xml':['wordprocessingml.document.main',doc]})
}

const ns='http://schemas.openxmlformats.org/spreadsheetml/2006/main'
const column=(n:number)=>String.fromCharCode(65+n)
function styles(book:Book) {
  const ink=book.theme.ink.slice(1), tint=book.theme.tint.slice(1)
  const font=(color:string,size:number,bold=false)=>`<font>${bold?'<b/>':''}<sz val="${size}"/><color rgb="FF${color}"/><name val="微软雅黑"/></font>`
  const fill=(color:string)=>`<fill><patternFill patternType="solid"><fgColor rgb="FF${color}"/><bgColor indexed="64"/></patternFill></fill>`
  const style=(font:number,fill:number,center=false)=>`<xf numFmtId="0" fontId="${font}" fillId="${fill}" borderId="0" xfId="0" applyFont="1" applyFill="1" applyAlignment="1"><alignment horizontal="${center?'center':'left'}" vertical="center" wrapText="1"/></xf>`
  const fonts=[font('23384C',11),font(ink,17,true),font(ink,10),font('FFFFFF',10,true),font('192E46',11,true)]
  const formats=[style(0,0),style(1,0),style(2,0),style(3,2,true),
    ...[3,0].flatMap(bg=>[style(0,bg),style(4,bg),style(2,bg,true)])]
  return `<styleSheet xmlns="${ns}"><fonts count="${fonts.length}">${fonts.join('')}</fonts><fills count="4"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill>${fill(ink)}${fill(tint)}</fills><borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders><cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs><cellXfs count="${formats.length}">${formats.join('')}</cellXfs><cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles></styleSheet>`
}

function worksheet(book:Book,sheet:Sheet,measure:Measure) {
  const end=column(sheet.labels.length-1)
  const cols=sheet.widths.map((w,i)=>`<col min="${i+1}" max="${i+1}" width="${w*1.18}" customWidth="1"/>`).join('')
  const rows:string[]=[]
  // Explicit string cells also keep user text beginning with "=" or "+" literal.
  function row(values:string[],height:number,style:(i:number)=>number) {
    const n=rows.length+1
    const cells=values.map((v,i)=>{
      const text=escape(v).replace(/_x([0-9a-f]{4})_/gi,'_x005F_x$1_')
      return `<c r="${column(i)}${n}" s="${style(i)}" t="inlineStr"><is><t xml:space="preserve">${text}</t></is></c>`
    })
    rows.push(`<row r="${n}" ht="${height}" customHeight="1">${cells.join('')}</row>`)
  }
  row([book.title],40,()=>1)
  row(['映语   /   '+sheet.name+'     ·     '+book.count+' 条     ·     '+book.date],26,()=>2)
  row(sheet.labels,28,()=>3)
  const min=sheet.widths.length===4 ? 88 : sheet.exercise ? 56 : 36
  sheet.rows.forEach((cells,index)=>{
    const wrapped=wrapRow(cells,sheet.widths,measure)
    const lines=Math.max(1,...wrapped.map(cell=>cell.length))
    // Excel limits the height of a single row to 409 points.
    for(let start=0;start<lines;start+=17) {
      const chunk=lines>17?wrapped.map(cell=>cell.slice(start,start+17)):cells
      const values=chunk.map(cell=>cell.map(p=>p.text).join('\n'))
      row(values,Math.max(min,Math.min(lines-start,17)*22+14),i=>{
        const role=cells[i][0]?.role
        return 4+(index%2)*3+(role==='main'?1:role==='number'||role==='check'?2:0)
      })
    }
  })
  return `<worksheet xmlns="${ns}"><sheetPr><pageSetUpPr fitToPage="1"/></sheetPr><sheetViews><sheetView workbookViewId="0" showGridLines="0"><pane ySplit="3" topLeftCell="A4" activePane="bottomLeft" state="frozen"/></sheetView></sheetViews><cols>${cols}</cols><sheetData>${rows.join('')}</sheetData><mergeCells count="2"><mergeCell ref="A1:${end}1"/><mergeCell ref="A2:${end}2"/></mergeCells><pageMargins left="0.35" right="0.35" top="0.55" bottom="0.55" header="0.25" footer="0.25"/><pageSetup paperSize="9" orientation="portrait" fitToWidth="1" fitToHeight="0"/></worksheet>`
}

export function excelFile(book:Book) {
  const sheets=book.sheets.map((s,i)=>`<sheet name="${s.name}" sheetId="${i+1}" r:id="rId${i+1}"/>`)
  const titles=book.sheets.map((s,i)=>`<definedName name="_xlnm.Print_Titles" localSheetId="${i}">'${s.name}'!$3:$3</definedName>`)
  const parts:Record<string,[string,string]>={
    'xl/workbook.xml':['spreadsheetml.sheet.main',`<workbook xmlns="${ns}" xmlns:r="${rels}"><sheets>${sheets.join('')}</sheets><definedNames>${titles.join('')}</definedNames></workbook>`],
    'xl/styles.xml':['spreadsheetml.styles',styles(book)],
  }
  const links:[string,string][]=[]
  const measure=canvasMeasure()
  book.sheets.forEach((sheet,i)=>{
    const path='worksheets/sheet'+(i+1)+'.xml'
    links.push(['worksheet',path])
    parts['xl/'+path]=['spreadsheetml.worksheet',worksheet(book,sheet,measure)]
  })
  links.push(['styles','styles.xml'])
  return archive('xl/workbook.xml',parts,relationships(links))
}
