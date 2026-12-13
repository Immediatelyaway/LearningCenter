<script setup lang="ts">
import UiSelect from '../../components/UiSelect.vue'
import { subtitleLanguages } from '../study/languages'

const source = defineModel<string>('source', { required:true })
const target = defineModel<string>('target', { required:true })
</script>

<template>
  <div class="form-columns">
    <label>字幕源语言<UiSelect v-model="source" aria-label="字幕源语言">
      <option v-for="[code,name] in subtitleLanguages" :key="code" :value="code">{{ name }}</option>
    </UiSelect></label>
    <label>翻译目标语言<UiSelect v-model="target" aria-label="翻译目标语言">
      <option v-for="[code,name] in subtitleLanguages" :key="code" :value="code">{{ name }}</option>
    </UiSelect></label>
  </div>
</template>
