<script setup lang="ts" generic="T extends string | number = string">
import { Fragment, Text, computed, isVNode, onMounted, ref, useSlots, type VNode } from 'vue'
import { Check, ChevronDown } from 'lucide-vue-next'
import { SelectRoot, SelectTrigger, SelectPortal, SelectContent, SelectViewport, SelectItem, SelectItemText, SelectItemIndicator } from 'reka-ui'

defineOptions({ inheritAttrs: false })
const props = defineProps<{ disabled?: boolean; required?: boolean; value?: T; displayLabel?: string }>()
const model = defineModel<T>()
const emit = defineEmits<{ change: [event: { target: { value: string } }] }>()
const slots = useSlots()
const trigger = ref<InstanceType<typeof SelectTrigger>>()
const label = ref('')
const portalTarget = ref<HTMLElement | string>('body')
function toggle(open: boolean) {
  if (!open) return
  const fullscreen = document.fullscreenElement
  portalTarget.value = fullscreen instanceof HTMLElement && fullscreen.contains(trigger.value?.$el)
    ? fullscreen : 'body'
}
onMounted(() => {
  const element = (trigger.value?.$el as HTMLElement | undefined)?.closest('label')
  if (element) label.value = [...element.childNodes].filter(node=>node.nodeType===Node.TEXT_NODE)
    .map(node=>node.textContent).join('').trim()
})
type Choice = { id: string; value: string | number; label: string; disabled: boolean }
function labelOf(node: unknown): string {
  if (Array.isArray(node)) return node.map(labelOf).join('')
  if (isVNode(node)) return node.type === Text || node.type === Fragment ? labelOf(node.children) : ''
  return typeof node === 'string' || typeof node === 'number' ? String(node) : ''
}
function choices(nodes: VNode[]): Choice[] {
  return nodes.flatMap(node => {
    if (node.type === Fragment && Array.isArray(node.children)) return choices(node.children.filter(isVNode))
    if (node.type !== 'option') return []
    const label = labelOf(node.children).trim()
    const value = node.props?.value ?? label
    return [{ id:'option:'+value, value, label, disabled: node.props?.disabled === true || node.props?.disabled === '' }]
  })
}
const options = computed(() => choices(slots.default?.() ?? []))
const selected = computed(() => options.value.find(option => String(option.value) === String(model.value ?? props.value ?? options.value[0]?.value)))
function choose(id: string) {
  const option = options.value.find(item => item.id === id)
  if (!option) return
  model.value = option.value as T
  emit('change', {target:{value:String(option.value)}})
}
</script>

<template>
  <SelectRoot :model-value="selected?.disabled && required ? undefined : selected?.id" :required="required" :disabled="disabled" @update:open="toggle" @update:model-value="value => typeof value==='string' && choose(value)">
    <SelectTrigger ref="trigger" :aria-label="label || undefined" v-bind="$attrs" type="button" class="select-trigger" :data-value="selected?.value">
      <span>{{ displayLabel ?? (selected?.label || '请选择') }}</span><ChevronDown :size="15" />
    </SelectTrigger>
    <SelectPortal :to="portalTarget">
      <SelectContent class="select-menu" position="popper" align="start" :side-offset="5" :collision-padding="8">
        <SelectViewport class="select-items">
          <SelectItem v-for="option in options" :key="option.id" :value="option.id" :disabled="option.disabled" class="select-option">
            <SelectItemText>{{ option.label }}</SelectItemText>
            <SelectItemIndicator><Check :size="16" /></SelectItemIndicator>
          </SelectItem>
        </SelectViewport>
      </SelectContent>
    </SelectPortal>
  </SelectRoot>
</template>
