import { describe, expect, it } from 'vitest'
import katex from 'katex'
import { readNumbering, readTable } from '../../src/features/reading/import/wordStructure'
import { officeMath } from '../../src/features/reading/import/omml'

// The Node test environment has no browser DOM. Use only the XML properties the readers consume.
function node(localName:string,attrs:Record<string,string>={},...children:Element[]) {
  return {localName,children,attributes:Object.entries(attrs).map(([localName,value])=>({localName,value}))} as unknown as Element
}
const prop=(name:string,val:string)=>node(name,{val})
const text=(textContent:string)=>Object.assign(node('t'),{textContent})
const math=(...entries:Element[])=>node('oMath',{},...entries)

describe('Word structure and OMML',()=>{
  it('honors a custom list start, resumes by ID and resets nested letters on the next item',()=>{
    const def=node('abstractNum',{abstractNumId:'10'},
      node('lvl',{ilvl:'0'},prop('numFmt','decimal'),prop('start','2')),
      node('lvl',{ilvl:'1'},prop('numFmt','lowerLetter'),prop('start','1')))
    const first=node('num',{numId:'42'},prop('abstractNumId','10'),
      node('lvlOverride',{ilvl:'0'},prop('startOverride','3')))
    const second=node('num',{numId:'43'},prop('abstractNumId','10'))
    const warnings=new Set<string>()
    const next=readNumbering(node('numbering',{},def,first,second),warnings)
    expect(next('42',0)?.attrs).toBe(' start="3"')
    expect(next('42',1)?.attrs).toBe(' type="a"')
    expect(next('42',1)?.attrs).toBe(' start="2" type="a"')
    expect(next('43',0)?.attrs).toBe(' start="2"')
    expect(next('42',0)?.attrs).toBe(' start="4"')
    expect(next('42',1)?.attrs).toBe(' type="a"')
    expect(warnings.size).toBe(0)
  })

  it('merges rectangular table regions and retains continuations with actual text',()=>{
    const cell=(label:string,...props:Element[])=>node('tc',{},node('tcPr',{},...props),text(label))
    const span=()=>prop('gridSpan','2')
    const tbl=node('tbl',{},
      node('tr',{},node('trPr',{},node('tblHeader')),cell('Title',span(),prop('vMerge','restart')),cell('Value')),
      node('tr',{},cell('Note',span(),node('vMerge')),cell('Seven')))
    const warnings=new Set<string>()
    const result=readTable(tbl,c=>'<p>'+c.children[1].textContent+'</p>',warnings)
    expect(result).toContain('<th colspan="2" rowspan="2"><p>Title</p><p>Note</p></th>')
    expect(result).toContain('<tr><td><p>Seven</p></td></tr>')
    expect(warnings.size).toBe(0)
  })

  it('preserves text and warns on an orphaned row continuation',()=>{
    const tbl=node('tbl',{},node('tr',{},node('tc',{},node('tcPr',{},node('vMerge')))))
    const warnings=new Set<string>()
    expect(readTable(tbl,()=>'<p>Orphan</p>',warnings)).toContain('Orphan')
    expect([...warnings].join()).toContain('跨行')
  })

  it('respects hidden degrees and limits, avoids adding bars and validates rendered math',()=>{
    const warnings=new Set<string>()
    const fraction=node('f',{},node('fPr',{},prop('type','noBar')),node('num',{},text('n')),node('den',{},text('k')))
    const root=node('rad',{},node('radPr',{},node('degHide')),node('deg',{},text('3')),node('e',{},text('a')))
    const sum=node('nary',{},node('naryPr',{},prop('chr','∑'),prop('supHide','1')),
      node('sub',{},text('i')),node('sup',{},text('n')),node('e',{},text('x')))
    const cases:[Element,string][]=[
      [math(fraction),'\\genfrac{}{}{0pt}{}{n}{k}'],
      [math(root),'\\sqrt{a}'],
      [math(sum),'\\sum _{i} x'],
      [node('oMathPara',{},math(text('x')),math(text('π'))),'x\\qquad \\pi'],
    ]
    for (const [expression,latex] of cases) {
      expect(officeMath(expression,false,warnings)).toContain('data-latex="'+latex+'"')
      expect(()=>katex.renderToString(latex,{throwOnError:true})).not.toThrow()
    }
    expect(warnings.size).toBe(0)
  })
})
