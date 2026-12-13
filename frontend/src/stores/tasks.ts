import { defineStore } from 'pinia'
import { computed, ref } from 'vue'
import { api, apiPath, query } from '../api/http'
import type { Page, Task } from '../types/model'

export const useTasks = defineStore('tasks', () => {
  const tasks = ref<Task[]>([])
  const version = ref(0)
  const active = computed(() => tasks.value.filter(task => ['QUEUED', 'RUNNING', 'CANCEL_REQUESTED'].includes(task.status)).length)
  let stream: EventSource | undefined
  let poll = 0
  let update = 0
  let generation = 0
  async function sync() {
    const request = generation
    const result = await api<Page<Task>>('/tasks' + query({ size: 100 }))
    if (request === generation) {
      tasks.value = result.items
      version.value++
    }
  }
  function connect() {
    if (stream) return
    void sync().catch(() => {})
    stream = new EventSource(apiPath('/tasks/events'))
    stream.onmessage = () => {
      clearTimeout(update)
      update = window.setTimeout(() => void sync().catch(() => {}), 190)
    }
    poll = window.setInterval(() => void sync().catch(() => {}), 9000)
  }
  function disconnect() {
    generation++
    stream?.close()
    stream = undefined
    clearInterval(poll)
    clearTimeout(update)
    tasks.value = []
  }
  return { tasks, version, active, connect, disconnect, sync }
})
