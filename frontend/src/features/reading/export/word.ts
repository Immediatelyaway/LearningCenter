import { strToU8, zipSync } from 'fflate'
import { fontSize, hex, marks, pictureLoader, plain, safeLink, type Manuscript, type Node } from './content'

const office='http://schemas.openxmlformats.org/officeDocument/2006/relationships'
const word='http://schemas.openxmlformats.org/wordprocessingml/2006/main'
const xml='<?xml version="1.0" encoding="UTF-8" standalone="yes"?>'
const esc=(text:string)=>text.replace(/[\x00-\x08\x0b\x0c\x0e-\x1f\ufffe\uffff]/g,'')
  .replaceAll('&','&amp;').replaceAll('<','&lt;').replaceAll('>','&gt;').replaceAll('"','&quot;')
const w=(tag:string,val:string|number)=>'<w:'+tag+' w:val="'+val+'"/>'
const props=(size:number,bold=false,code=false)=>'<w:rFonts w:ascii="'+(code?'Consolas':'Times New Roman')+'" w:hAnsi="'+(code?'Consolas':'Times New Roman')+'" w:eastAsia="宋体"/>'+
  (bold?'<w:b/>':'')+w('sz',Math.round(size*2))+w('szCs',Math.round(size*2))
const text=(s:string)=>s.split(/(\r?\n|\t)/).map(t=>t==='\t'?'<w:tab/>':t.endsWith('\n')?'<w:br/>':'<w:t xml:space="preserve">'+esc(t)+'</w:t>').join('')
const rel=(id:string,type:string,path:string,external=false)=>'<Relationship Id="'+id+'" Type="'+office+'/'+type+'" Target="'+esc(path)+'"'+(external?' TargetMode="External"':'')+'/>'
const relationships=(items:string[])=>xml+'<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">'+items.join('')+'</Relationships>'
const extent=(pt:number)=>Math.max(1,Math.round(pt*12700))
const tw=(pt:number)=>Math.round(pt*20)

export async function wordFile(doc:Manuscript, signal:AbortSignal){
  const files:Record<string,Uint8Array>={}
  const put=(name:string,body:string)=>{ files[name]=strToU8(body) }
  const rels=[rel('styles','styles','styles.xml'),rel('numbering','numbering','numbering.xml'),rel('footer','footer','footer1.xml')]
  const width=doc.width-144,height=doc.height-144
  const images=new Map<string,string>()
  const picture=pictureLoader()
  let drawingId=0, steps=0
  const nums:string[]=[]
  const abstracts:string[]=[]
  async function inline(node:Node, room:number, bold:boolean, code:boolean){
    if(node.type==='hardBreak')return '<w:r><w:br/></w:r>'
    if(node.type==='image'){
      const pic=await picture(node,room,height-18)
      let id=images.get(pic.src)
      if(!id){
        id='img'+(images.size+1)
        const path='media/'+id+(pic.jpeg?'.jpg':'.png')
        images.set(pic.src,id);files['word/'+path]=pic.bytes
        rels.push(rel(id,'image',path))
      }
      const dims='cx="'+extent(pic.w)+'" cy="'+extent(pic.h)+'"'
      const n=++drawingId
      return '<w:r><w:drawing><wp:inline><wp:extent '+dims+'/><wp:docPr id="'+n+'" name="Image '+n+'" descr="'+esc(plain(node))+'"/>'+
        '<a:graphic><a:graphicData uri="http://schemas.openxmlformats.org/drawingml/2006/picture"><pic:pic><pic:nvPicPr><pic:cNvPr id="'+n+'" name="Image '+n+'"/><pic:cNvPicPr/></pic:nvPicPr>'+
        '<pic:blipFill><a:blip r:embed="'+id+'"/><a:stretch><a:fillRect/></a:stretch></pic:blipFill>'+
        '<pic:spPr><a:xfrm><a:off x="0" y="0"/><a:ext '+dims+'/></a:xfrm><a:prstGeom prst="rect"><a:avLst/></a:prstGeom></pic:spPr></pic:pic></a:graphicData></a:graphic></wp:inline></w:drawing></w:r>'
    }
    const m=marks(node),href=safeLink(m.link?.href)
    const fg=hex(m.textStyle?.color)||(href?'#225998':undefined)
    const bg=m.highlight?(hex(m.highlight.color)||'#FFF1A3'):m.code?'#EFF2F6':undefined
    const sz=m.textStyle?.fontSize?fontSize(m.textStyle.fontSize,doc.size):undefined
    let style=code||m.code?'<w:rFonts w:ascii="Consolas" w:hAnsi="Consolas"/>':''
    if(m.bold||bold)style+='<w:b/>'
    if(m.italic||node.type==='formula')style+='<w:i/>'
    if(m.strike)style+='<w:strike/>'
    if(fg)style+=w('color',fg.slice(1))
    if(sz)style+=w('sz',Math.round(sz*2))
    if(m.underline||href)style+=w('u','single')
    if(bg)style+='<w:shd w:fill="'+bg.slice(1)+'"/>'
    if(m.superscript||m.subscript)style+=w('vertAlign',m.superscript?'superscript':'subscript')
    const run='<w:r>'+(style?'<w:rPr>'+style+'</w:rPr>':'')+text(plain(node))+'</w:r>'
    if(!href)return run
    const id='url'+rels.length
    rels.push(rel(id,'hyperlink',href,true))
    return '<w:hyperlink r:id="'+id+'">'+run+'</w:hyperlink>'
  }
  interface Context {room:number; depth?:number; num?:number; quote?:boolean; header?:boolean}
  async function render(nodes:Node[],ctx:Context):Promise<string>{
    let body=''
    for(const [i,node] of nodes.entries()){
      signal.throwIfAborted()
      if(++steps%150===0)await new Promise(resolve=>setTimeout(resolve,0))
      const children=node.content||[]
      if(node.type==='table'){
        const rows=children.map(row=>row.content||[])
        const span=(cell:Node)=>Math.max(1,Math.min(64,Number(cell.attrs?.colspan)||1))
        const columns=Math.max(1,...rows.map(row=>row.reduce((s,c)=>s+span(c),0)))
        const col=ctx.room/columns
        const borders=['left','top','right','bottom','insideH','insideV'].map(b=>'<w:'+b+' w:val="single" w:sz="5" w:color="D6DFE6"/>').join('')
        body+='<w:tbl><w:tblPr><w:tblW w:type="dxa" w:w="'+tw(ctx.room)+'"/><w:tblBorders>'+borders+'</w:tblBorders><w:tblLayout w:type="fixed"/><w:tblCellMar>'+
          ['left','top','right','bottom'].map(b=>'<w:'+b+' w:w="90" w:type="dxa"/>').join('')+'</w:tblCellMar></w:tblPr><w:tblGrid>'+('<w:gridCol w:w="'+tw(col)+'"/>').repeat(columns)+'</w:tblGrid>'
        const pending=new Map<number,{count:number;span:number}>()
        for(const [rowIndex,row] of rows.entries()){
          body+='<w:tr>'+(rowIndex===0&&row.every(c=>c.type==='tableHeader')?'<w:trPr><w:tblHeader/></w:trPr>':'')
          let cellIndex=0
          for(let j=0;j<columns;){
            const above=pending.get(j),cell=above?undefined:row[cellIndex++]
            const size=above?.span||(cell?span(cell):1), header=cell?.type==='tableHeader'
            const more=Math.min(rows.length-rowIndex,Number(cell?.attrs?.rowspan)||1)
            if(above && --above.count===0)pending.delete(j)
            if(more>1)pending.set(j,{count:more-1,span:size})
            const room=col*size
            const contents=cell?.content||[]
            body+='<w:tc><w:tcPr><w:tcW w:type="dxa" w:w="'+tw(room)+'"/>'+(size>1?w('gridSpan',size):'')+
              (above?'<w:vMerge/>':more>1?w('vMerge','restart'):'')+(header?'<w:shd w:fill="E8EFF5"/>':'')+'</w:tcPr>'+
              await render(contents,{room:Math.max(12,room-10),header})+(!contents.length||contents.at(-1)?.type==='table'?'<w:p/>':'')+'</w:tc>'
            j+=size
          }
          body+='</w:tr>'
        }
        body+='</w:tbl>'
      }else if(node.type==='orderedList'||node.type==='bulletList'){
        const ordered=node.type==='orderedList',num=nums.length+1, depth=(ctx.depth||0)+1
        const start=Math.max(1,Math.floor(Number(node.attrs?.start)||1))
        abstracts.push('<w:abstractNum w:abstractNumId="'+num+'"><w:lvl w:ilvl="0">'+w('start',start)+w('numFmt',ordered?'decimal':'bullet')+w('lvlText',ordered?'%1.':'•')+
          '<w:pPr><w:ind w:left="'+360*depth+'" w:hanging="300"/></w:pPr></w:lvl></w:abstractNum>')
        nums.push('<w:num w:numId="'+num+'">'+w('abstractNumId',num)+'</w:num>')
        for(const child of children)body+=await render(child.content||[],{...ctx,room:ctx.room-18,depth,num})
      }else if(node.type==='blockquote'){
        body+=await render(children,{...ctx,room:ctx.room-18,quote:true})
      }else{
        const code=node.type==='codeBlock'
        let p=w('pStyle',node.type==='heading'?'Heading'+node.attrs?.level:'Normal')
        if(ctx.num && !i)p+='<w:numPr>'+w('ilvl',0)+w('numId',ctx.num)+'</w:numPr>'
        if(node.type==='horizontalRule'||ctx.quote){
          const side=node.type==='horizontalRule'?'bottom':'left'
          p+='<w:pBdr><w:'+side+' w:val="single" w:sz="12" w:space="6" w:color="9AABB9"/></w:pBdr>'
        }
        if(code)p+='<w:shd w:fill="F3F5F8"/>'
        if(node.type!=='heading')p+='<w:spacing w:after="'+(ctx.header?60:120)+'" w:line="276" w:lineRule="auto"/>'
        if(ctx.quote||ctx.depth&&i)p+='<w:ind w:left="'+360*(ctx.depth||1)+'"/>'
        const align=node.attrs?.textAlign||(children.length===1 && children[0].type==='image'?'center':undefined)
        if(['left','right','center','justify'].includes(align))p+=w('jc',align==='justify'?'both':align)
        body+='<w:p><w:pPr>'+p+'</w:pPr>'
        for(const child of children)body+=await inline(child,Math.max(12,ctx.room),!!ctx.header,code)
        body+='</w:p>'
      }
    }
    return body
  }
  const body=await render(doc.blocks,{room:width})
  const ns=' xmlns:w="'+word+'" xmlns:r="'+office+'"'
  put('word/document.xml',xml+'<w:document'+ns+' xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" xmlns:pic="http://schemas.openxmlformats.org/drawingml/2006/picture"><w:body>'+
    body+'<w:sectPr><w:footerReference w:type="default" r:id="footer"/><w:pgSz w:w="'+tw(doc.width)+'" w:h="'+tw(doc.height)+'"/><w:pgMar w:top="1440" w:left="1440" w:right="1440" w:bottom="1440" w:header="720" w:footer="720" w:gutter="0"/></w:sectPr></w:body></w:document>')
  put('word/footer1.xml',xml+'<w:ftr'+ns+'><w:p><w:pPr>'+w('jc','center')+'</w:pPr><w:fldSimple w:instr="PAGE"><w:r><w:t>1</w:t></w:r></w:fldSimple></w:p></w:ftr>')
  put('word/styles.xml',xml+'<w:styles'+ns+'><w:style w:type="paragraph" w:default="1" w:styleId="Normal">'+w('name','Normal')+'<w:pPr><w:spacing w:after="120" w:line="264" w:lineRule="auto"/></w:pPr><w:rPr>'+props(doc.size)+'</w:rPr></w:style>'+
    [1,2,3,4,5,6].map(n=>'<w:style w:type="paragraph" w:styleId="Heading'+n+'">'+w('name','heading '+n)+w('basedOn','Normal')+w('next','Normal')+'<w:qFormat/><w:pPr><w:keepNext/><w:spacing w:before="240" w:after="120"/>'+w('outlineLvl',n-1)+'</w:pPr><w:rPr>'+props(doc.size+[6,3,2,1,0,0][n-1],true)+'</w:rPr></w:style>').join('')+'</w:styles>')
  put('word/numbering.xml',xml+'<w:numbering'+ns+'>'+abstracts.join('')+nums.join('')+'</w:numbering>')
  put('_rels/.rels',relationships([rel('doc','officeDocument','word/document.xml')]))
  put('word/_rels/document.xml.rels',relationships(rels))
  put('[Content_Types].xml',xml+'<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Default Extension="jpg" ContentType="image/jpeg"/><Default Extension="png" ContentType="image/png"/>'+
    [['document','document.main'],['styles','styles'],['numbering','numbering'],['footer1','footer']].map(([part,type])=>'<Override PartName="/word/'+part+'.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.'+type+'+xml"/>').join('')+'</Types>')
  signal.throwIfAborted()
  return zipSync(files,{level:4})
}
