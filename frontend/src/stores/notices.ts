import { defineStore } from 'pinia'
import { ref } from 'vue'
import { errorText } from '../api/http'

export const useNotices = defineStore('notices', () => {
  const items = ref<{ id: number; text: string; error: boolean; group?: string }[]>([])
  let sequence = 0
  function close(id: number) {
    items.value = items.value.filter(item => item.id !== id)
  }
  function show(text: string, error = false, group?: string) {
    if (group && !error) items.value = items.value.filter(item => item.error || item.group !== group)
    const id = ++sequence
    items.value.push({ id, text, error, group })
    window.setTimeout(() => close(id), 4800)
  }
  function failed(error: unknown) { show(errorText(error), true) }
  return { items, show, failed, close }
})
