/** Importers emit only the small, inert HTML subset consumed by the reading editor. */
export function escapeHtml(text: string) {
  return text.replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;')
    .replace(/"/g,'&quot;').replace(/'/g,'&#39;')
}

export function equation(latex: string, display=false) {
  if (latex.length>4096) throw new Error('文档中有过长的公式，请拆分后导入。')
  return '<span data-latex="'+escapeHtml(latex.trim())+'"'+(display?' data-display="true"':'')+'></span>'
}

export function safeLink(url: string) {
  if (!/^(?:https?:\/\/|mailto:|#)/i.test(url) || /[\s\u0000-\u001f\\]/.test(url)) return ''
  return escapeHtml(url)
}

export type RunStyle = {
  bold?: boolean
  italic?: boolean
  underline?: boolean
  strike?: boolean
  script?: string
  highlight?: string
  color?: string
}
export function styled(html: string, style: RunStyle) {
  if (!html) return ''
  if (style.script==='superscript') html='<sup>'+html+'</sup>'
  if (style.script==='subscript') html='<sub>'+html+'</sub>'
  if (style.bold) html='<strong>'+html+'</strong>'
  if (style.italic) html='<em>'+html+'</em>'
  if (style.underline) html='<u>'+html+'</u>'
  if (style.strike) html='<s>'+html+'</s>'
  if (style.highlight && /^#[0-9a-f]{6}$/i.test(style.highlight)) html='<mark data-color="'+style.highlight+'">'+html+'</mark>'
  if (style.color && /^#[0-9a-f]{6}$/i.test(style.color) && !/^#(?:000000|ffffff)$/i.test(style.color)) {
    html='<span style="color:'+style.color+'">'+html+'</span>'
  }
  return html
}


export function paragraphSeparator(left:string,right:string){
  return /[\s‐‑-]$/u.test(left) || /^[\s,.;:!?，。；：！？]/u.test(right) ||
    /[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}]$/u.test(left) ||
    /^[\p{Script=Han}\p{Script=Hiragana}\p{Script=Katakana}]/u.test(right)?'':' '
}
