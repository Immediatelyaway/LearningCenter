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

// Each highlights response replaces the set. Share its phrase prefixes across all cues.
const termIndexes = new WeakMap<ReadonlySet<string>, { terms:Set<string>; prefixes:Set<string> }>()
export function savedTokenIndices(parts: string[], saved?: ReadonlySet<string>) {
  const hits = new Set<number>()
  if (!saved?.size) return hits
  let index = termIndexes.get(saved)
  if (!index) {
    index = { terms:new Set(), prefixes:new Set() }
    for (const value of saved) {
      const term = wordKey(value)
      index.terms.add(term)
      let prefix = ''
      for (const part of tokenize(term)) {
        prefix += part
        if (isWord(part) && prefix.length < term.length) index.prefixes.add(prefix)
      }
    }
    termIndexes.set(saved, index)
  }
  for (let start = 0; start < parts.length; start++) {
    if (!isWord(parts[start])) continue
    let text = ''
    for (let end = start; end < parts.length; end++) {
      text += parts[end]
      if (!isWord(parts[end])) continue
      const key = wordKey(text)
      if (index.terms.has(key)) {
        for (let i = start; i <= end; i++) if (isWord(parts[i])) hits.add(i)
      }
      if (!index.prefixes.has(key)) break
    }
  }
  return hits
}
