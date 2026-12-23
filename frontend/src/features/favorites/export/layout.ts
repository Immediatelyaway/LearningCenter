import type { Book, Paragraph, Row, Sheet } from './book'

export const pageWidth = 595, pageHeight = 842
const margin = 35, tableWidth = pageWidth - 2*margin, top = 122, bottom = 783
export const lineHeight = 15
export type Measure = (text:string,size:number)=>number
export type Mark =
  | {type:'box'; x:number; y:number; width:number; height:number; fill:string}
  | {type:'text'; x:number; y:number; size:number; text:string; fill:string; bold:boolean}

export function canvasMeasure():Measure {
  const context = document.createElement('canvas').getContext('2d')!
  context.font = '100px Arial, "Microsoft YaHei", sans-serif'
  return (s,size)=>context.measureText(s).width*size/100
}

export function wrap(text:string, width:number, measure:(s:string)=>number) {
  const lines:string[] = []
  for (const paragraph of text.replace(/\r\n?/g,'\n').split('\n')) {
    let line='', used=0
    const flush=()=>{ lines.push(line.trimEnd()); line=''; used=0 }
    for (const part of paragraph.match(/[a-zA-Z0-9'’\-]+|./gu) ?? []) {
      const length=measure(part)
      if (used+length>width && line) flush()
      if (!line && !part.trim()) continue
      if (length>width) {
        for (const ch of part) {
          const charWidth=measure(ch)
          if (used+charWidth>width && line) flush()
          line+=ch
          used+=charWidth
        }
      } else {
        line+=part
        used+=length
      }
    }
    flush()
  }
  return lines
}

function textSize(role:Paragraph['role']) {
  return role==='muted' || role==='number' ? 8.5 : role==='main' ? 10.5 : 10
}

export function wrapRow(row:Row, widths:number[], measure:Measure) {
  return row.map((cell,index)=>cell.flatMap(p=>wrap(p.text,tableWidth*widths[index]/100-16,
    s=>measure(s,textSize(p.role))).map(text=>({...p,text}))))
}

// Keep normal entries together. Oversize entries continue on the next page in the same columns.
export function* pages(book:Book, sheet:Sheet, measure:Measure) {
  const {theme,title} = book
  const widths = sheet.widths.map(w=>tableWidth*w/100)
  const left = widths.map((_,i)=>margin + widths.slice(0,i).reduce((sum,w)=>sum+w,0))
  const cards=sheet.widths.length===4
  let marks:Mark[]=[], y=top, page=0
  function box(x:number,y:number,width:number,height:number,fill:string) {
    marks.push({type:'box',x,y,width,height,fill})
  }
  function label(text:string,x:number,y:number,size:number,fill:string,bold=false) {
    if (text) marks.push({type:'text',text,x,y,size,fill,bold})
  }
  function begin() {
    page++
    y=top
    marks=[]
    box(35,29,5,12,theme.ink)
    label('映语   /   '+theme.label,47,39,9,theme.ink,true)
    label(book.date,507,39,9,'#54657b')
    const size = Math.min(21, 21*tableWidth/Math.max(1,measure(title,21)))
    label(title,35,69,size,'#172d47',true)
    label(sheet.name+'    /    '+book.count+' 条',35,87,9,theme.ink)
    box(margin,98,tableWidth,24,theme.ink)
    sheet.labels.forEach((s,i)=>label(s,left[i]+7,114,9,'#ffffff',true))
    box(margin,799,tableWidth,0.7,'#c3ced9')
    label('LINGUA    /    '+sheet.name,margin,815,8,theme.ink)
    label(String(page).padStart(2,'0'),535,815,8,theme.ink,true)
  }
  begin()
  for (const [index,entry] of sheet.rows.entries()) {
    const row=wrapRow(entry,sheet.widths,measure)
    const height=Math.max(1,...row.map(cell=>cell.length))
    const min=cards ? 80 : sheet.exercise ? 48 : 33
    if (y>top && y+Math.max(height*lineHeight+14,min)>bottom) {
      yield marks
      begin()
    }
    for (let start=0;start<height;) {
      const count = Math.min(height-start,Math.floor((bottom-y-14)/lineHeight))
      const h=Math.max(min,count*lineHeight+14)
      if (index%2===0) box(margin,y,tableWidth,h,theme.tint)
      box(margin,y+h-0.6,tableWidth,0.6,'#d6dfe7')
      row.forEach((cell,i)=>{
        const x=left[i]
        if (i>0) box(x,y,0.6,h,cards&&i===2 ? theme.ink : '#d6dfe7')
        if (sheet.exercise && i===2) {
          for (let dy=31;dy<h-6;dy+=22) box(x+9,y+dy,widths[i]-18,0.6,'#b4c2cd')
        }
        cell.slice(start,start+count).forEach(({role,text},j)=>{
          const base=y+18+j*lineHeight
          if (role==='check') {
            const cx=x+widths[i]/2
            box(cx-5,y+12,10,10,theme.ink)
            box(cx-4.2,y+12.8,8.4,8.4,'#ffffff')
          } else {
            const color=role==='main' ? '#192e46' : role==='number' ? theme.ink : role==='muted' ? '#55677c' : '#344b62'
            label(text,x+7,base,textSize(role),color,role==='main')
          }
        })
      })
      start+=count
      y+=h
      if (start<height) {
        yield marks
        begin()
      }
    }
  }
  yield marks
}
