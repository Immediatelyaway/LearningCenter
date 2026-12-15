import { describe, it, expect } from 'vitest'
import { orderPdfLines, pdfCrops, pdfEquationCrops, pdfParagraphs, type PdfLine, type PdfRules } from '../../src/features/reading/import/pdfLayout'

const empty:PdfRules={horizontal:[],vertical:[]}
const line=(text:string,x:number,y:number,width=180,size=12):PdfLine=>({text,html:text,x,y,size,right:x+width,bold:false})
function layout(lines:PdfLine[],rules=empty) {
  const warnings=new Set<string>()
  const page=orderPdfLines(lines,rules,0,600,warnings)
  return {html:pdfParagraphs([page]),text:page.map(l=>l.text).join('\n'),warnings:[...warnings]}
}

describe('PDF reading order and reflow',()=>{
  it('removes sequential gutter line numbers while keeping numbers inside the body',()=>{
    const body=Array.from({length:7},(_,i)=>line('An editable paragraph line '+(i+1)+(i===6?'.':''),55,600-i*15))
    const gutter=body.map((l,i)=>line(String(8+i),22-(i>=2?4:0),l.y,i>=2?8:4,8))
    const inline=line('2026',55,450,32)
    const page=layout(body.flatMap((l,i)=>[gutter[i],l]).concat(inline))
    expect(page.text.split('\n')).toEqual([...body.map(l=>l.text),'2026'])
    expect(page.html).toMatch(/line 1 An editable/)
    expect(page.warnings.join('')).toContain('页边行号')
  })

  it('joins geometry-aligned large title lines and keeps a separate short heading',()=>{
    const rows=[
      line('Geometry-Aware Academic Import',50,630,410,24),
      line('for Long Bilingual Publications',50,600,400,24),
      line('Abstract',50,550,75,16),
      ...Array.from({length:4},(_,i)=>line('The full manuscript source will remain editable.',50,520-i*14,425,11)),
    ]
    expect(layout(rows).html).toContain('<h1>Geometry-Aware Academic Import for Long Bilingual Publications</h1><h2>Abstract</h2>')
  })

  it('places figure and vector crops by their captions and keeps their labels',()=>{
    const captions=[line('Figure 1. Source drawing.',55,445),line('Figure 2. Raster figure.',315,415)]
    const crops=pdfCrops(captions,[[320,440,475,610]],
      [[60,490,250,625],[64,490,240,565],[61,490,245,490]],[0,0,600,700])
    expect(crops.map(c=>c.before)).toEqual(captions)
    expect(crops.map(c=>c.label)).toEqual(captions.map(l=>l.text))
    expect(crops.map(c=>c.box)).toEqual([[60,490,250,625],[320,440,475,610]])
  })
  it('reads both columns from top to bottom between full-width sections, irrespective of draw order',()=>{
    const header=line('Shared headline',30,580,420,22)
    const footer=line('Shared conclusion.',30,408,450)
    const left=[1,2,3,4].map((n,i)=>line('Observation '+n+'.',30,540-i*21))
    const right=[1,2,3,4].map((n,i)=>line('第 '+n+' 次观察。',310,539-i*21))
    const page=layout([header,...left.flatMap((l,i)=>[right[i],l]),footer])
    expect(page.text.split('\n')).toEqual([header,...left,...right,footer].map(l=>l.text))
    expect(page.html).toContain('<h1>Shared headline</h1>')
    expect(page.warnings.join('')).toContain('双栏')
  })

  it('keeps tables with closed grids in row order, including blank cells and emphasis',()=>{
    const rules:PdfRules={
      horizontal:[480,510,540,570].map(at=>({start:30,end:570,at})),
      vertical:[30,210,390,570].map(at=>({start:480,end:570,at})),
    }
    const names=['Day','Time','Level','Sun','10:00','40','Mon','','42']
    const cells=names.map((s,i)=>({...line(s,40+180*(i%3),548-30*Math.floor(i/3),50),
      bold:i<3,html:i<3?'<strong>'+s+'</strong>':s})).filter(l=>l.text)
    const page=layout(cells.reverse(),rules)
    expect(page.text.split('\n')).toEqual(names.filter(Boolean))
    expect(page.html.match(/<tr>/g)).toHaveLength(3)
    expect(page.html.match(/<th>/g)).toHaveLength(3)
    expect(page.html.match(/<td>/g)).toHaveLength(6)
    expect(page.html).toContain('<th><p><strong>Time</strong></p></th>')
    expect(page.html).toContain('<td><p></p></td><td><p>42</p></td>')
  })

  it('leaves unruled numeric data in the original row order',()=>{
    const cells=[1,2,3,4].flatMap((n,i)=>[line('09:0'+n,50,550-20*i,40),line('2'+n,350,550-20*i,22)])
    const page=layout(cells)
    expect(page.text.split('\n')).toEqual(cells.map(c=>c.text))
    expect(page.html).not.toContain('<table>')
    expect(page.warnings).toHaveLength(0)
  })

  it('reflows English and Chinese, preserving the original hyphen and protecting list labels',()=>{
    const page=layout(['A detailed','follow-','up.','这些数据，','需要重新核实。','1. prepare','2. observe'].map((s,i)=>line(s,50,500-16*i)))
    expect(page.html).toEqual('<p>A detailed follow-up.</p><p>这些数据，需要重新核实。</p><p>1. prepare</p><p>2. observe</p>')
  })

  it('retains tagged paragraphs even when a full sentence and a new sentence share one source paragraph',()=>{
    const tagged=(text:string,y:number,id:number)=>({...line(text,50,y),paragraph:id})
    const breaks:number[]=[]
    const html=pdfParagraphs([[tagged('First sentence.',510,1),tagged('Another sentence',495,1),
      tagged('Next paragraph',480,2)]],undefined,breaks)
    expect(html).toBe('<p>First sentence. Another sentence</p><p>Next paragraph</p>')
    expect(breaks).toEqual([1])
  })

  it('recovers right-margin wraps, decimal measurements, and detached bullet labels',()=>{
    const rows=[line('A sentence reaches the margin.',50,570,300),line('The next sentence reports',50,554,302),
      line('2.01 GFLOPs.',50,538,110),line('◦',50,508,5),line('One item.',65,508,69),
      line('◦',50,491,5),line('Second item.',65,491,78)]
    expect(pdfParagraphs([rows])).toBe('<p>A sentence reaches the margin. The next sentence reports 2.01 GFLOPs.</p><p>◦ One item.</p><p>◦ Second item.</p>')
  })

  it('removes confirmed outer gutter numbers even alongside short prose and headings',()=>{
    const lines=Array.from({length:9},(_,i)=>{
      const y=650-i*12
      const n=98+i
      return [line(String(n),40-3*String(n).length,y,3*String(n).length,5),
        line(i===0?'Abstract':i===6?'A short tail.':'The original document contains editable text.',i===0?145:52,y,210,10)]
    }).flat()
    const inline=Array.from({length:5},(_,i)=>line(String(99+i),145,600-i*12,12,10))
    const page=layout([...lines,...inline])
    expect(page.text.split('\n').filter(s=>/^\d+$/.test(s))).toEqual(inline.map(l=>l.text))
    expect(page.text).toContain('Abstract')
  })

  it('restores aligned cells from horizontal rules and saves a complete visual fallback for complex rows',()=>{
    const caption=line('Table 1. Original results.',50,580,190,9)
    const rules:PdfRules={horizontal:[573,550,515].map(at=>({at,start:58,end:550})),vertical:[]}
    const headers=['Method','Dice','NSD'].map((s,i)=>line(s,68+i*160,563,60,9))
    const body=['Original','86.07','91.15','Reference','82.09','88.13'].map((s,i)=>line(s,70+i%3*160,541-Math.floor(i/3)*14,60,9))
    const aligned=layout([caption,...headers,...body],rules)
    expect(aligned.html).toContain('<th><p>NSD</p></th>')
    expect(aligned.html).toContain('<td><p>88.13</p></td>')
    const complex=[caption,...headers,...body.slice(1)]
    expect(layout(complex,rules).html).not.toContain('<table>')
    expect(pdfCrops(complex,[],[],[0,0,600,800],rules)[0]).toMatchObject({
      box:[57,514,551,574],label:caption.text,
    })
  })

  it('captures numbered display equations without dropping adjacent editable prose',()=>{
    const intro=line('The left hand value is calculated below.',50,640,230,10)
    const eq=line('S = α + β',105,620,85,10)
    const n=line('(1)',285,620,12,10)
    const explanation=line('Here, Gξ and Gy',50,600,75,10)
    const wrapped=line('ξ apply corresponding geometric operations.',125,598,135,10)
    const eq2=line('V = |median(α) − median(β)|',54,580,180,10)
    const n2=line('(2)',285,580,12,10)
    const closing=line('This is the estimated total contrast.',50,560,230,10)
    const crops=pdfEquationCrops([intro,eq,n,explanation,wrapped,eq2,n2,closing],[0,0,600,800])
    expect(crops.map(c=>c.replace)).toEqual([[eq,n],[eq2,n2]])
    expect(crops.map(c=>c.kind)).toEqual(['equation','equation'])
  })

})

it('separates a right-hand vector plot crossing the midpoint from a neighbouring table',()=>{
  const table=line('Table 1: Measurements',108,582,166,10)
  const caption=line('Figure 2: Paired curves',281,564,226,10)
  const plots=pdfCrops([table,caption],[],[
    [108,598,274,598],[108,612,274,612],[108,710,274,710],
    [282,581,393,692],[395,581,506,692]
  ],[0,0,612,792])
  expect(plots.find(p=>p.before===caption)?.box).toEqual([282,581,506,692])
})
