<script setup lang="ts">
import { computed } from 'vue'
import { RotateCcw } from 'lucide-vue-next'
import UiButton from '../../components/UiButton.vue'
import FolderGlyph from './FolderGlyph.vue'
import { folderIcons } from './folderIcons'

const icon = defineModel<string>('icon',{required:true})
const color = defineModel<string>('color',{required:true})
const symbolMode = computed(() => icon.value.startsWith('symbol:'))
const symbol = computed({
  get:() => symbolMode.value ? icon.value.slice(7) : '',
  set:value => { icon.value = 'symbol:'+value.trim() },
})
const palette = [
  { name:'金色', value:'#CB8B2F' }, { name:'珊瑚红', value:'#D45D62' }, { name:'紫色', value:'#8964DB' },
  { name:'蓝色', value:'#4C76DB' }, { name:'松绿', value:'#198675' }, { name:'灰色', value:'#70788A' },
]
function reset() {
  icon.value = 'folder'
  color.value = ''
}
</script>

<template>
  <div class="appearance">
    <div class="appearance-preview">
      <FolderGlyph :icon="icon" :color="color" :size="52" />
      <span>文件夹预览</span>
      <UiButton size="small" variant="ghost" @click="reset"><RotateCcw :size="13" /> 恢复默认</UiButton>
    </div>
    <fieldset>
      <legend>图标</legend>
      <div class="appearance-options">
        <button type="button" aria-label="普通文件夹" title="普通文件夹" :aria-pressed="icon==='folder'" @click="icon='folder'"><FolderGlyph :color="color" /></button>
        <button v-for="(option,key) in folderIcons" :key="key" type="button" :aria-label="option.label" :title="option.label"
          :aria-pressed="icon===key" @click="icon=key"><FolderGlyph :icon="key" :color="color" /></button>
        <button type="button" :aria-pressed="symbolMode" @click="!symbolMode && (icon='symbol:')">自定义符号</button>
      </div>
      <label v-if="symbolMode" class="symbol-input">输入一个符号或表情<input v-model="symbol" maxlength="32" required placeholder="例如 🎬" /></label>
    </fieldset>
    <fieldset>
      <legend>填充颜色</legend>
      <div class="appearance-options">
        <button type="button" :aria-pressed="!color" @click="color=''">主题色</button>
        <button v-for="item in palette" :key="item.value" type="button" :aria-label="item.name" :title="item.name"
          :aria-pressed="color===item.value" @click="color=item.value"><span class="swatch" :style="{backgroundColor:item.value}" /></button>
        <label class="custom-color">自选颜色<input type="color" aria-label="自选颜色" :value="color || '#4C76DB'"
          @input="color=($event.target as HTMLInputElement).value.toUpperCase()" /></label>
      </div>
    </fieldset>
  </div>
</template>

<style scoped>
.appearance { display:grid; gap:12px; }
.appearance-preview { display:flex; align-items:center; gap:10px; color:var(--muted); }
.appearance-preview button { margin-inline-start:auto; }
.appearance fieldset { border:0; margin:0; padding:0; min-width:0; }
.appearance legend { margin-bottom:5px; font-size:.88rem; font-weight:650; }
.appearance-options { display:flex; flex-wrap:wrap; align-items:center; gap:5px; }
.appearance-options > button,.appearance-options > label { min-width:37px; min-height:37px; padding:4px 7px; display:inline-flex; align-items:center; justify-content:center; gap:5px; border:1px solid var(--border); border-radius:7px; font-size:.82rem; }
.appearance-options > button:hover,.appearance-options > button[aria-pressed="true"] { background:var(--accent-wash); border-color:var(--accent-ink); }
.appearance-options .custom-color { display:inline-flex; cursor:pointer; }
.custom-color input { width:22px; min-height:22px!important; height:22px; padding:0!important; border:0!important; cursor:pointer; }
.swatch { width:17px; height:17px; border-radius:50%; border:1px solid #0002; }
.symbol-input { margin-top:7px; }
</style>
