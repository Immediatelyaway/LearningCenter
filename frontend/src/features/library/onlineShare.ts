// Local preview only. The server validates and canonicalizes the URL on submit.
export function onlineShare(text:string) {
  const match = /https?:\/\/[^\s<>"'，。；！【】《》（）「」“”\u200b\ufeff]+/i.exec(text)
  if (!match) return
  let url:URL
  try { url = new URL(match[0].replace(/[.,;!?)\]]+$/, '').replaceAll('&amp;', '&')) }
  catch { return }
  const host = url.hostname
  const short = host === 'b23.tv' || host === 'v.douyin.com'
  const bili = host === 'b23.tv' || /^(?:(?:www|m|player)\.)?bilibili\.com$/.test(host)
  const douyin = /^(?:(?:www|m|open|v)\.)?(?:ies)?douyin\.com$/.test(host)
  const youtube = host === 'youtu.be' || /^(?:(?:www|m)\.)?youtube(?:-nocookie)?\.com$/.test(host)
  const vimeo = /^(?:(?:www|player)\.)?vimeo\.com$/.test(host)
  if (!bili && !douyin && !youtube && !vimeo) return
  const prefix = text.slice(0,match.index)
  const bracket = prefix.match(/【([^】]+)】/)
  let title = bracket?.[1] || ''
  if (douyin) {
    const caption = bracket ? prefix.slice(prefix.indexOf(bracket[0]) + bracket[0].length)
      : prefix.split(/复制(?:此链接[，, ]*)?打开抖音[，, ]*(?:看看)?/)[1]
    if (caption?.trim()) title = caption.replace(/\s+#.*$/s,'')
    else if (/的作品$/.test(title)) title = ''
  }
  title = title.replace(/\s+/g,' ').replace(/[-_ ]*哔哩哔哩$/, '').trim()
  if (/https?:\/\//i.test(title)) title = ''
  if (title.length > 196) title = title.slice(0,196).replace(/[\ud800-\udbff]$/, '') + '…'
  const readTitle = youtube || (bili && (short || /^\/video\//.test(url.pathname)))
    || (vimeo && !url.searchParams.has('h') && /^\/(?:video\/)?\d+\/?$/.test(url.pathname))
  return { title, short, readTitle }
}
