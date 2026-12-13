import { describe, expect, it } from 'vitest'
import type { StructTreeNode } from 'pdfjs-dist/types/src/display/api'
import { normalizePdfText, pdfStructure, restoreTaggedTables } from '../../src/features/reading/import/pdfStructure'
import type { PdfLine } from '../../src/features/reading/import/pdfLayout'

const mark=(id:string)=>({type:'content' as const,id})
const role=(role:string,...children:StructTreeNode['children']):StructTreeNode=>({role,children})
function line(text:string,x=40,y=500,html=text):PdfLine{
  return {text,html,x,y,right:x+text.length*5,size:10,bold:false}
}

describe('tagged PDF imports',()=>{
  it('uses the logical table order, retaining empty cells and text marks',()=>{
    const tagged=pdfStructure(role('Root',role('H2',mark('title')),role('Table',role('TBody',
      role('TR',role('TH',mark('r1c1')),role('TH',mark('r1c2'))),
      role('TR',role('TD',role('Span',mark('r2c1'))),role('TD',mark('r2c2'))),
      role('TR',role('TD',mark('r3c1')),role('TD',mark('r3c2'))),
    ))))
    expect(tagged.headings.get('title')).toBe(2)
    const row=[line('Label'),line('Value',120),line('MRI',40,480,'<em>MRI</em>')]
    for(const [i,id] of ['r1c1','r1c2','r2c1'].entries())tagged.cells.get(id)!.lines.push(row[i])
    const warnings=new Set<string>()
    const restored=restoreTaggedTables([line('Before'),...row,line('After')],tagged.tables,warnings)
    expect(restored.map(r=>r.text)).toEqual(['Before','Label\nValue\nMRI','After'])
    expect(restored[1].html).toBe('<table><tbody><tr><th><p>Label</p></th><th><p>Value</p></th></tr><tr><td><p><em>MRI</em></p></td><td><p></p></td></tr></tbody></table>')
    expect([...warnings].join('')).toContain('结构标签')
  })

  it('normalizes spacing and common radical glyph substitutions only',()=>{
    expect(normalizePdfText('⽂章第⼀⻚\u0001 MRI：⻣关节与⻛险')).toBe('文章第一页  MRI：骨关节与风险')
    expect(normalizePdfText('ℓ 𝑊 β x²')).toBe('ℓ 𝑊 β x²')
  })
})
