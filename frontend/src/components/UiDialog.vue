<script setup lang="ts">
import { nextTick, onBeforeUnmount, useSlots, watch } from 'vue'
import { DialogRoot, DialogTrigger, DialogPortal, DialogOverlay, DialogContent, DialogTitle, DialogClose, DialogDescription } from 'reka-ui'
import { isTabEvent } from '../app/windowsDesktop'
import { X } from 'lucide-vue-next'

const props = defineProps<{
  title: string; description?: string; wide?: boolean; stable?: boolean; busy?: boolean;
  size?: 'sm' | 'md' | 'lg' | 'xl'
  returnFocus?: HTMLElement; fallbackFocus?: HTMLElement
}>()
const emit = defineEmits<{ escapeKeyDown: [event: KeyboardEvent] }>()
const open = defineModel<boolean>({ required: true })
const slots = useSlots()
let opener: HTMLElement | undefined
let unmounting = false
onBeforeUnmount(() => { unmounting = true })

watch(open, active => {
  if (active) opener = document.activeElement instanceof HTMLElement ? document.activeElement : undefined
}, { flush:'sync', immediate:true })

function restoreFocus(event: Event) {
  if (event.defaultPrevented || (open.value && !unmounting)) return
  const focused = document.activeElement
  const closingScope = event.currentTarget
  if (focused?.closest('[role="dialog"]') && !(closingScope instanceof HTMLElement && closingScope.contains(focused))) return
  if (slots.trigger) return
  const target = [props.returnFocus, opener, props.fallbackFocus].find(element =>
    element?.isConnected && element !== document.body && !element.matches(':disabled') && !element.closest('[inert]'),
  )
  if (target) {
    event.preventDefault()
    void nextTick(() => {
      if (open.value && !unmounting) return
      const activeDialog = document.activeElement?.closest('[role="dialog"]')
      if (!activeDialog || activeDialog.contains(target)) target.focus({ preventScroll:true })
    })
  }
}
function escape(event: KeyboardEvent) {
  if (props.busy) event.preventDefault()
  else emit('escapeKeyDown', event)
}
</script>

<template>
  <DialogRoot v-model:open="open">
    <DialogTrigger v-if="$slots.trigger" as-child><slot name="trigger" /></DialogTrigger>
    <DialogPortal v-if="open">
      <div class="dialog-layer">
        <DialogOverlay class="dialog-backdrop" />
        <DialogContent :class="['dialog-card', { wide, 'stable-dialog':stable }]" :data-size="size ?? (wide ? 'lg' : 'md')" @close-auto-focus="restoreFocus"
          @escape-key-down="escape" @interact-outside="(busy || isTabEvent($event)) && $event.preventDefault()">
          <div class="dialog-top">
            <header class="dialog-heading">
              <div style="margin-inline-end:auto"><DialogTitle>{{ title }}</DialogTitle><DialogDescription v-if="description">{{ description }}</DialogDescription><DialogDescription v-else class="sr-only">{{ title }}</DialogDescription></div>
              <slot name="headingActions" />
              <DialogClose class="icon-button" title="关闭" aria-label="关闭" :disabled="busy"><X :size="17" /></DialogClose>
            </header>
            <slot name="header" />
          </div>
          <div class="dialog-body"><slot /></div>
          <div v-if="slots.footer" class="dialog-footer dialog-footer-bar"><slot name="footer" /></div>
        </DialogContent>
      </div>
    </DialogPortal>
  </DialogRoot>
</template>
