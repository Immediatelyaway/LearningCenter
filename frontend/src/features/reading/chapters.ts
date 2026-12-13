import type { ReadingBlock } from './tools/types'

export interface Chapter {
  pos: number
  text: string
  level: number
  depth: number
}

export function indexChapters(rows: readonly ReadingBlock[]) {
  const chapters: Chapter[] = []
  const parents = new Map<number, number>()
  const branches = new Set<number>()
  const stack: Chapter[] = []
  for (const row of rows) {
    const heading = row.level && row.text.trim() ? row.level : undefined
    if (heading) {
      while (stack.length && stack[stack.length - 1].level >= heading) stack.pop()
    }
    const parent = stack.at(-1)
    if (parent) {
      parents.set(row.pos, parent.pos)
      branches.add(parent.pos)
    }
    if (heading) {
      const chapter = { pos: row.pos, text: row.text, level: heading, depth: stack.length }
      chapters.push(chapter)
      stack.push(chapter)
    }
  }
  return { chapters, parents, branches }
}

export type ChapterIndex = ReturnType<typeof indexChapters>

export function isHiddenByChapter(pos: number, index: ChapterIndex, collapsed: ReadonlySet<number>) {
  for (let parent = index.parents.get(pos); parent != null; parent = index.parents.get(parent)) {
    if (collapsed.has(parent)) return true
  }
  return false
}

export function revealChapter(pos: number, index: ChapterIndex, collapsed: ReadonlySet<number>) {
  let result: Set<number> | undefined
  for (let parent = index.parents.get(pos); parent != null; parent = index.parents.get(parent)) {
    if (collapsed.has(parent)) (result ??= new Set(collapsed)).delete(parent)
  }
  return result
}

export function chapterAction(text: string, collapsed: boolean) {
  return (collapsed ? '展开章节「' : '收起章节「') + text + '」'
}
