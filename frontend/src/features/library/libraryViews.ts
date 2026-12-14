export type LibraryView = 'grid' | 'list' | 'details'
export const detailColumns = [
  { key: 'name', label: '名称', width: 300 }, { key: 'type', label: '类型', width: 100 },
  { key: 'size', label: '大小', width: 105 }, { key: 'duration', label: '时长', width: 105 },
  { key: 'tags', label: '标签', width: 175 }, { key: 'status', label: '状态', width: 105 },
  { key: 'position', label: '学习进度', width: 112 }, { key: 'updated', label: '更新时间', width: 176 },
] as const
