<script setup lang="ts">
import { computed } from 'vue'
import { Check, Ellipsis, FileText } from 'lucide-vue-next'
import { dateTime, fileSize, relativeTime, mediaStatus, subtitleStatus, timestamp } from '../../app/format'
import type { LibraryItem } from '../../types/model'
import { documentFormats } from '../reading/model'
import TableHead from '../../components/TableHead.vue'
import { tableWidth } from '../../components/tableSorting'
import UiButton from '../../components/UiButton.vue'
import MediaThumbnail from '../../components/MediaThumbnail.vue'
import MediaGlyph from '../../components/MediaGlyph.vue'
import FolderGlyph from './FolderGlyph.vue'
import { detailColumns, type LibraryView } from './libraryViews'

type Column = typeof detailColumns[number]
const props = defineProps<{
  items: LibraryItem[]
  view: LibraryView
  columns: readonly Column[]
  widths?: Partial<Record<Column['key'], number>>
  trash?: boolean
  order?: string
  filling?: boolean
  selectionMode?: boolean
  videosOnly?: boolean
  isSelected: (item: LibraryItem) => boolean
  dropTarget?: string
  draggable?: boolean
  actions?: boolean
}>()
defineEmits<{
  sort: [order: string]
  resizeColumn: [key: Column['key'], width: number]
  resized: []
  activate: [item: LibraryItem, index: number, event: MouseEvent | KeyboardEvent]
  menu: [item: LibraryItem, event: MouseEvent | KeyboardEvent]
  'drag-item': [item: LibraryItem, event: DragEvent]
  'hover-folder': [item: LibraryItem, event: DragEvent]
  'leave-folder': [item: LibraryItem, event: DragEvent]
  'end-drag': []
  'drop-folder': [id: string, event: DragEvent]
}>()
const displayDetails = computed(() => props.view==='details' && !props.trash)
const activeColumns = computed(() => props.columns)
const columnWidth = (column: Column) => props.widths?.[column.key] ?? column.width
// Leave one column unsized so fixed-layout tables give spare room to the title.
const flexible = computed(() => props.widths?.name === undefined ? 'name'
  : props.columns.find(c => c.key === 'tags' && props.widths?.tags === undefined)?.key)
const widthStyle = computed(() => tableWidth(props.columns.map(columnWidth)))
const shortDate = new Intl.DateTimeFormat('sv-SE', {
  year:'numeric', month:'2-digit', day:'2-digit', hour:'2-digit', minute:'2-digit',
})
const sortKey: Partial<Record<Column['key'],string>> = { name:'name', size:'sizeBytes', duration:'durationMs', updated:'updatedAt' }
const isSelectable = (item: LibraryItem) => props.selectionMode && (!props.videosOnly || item.type==='video')
function kindLabel(item:LibraryItem) {
  if (item.type==='folder') return '文件夹'
  if (item.type==='document') return documentFormats[item.format] || '文档'
  if (item.online && !item.localFileKey) return item.online.platform
  return item.originalFilename?.split('.').at(-1)?.toUpperCase()
}
function cardMeta(item:LibraryItem) {
  if (item.type!=='video') return kindLabel(item)
  if (item.online) return item.online.platform + (item.localFileKey ? ' · 已关联本地' : ' · 在线')
  return item.localFileKey ? '本地链接' : subtitleStatus[item.subtitleStatus] || mediaStatus[item.mediaStatus]
}
</script>

<template>
      <div v-if="view==='grid'&&!trash" class="file-grid">
        <div v-for="(item,index) in items" :key="item.type+item.id" class="file-card" :data-resource-kind="item.type" :data-resource-id="item.id" :class="{ selected:isSelected(item), 'folder-drop-target':item.type==='folder' && dropTarget==='item:'+item.id }" tabindex="0" role="button" :aria-label="item.name" :draggable="draggable" @dragstart="$emit('drag-item',item,$event)" @dragover="$emit('hover-folder',item,$event)" @dragleave="$emit('leave-folder',item,$event)" @dragend="$emit('end-drag')" @drop="item.type==='folder' && $emit('drop-folder',item.id,$event)" @click="$emit('activate',item,index,$event)" @keydown.enter.self.prevent="$emit('activate',item,index,$event)" @keydown.space.self.prevent="$emit('activate',item,index,$event)" :aria-pressed="isSelectable(item) ? isSelected(item) : undefined" @contextmenu.prevent="$emit('menu',item,$event)">
          <div v-if="item.type==='folder'" class="file-thumbnail folder-thumbnail"><FolderGlyph :icon="item.icon" :color="item.color" :size="52" /></div>
          <div v-else-if="item.type==='document'" class="file-thumbnail document-thumbnail"><FileText :size="42" aria-hidden="true" /></div>
          <MediaThumbnail v-else :item="item" :duration="item.durationMs ? timestamp(item.durationMs) : undefined" />
          <span v-if="isSelectable(item)" class="card-select-mark" :class="{ marked:isSelected(item) }" aria-hidden="true"><Check v-if="isSelected(item)" :size="14" /></span>
          <div class="file-card-label"><div><strong>{{ item.name }}</strong><small>{{ cardMeta(item) }}</small></div><UiButton v-if="actions" variant="icon" aria-label="更多操作" title="更多操作" @click.stop="$emit('menu',item,$event)"><Ellipsis :size="17" /></UiButton></div>
        </div>
        <slot name="more"/>
      </div>
      <div v-else class="table-wrap" :class="{'fill-table-region':filling}" tabindex="0" role="region" aria-label="资料库文件表格">
        <table class="data-table workspace-table" :class="{ 'detail-table':displayDetails, 'media-list-table':!trash && !displayDetails }" :style="widthStyle">
          <colgroup>
            <col v-for="column in activeColumns" :key="column.key" :data-field="column.key" :style="{ width:column.key === flexible ? 'auto' : columnWidth(column) + 'px' }" />
          </colgroup>
          <thead><tr>
            <TableHead v-for="column in activeColumns" :key="column.key" :data-field="column.key" :label="column.label" :column="order!==undefined ? sortKey[column.key] : undefined"
              :order="order" :first="column.key==='updated' || column.key==='duration' ? 'desc' : 'asc'" :width="columnWidth(column)"
              @sort="$emit('sort',$event)" @resize="$emit('resizeColumn',column.key,$event)" @resized="$emit('resized')" />
          </tr></thead>
          <tbody>
            <tr v-for="(item,index) in items" :key="item.type+item.id" :data-resource-kind="item.type" :data-resource-id="item.id"
              :class="{ selected:isSelected(item), 'folder-drop-target':item.type==='folder' && dropTarget==='item:'+item.id }"
              :draggable="draggable" @dragstart="$emit('drag-item',item,$event)" @dragover="$emit('hover-folder',item,$event)" @dragleave="$emit('leave-folder',item,$event)"
              @dragend="$emit('end-drag')" @drop="item.type==='folder' && $emit('drop-folder',item.id,$event)" @click="$emit('activate',item,index,$event)"
              :aria-selected="isSelectable(item) ? isSelected(item) : undefined" @contextmenu.prevent="$emit('menu',item,$event)">
              <td v-for="column in activeColumns" :key="column.key" :data-field="column.key">
                <div v-if="column.key==='name'" class="resource-name">
                  <button type="button" class="table-title" :aria-keyshortcuts="actions ? 'Shift+F10' : undefined"
                    @keydown.shift.f10.prevent="actions && $emit('menu',item,$event)" :title="(isSelectable(item) ? '选择 ' : '打开 ')+item.name" :aria-pressed="isSelectable(item) ? isSelected(item) : undefined">
                    <div v-if="item.type==='folder' && !trash && !displayDetails" class="file-thumbnail list-thumbnail folder-thumbnail"><FolderGlyph :icon="item.icon" :color="item.color" :size="31" /></div>
                    <FolderGlyph v-else-if="item.type==='folder'" :icon="item.icon" :color="item.color" :size="25" />
                    <div v-else-if="item.type==='document' && !trash && !displayDetails" class="file-thumbnail list-thumbnail document-thumbnail"><FileText :size="25" aria-hidden="true" /></div>
                    <span v-else-if="item.type==='document'" class="item-glyph document-glyph"><FileText :size="19" aria-hidden="true" /></span>
                    <MediaThumbnail v-else-if="!trash && !displayDetails" class="list-thumbnail" :item="item"
                      :duration="item.durationMs ? timestamp(item.durationMs) : undefined"
                      :progress="item.durationMs && item.positionMs ? Math.min(100, item.positionMs / item.durationMs * 100) : undefined" />
                    <span v-else class="item-glyph"><MediaGlyph :audio="item.mediaKind==='AUDIO'" /></span>
                    <span class="list-title-meta"><strong>{{ item.name }}</strong>
                      <small v-if="item.type==='document' && !displayDetails">{{ kindLabel(item) }}</small>
                      <small v-else-if="item.type==='video' && item.mediaStatus!=='READY'">{{ mediaStatus[item.mediaStatus] || item.mediaStatus }}</small>
                      <small v-else-if="item.type==='video' && (item.online || item.localFileKey)">{{ cardMeta(item) }}</small>
                      <small v-else-if="item.type==='video' && !trash && !displayDetails && item.durationMs">{{ item.lastStudiedAt ? relativeTime(item.lastStudiedAt)+' · ' : '' }}{{ timestamp(item.positionMs) }} / {{ timestamp(item.durationMs) }}</small>
                    </span>
                  </button>
                  <UiButton v-if="actions" class="touch-menu" variant="icon" aria-label="更多操作" @click.stop="$emit('menu',item,$event)"><Ellipsis :size="18" /></UiButton>
                </div>
                <template v-else-if="column.key==='type'">{{ kindLabel(item) }}</template>
                <template v-else-if="column.key==='size'">{{ item.type==='video' && (!item.online || item.localFileKey) ? fileSize(item.sizeBytes) : '—' }}</template>
                <template v-else-if="column.key==='duration'">{{ item.type==='video' && item.durationMs ? timestamp(item.durationMs) : '—' }}</template>
                <template v-else-if="column.key==='tags'">
                  <div v-if="item.type==='video'" class="tag-list"><span v-for="tag in item.tags" :key="tag.id" class="tag" :style="{ '--tag-color':tag.color }">{{ tag.name }}</span></div><span v-else>—</span>
                </template>
                <template v-else-if="column.key==='status'">
                  <span v-if="item.type==='video'" :class="['status-pill', { succeeded:item.subtitleStatus==='READY' }]">{{ subtitleStatus[item.subtitleStatus] || '无字幕' }}</span><span v-else>—</span>
                </template>
                <template v-else-if="column.key==='position'">{{ item.type==='video' ? item.completed ? '已完成' : item.positionMs ? timestamp(item.positionMs) : '未开始' : '—' }}</template>
                <template v-else-if="column.key==='updated'">
                  <time v-if="item.type!=='folder' && item.updatedAt" :datetime="item.updatedAt" :title="dateTime(item.updatedAt)">{{ shortDate.format(new Date(item.updatedAt)) }}</time>
                  <span v-else>—</span>
                </template>
              </td>
            </tr>
          </tbody>
        </table>
        <slot name="more"/>
      </div>
</template>

<style scoped>
.resource-name { display:flex; align-items:center; min-width:0; }
.resource-name .table-title { min-width:0; flex:1; }
.resource-name .list-title-meta { grid-template-columns:minmax(0,1fr); }
.resource-name .list-title-meta strong { max-width:100%; }
.resource-name .list-thumbnail:is(.no-cover,.folder-thumbnail,.document-thumbnail) { width:32px; height:36px; border:0; }
.resource-name .no-cover :deep(.thumb-duration) { display:none; }
.media-list-table .resource-name .table-title { gap:10px; }
.media-list-table .resource-name .list-title-meta strong { white-space:normal; overflow-wrap:anywhere; display:-webkit-box; -webkit-box-orient:vertical; -webkit-line-clamp:2; }
.workspace-table time { font-size:.875rem; font-variant-numeric:tabular-nums; }
.resource-name .touch-menu { display:none; }
@media (any-pointer:coarse), (max-width:720px) {
  .resource-name .touch-menu { display:inline-flex; flex:none; }
}
.detail-table { table-layout: fixed; border-collapse: separate; border-spacing: 0 3px; }
.detail-table th { height: 34px; background: var(--surface); border-bottom: 1px solid var(--border); }
.detail-table td { height: 40px; border-top: 0; overflow: hidden; text-overflow: ellipsis; }
.detail-table tbody tr:nth-child(even):not(:hover,.selected,.folder-drop-target) > td { background: var(--soft); }
.detail-table td:first-child { border-radius: 6px 0 0 6px; }
.detail-table td:last-child { border-radius: 0 6px 6px 0; }
.folder-thumbnail.file-thumbnail { background:transparent; }
.document-thumbnail.file-thumbnail, .document-glyph { background:transparent; color:var(--muted); }
.detail-table .item-glyph { width: 27px; height: 27px; }
.detail-table .table-title { max-width: 100%; }
.detail-table .table-title > span:last-child { min-width: 0; }
.detail-table .table-title strong { max-width: 100%; }
.folder-drop-target.file-card { outline: 2px solid var(--accent); outline-offset: -2px; }
.folder-drop-target > td { background: var(--accent-wash); }
.folder-drop-target > td:first-child { box-shadow: inset 3px 0 var(--accent); }
</style>
