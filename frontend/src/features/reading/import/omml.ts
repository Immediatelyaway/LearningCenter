// Convert the structure of native Office Math into the same editable source used by Markdown.
import { equation } from './format'

const symbols = new Map(Object.entries({
  '∑':'\\sum ', '∏':'\\prod ', '∫':'\\int ', '∬':'\\iint ', '∮':'\\oint ',
  '×':'\\times ', '÷':'\\div ', '·':'\\cdot ', '⋅':'\\cdot ', '∂':'\\partial ',
  '∞':'\\infty ', '∈':'\\in ', '≤':'\\le ', '≥':'\\ge ', '≠':'\\ne ', '−':'-',
  '√':'\\surd ', '≈':'\\approx ', '±':'\\pm ', '→':'\\to ', '∇':'\\nabla ',
  'α':'\\alpha ', 'β':'\\beta ', 'γ':'\\gamma ', 'π':'\\pi ', 'θ':'\\theta ',
  'δ':'\\delta ', 'Δ':'\\Delta ', 'σ':'\\sigma ', 'μ':'\\mu ', 'λ':'\\lambda ',
  'Ω':'\\Omega ', 'ω':'\\omega ', 'ρ':'\\rho ', 'ξ':'\\xi ', 'φ':'\\phi ', 'ε':'\\epsilon ',
  '∉':'\\notin ', '∩':'\\cap ', '∪':'\\cup ', '∅':'\\emptyset ', '∀':'\\forall ', '∃':'\\exists ',
  '⟨':'\\langle ', '⟩':'\\rangle ', '⌈':'\\lceil ', '⌉':'\\rceil ', '⌊':'\\lfloor ', '⌋':'\\rfloor ',
  '‖':'\\Vert ', '∥':'\\Vert ', '\\':'\\backslash ', '~':'\\sim ', '^':'\\text{\\textasciicircum}',
}))
function literal(text:string) {
  return Array.from(text,ch=>symbols.get(ch) ?? (/[{}&$%#_]/.test(ch) ? '\\'+ch : ch)).join('')
}

export function officeMath(node:Element, display:boolean, warnings:Set<string>) {
  function convert(el:Element, depth=0):string {
    if (depth>64) throw new Error('Word 公式层级过深，请简化后重试。')
    const children=Array.from(el.children)
    const child=(name:string)=>children.find(c=>c.localName===name)
    const part=(name:string)=>{
      const entry=child(name)
      return entry ? convert(entry,depth+1) : ''
    }
    const property=(name:string,fallback='')=>{
      const value=Array.from(child(el.localName+'Pr')?.children || []).find(c=>c.localName===name)
      return Array.from(value?.attributes || []).find(a=>a.localName==='val')?.value ?? fallback
    }
    const hidden=(name:string)=>!!Array.from(child(el.localName+'Pr')?.children||[]).find(c=>c.localName===name)
      && !/^(?:false|0|off)$/i.test(property(name))
    const join=(name:string,separator:string)=>children.filter(c=>c.localName===name).map(c=>convert(c,depth+1)).join(separator)
    const limits=()=>{
      const sub=hidden('subHide')?'':part('sub'), sup=hidden('supHide')?'':part('sup')
      return (sub?'_{'+sub+'}':'') + (sup?'^{'+sup+'}':'')
    }
    switch(el.localName) {
      case 't': return literal(el.textContent || '')
      case 'f': {
        const num=part('num'),den=part('den'),kind=property('type')
        if (kind==='lin' || kind==='skw') return '{'+num+'}/{'+den+'}'
        if (kind==='noBar') return '\\genfrac{}{}{0pt}{}{'+num+'}{'+den+'}'
        return '\\frac{'+num+'}{'+den+'}'
      }
      case 'rad': {
        const degree=hidden('degHide')?'':part('deg')
        return '\\sqrt'+(degree ? '['+degree+']':'')+'{'+part('e')+'}'
      }
      case 'sSup': case 'sSub': case 'sSubSup': return '{'+part('e')+'}'+limits()
      case 'sPre': return '{}'+limits()+'{'+part('e')+'}'
      case 'nary': return literal(property('chr','∫'))+limits()+' '+part('e')
      case 'd': return '\\left'+(literal(property('begChr','('))||'.')+join('e',literal(property('sepChr','|')))+'\\right'+(literal(property('endChr',')'))||'.')
      case 'func': return '\\operatorname{'+part('fName')+'}'+part('e')
      case 'm': return '\\begin{matrix}'+join('mr','\\\\')+'\\end{matrix}'
      case 'mr': return join('e','&')
      case 'eqArr': return '\\begin{aligned}'+join('e','\\\\')+'\\end{aligned}'
      case 'acc': {
        const accent = property('chr')
        const symbol = /[→⃗]/.test(accent) ? 'vec' : /[¯̅]/.test(accent) ? 'bar' : /[˙̇]/.test(accent) ? 'dot'
          : /[¨̈]/.test(accent) ? 'ddot' : /[~˜̃]/.test(accent) ? 'tilde' : /[ˇ̌]/.test(accent) ? 'check' : 'hat'
        if (accent && symbol==='hat' && !/[ˆ̂^]/.test(accent)) warnings.add('个别公式重音符号已简化，请对照原式核对。')
        return '\\'+symbol+'{'+part('e')+'}'
      }
      case 'bar': return (property('pos')==='bot' ? '\\underline{' : '\\overline{')+part('e')+'}'
      case 'limLow': case 'limUpp': return '{'+part('e')+'}'+(el.localName==='limLow'?'_':'^')+'{'+part('lim')+'}'
      case 'oMathPara': return join('oMath','\\qquad ')
      case 'oMath': case 'r': case 'num': case 'den': case 'e': case 'sub':
      case 'sup': case 'deg': case 'fName': case 'lim': break
      default:
        if (el.localName.endsWith('Pr')) return ''
        warnings.add('部分特殊 Word 公式已提取为可编辑文本，请核对符号。')
    }
    return children.map(c=>convert(c,depth+1)).join('')
  }
  const latex=convert(node).trim()
  if (!latex) { warnings.add('存在无法读取的空白或特殊公式，请对照原件核对。'); return '' }
  if (latex.length>4096) throw new Error('文档中有过长的公式，请拆分后导入。')
  return equation(latex,display)
}

