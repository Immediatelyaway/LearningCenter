<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { api, errorText } from '../../api/http'
import TableHead from '../../components/TableHead.vue'
import { tableWidth, sortTableRows } from '../../components/tableSorting'
import UiSelect from '../../components/UiSelect.vue'

interface Totals {
  requests: number
  measuredRequests: number
  inputMeasuredRequests: number
  outputMeasuredRequests: number
  inputTokens: number
  outputTokens: number
  totalTokens: number
}
type Summary = Totals & { models: (Totals & { providerId?: string; providerName: string; modelIdentifier: string })[] }

const days = ref('30')
const report = ref<Summary>()
const error = ref('')
const loading = ref(false)
const columns=[{key:'model',label:'模型'},{key:'input',label:'输入'},{key:'output',label:'输出'},{key:'total',label:'总 Token'},{key:'requests',label:'有总量 / 调用'}] as const
const widths=ref([190,85,85,102,115])
const order=ref('')
const models=computed(() => sortTableRows(report.value?.models || [],order.value,(row,key) => {
  if (key==='model') return row.modelIdentifier
  if (key==='input') return row.inputMeasuredRequests ? row.inputTokens : undefined
  if (key==='output') return row.outputMeasuredRequests ? row.outputTokens : undefined
  if (key==='total') return row.measuredRequests ? row.totalTokens : undefined
  return row.requests
}))
const format = new Intl.NumberFormat('zh-CN')
const count = (value: number, measured: number) => measured ? format.format(value) : '—'

watch(days, async (value, _previous, onCleanup) => {
  const pending = new AbortController()
  onCleanup(() => pending.abort())
  loading.value = true
  report.value = undefined
  error.value = ''
  try {
    report.value = await api<Summary>('/ai/model-usage?days=' + value, {signal:pending.signal})
  } catch (failure) {
    if (!pending.signal.aborted) error.value = errorText(failure)
  } finally {
    if (!pending.signal.aborted) loading.value = false
  }
}, {immediate:true})
</script>

<template>
  <section class="settings-card usage-card">
    <div class="section-heading">
      <h2>模型用量</h2>
      <UiSelect v-model="days" aria-label="统计时段">
        <option value="7">最近 7 天</option><option value="30">最近 30 天</option><option value="90">最近 90 天</option>
      </UiSelect>
    </div>
    <p v-if="loading" class="muted" role="status">正在读取模型用量…</p>
    <p v-else-if="error" class="error-text" role="alert">{{ error }}</p>
    <p v-else-if="!report?.requests" class="muted">这个时段还没有模型调用。</p>
    <template v-else>
      <dl class="usage-totals">
        <div><dt>总 Token</dt><dd>{{ count(report.totalTokens,report.measuredRequests) }}</dd></div>
        <div><dt>输入 Token</dt><dd>{{ count(report.inputTokens,report.inputMeasuredRequests) }}</dd></div>
        <div><dt>输出 Token</dt><dd>{{ count(report.outputTokens,report.outputMeasuredRequests) }}</dd></div>
        <div><dt>调用次数</dt><dd>{{ format.format(report.requests) }}</dd></div>
      </dl>
      <p class="muted usage-note">{{ report.measuredRequests }}/{{ report.requests }} 次调用有可统计的 Token 总量，统计包含连接短测。</p>
      <div class="usage-table" tabindex="0" role="region" aria-label="各模型用量">
        <table class="data-table workspace-table" :style="tableWidth(widths)">
          <colgroup><col v-for="(width,index) in widths" :key="index" :style="{width:width+'px'}" /></colgroup>
          <thead><tr><TableHead v-for="(column,index) in columns" :key="column.key" :label="column.label" :column="column.key"
            :order="order" :width="widths[index]" @sort="order=$event" @resize="widths[index]=$event" /></tr></thead>
          <tbody>
            <tr v-for="row in models" :key="JSON.stringify([row.providerId,row.providerName,row.modelIdentifier])">
              <th scope="row"><strong>{{ row.modelIdentifier }}</strong><small class="muted">{{ row.providerName }}</small></th>
              <td>{{ count(row.inputTokens,row.inputMeasuredRequests) }}</td><td>{{ count(row.outputTokens,row.outputMeasuredRequests) }}</td>
              <td>{{ count(row.totalTokens,row.measuredRequests) }}</td><td>{{ row.measuredRequests }} / {{ row.requests }}</td>
            </tr>
          </tbody>
        </table>
      </div>
    </template>
  </section>
</template>

<style scoped>
.usage-card { display:grid; gap:12px; }
.usage-card .section-heading { flex-wrap:wrap; }
.usage-totals { display:grid; grid-template-columns:repeat(auto-fit,minmax(104px,1fr)); gap:8px; margin:0; }
.usage-totals div { border-radius:7px; background:var(--soft); padding:10px; min-width:0; }
.usage-totals dt,.usage-note { color:var(--muted); font-size:.82rem; }
.usage-totals dd { font-size:1.18rem; margin:2px 0 0; font-weight:650; overflow-wrap:anywhere; }
.usage-table { overflow:auto; height:clamp(170px,39dvh,420px); }
.usage-table table { min-width:460px; }
.usage-table th[scope="row"] { text-transform:none; background:transparent; }
.usage-table th[scope="row"] small { display:block; font-weight:400; }
.usage-totals,.usage-table { font-variant-numeric:tabular-nums; }
</style>
