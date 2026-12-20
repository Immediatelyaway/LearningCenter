<script setup lang="ts">
import { openInTab, windowsDesktop } from '../../app/windowsDesktop'
import { Pin, PinOff, SquareArrowOutUpRight } from 'lucide-vue-next'
import { ContextMenuContent, ContextMenuItem, ContextMenuPortal, ContextMenuRoot, ContextMenuTrigger } from 'reka-ui'
import { useLibrary } from '../../stores/library'
import { useNotices } from '../../stores/notices'
import type { Folder as LibraryFolder } from '../../types/model'
import FolderGlyph from './FolderGlyph.vue'

const props = defineProps<{ item: LibraryFolder; shortcut?: boolean }>()
const emit = defineEmits<{ navigate: [] }>()
const library = useLibrary()
const notices = useNotices()

function startDrag(event: DragEvent) {
  if (!props.shortcut) library.beginDrag(event,[props.item])
}

function togglePin() {
  void library.setPinned([props.item.id],!library.isPinned(props.item.id)).catch(notices.failed)
}
</script>

<template>
  <ContextMenuRoot>
    <ContextMenuTrigger as-child>
      <RouterLink :to="'/library/' + item.id" :draggable="!shortcut" :title="item.name"
        @click="emit('navigate')" @dragstart="startDrag" @dragend="library.clearDrag">
        <FolderGlyph :icon="item.icon" :color="item.color" :size="16" /> <span>{{ item.name }}</span>
      </RouterLink>
    </ContextMenuTrigger>
    <ContextMenuPortal>
      <ContextMenuContent class="sidebar-folder-menu" :collision-padding="8" :aria-label="item.name + '操作'">
        <ContextMenuItem v-if="windowsDesktop" class="sidebar-folder-action" @select="openInTab('/library/'+item.id,item.name)?.catch(notices.failed)">
          <SquareArrowOutUpRight :size="15" /> 在新标签页中打开
        </ContextMenuItem>
        <ContextMenuItem class="sidebar-folder-action" @select="togglePin">
          <component :is="library.isPinned(item.id) ? PinOff : Pin" :size="15" />
          {{ library.isPinned(item.id) ? '从快捷访问移除' : '添加到快捷访问' }}
        </ContextMenuItem>
      </ContextMenuContent>
    </ContextMenuPortal>
  </ContextMenuRoot>
</template>

<style>
.sidebar-folder-menu { z-index:22; min-width:160px; padding:4px; }
.sidebar-folder-action { display:flex; align-items:center; gap:8px; padding:8px 9px; border-radius:6px; cursor:default; }
.sidebar-folder-action[data-highlighted] { outline:none; color:var(--accent-ink); background:var(--accent-wash); }
</style>
