// The system clipboard API isn't exposed to plain HTTP pages on a LAN.
export async function copyText(text:string) {
  if (navigator.clipboard?.writeText) return navigator.clipboard.writeText(text)
  const previous = document.activeElement
  const selection = window.getSelection()
  const range = selection?.rangeCount ? selection.getRangeAt(0).cloneRange() : undefined
  const field = document.createElement('textarea')
  field.readOnly = true
  field.value = text
  field.style.cssText = 'position:fixed;top:0;left:0;opacity:0;font-size:16px'
  document.body.append(field)
  try {
    field.focus({preventScroll:true})
    field.select()
    field.setSelectionRange(0,text.length)
    if (!document.execCommand('copy')) throw new Error('请长按并选择要复制的文字。')
  } finally {
    field.remove()
    if (previous instanceof HTMLElement) previous.focus({preventScroll:true})
    if (range && selection) {
      selection.removeAllRanges()
      selection.addRange(range)
    }
  }
}
