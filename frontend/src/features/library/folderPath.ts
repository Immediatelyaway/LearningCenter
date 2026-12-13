import type { Folder } from '../../types/model'

export function libraryFolderPath(index: ReadonlyMap<string, Folder>, rootId: string, folderId: string) {
  const segments: Pick<Folder, 'id' | 'name'>[] = []
  const visited = new Set<string>()
  let current = folderId
  while (current && current !== rootId && !visited.has(current)) {
    const folder = index.get(current)
    if (!folder) break
    visited.add(current)
    segments.unshift({ id: folder.id, name: folder.name })
    current = folder.parentId || ''
  }
  if (rootId) segments.unshift({ id: rootId, name: '我的资料库' })
  return segments
}
