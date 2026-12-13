export interface Interval { startMs: number; endMs: number }
export function findActiveCue<T extends Interval>(items: T[], current: number, longest: number, keepPrevious = false) {
  let low = 0
  let high = items.length
  while (low < high) {
    const mid = (low + high) >>> 1
    if (items[mid].startMs <= current) low = mid + 1
    else high = mid
  }
  for (let index = low - 1; index >= 0 && items[index].startMs + longest > current; index--) {
    if (items[index].endMs > current) return items[index]
  }
  if (!keepPrevious) return undefined
  let previous = items[low - 1]
  for (let index = low - 2; previous && index >= 0 && items[index].startMs + longest > previous.endMs; index--) {
    if (items[index].endMs > previous.endMs) previous = items[index]
  }
  return previous
}

export function scrollCueToTop(container: HTMLElement, row: HTMLElement) {
  const top = row.getBoundingClientRect().top - container.getBoundingClientRect().top
  if (top >= -1 && top + row.offsetHeight <= container.clientHeight + 1) return
  const position = Math.max(0, container.scrollTop + top)
  const spacer = container.lastElementChild instanceof HTMLElement && container.lastElementChild.matches('[data-scroll-room]')
    ? container.lastElementChild : undefined
  if (spacer) {
    const height = Math.max(0, Math.ceil(position + container.clientHeight - container.scrollHeight + spacer.offsetHeight))
    spacer.style.height = `${height}px`
  }
  container.scrollTop = position
}
export const tokenize = (text: string) => text.match(/[\p{L}\p{N}]+(?:[’'-][\p{L}\p{N}]+)*|[^\p{L}\p{N}]+/gu) ?? []
export const isWord = (text: string) => /^[\p{L}\p{N}]/u.test(text)
export const wordKey = (text: string) => text.normalize('NFKC').replaceAll('’', "'").trim().replace(/\s+/gu, ' ').toLowerCase()
