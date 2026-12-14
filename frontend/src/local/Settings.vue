<script setup lang="ts">
import { computed } from 'vue'
import { useSession } from '../stores/session'
import { useNotices } from '../stores/notices'
import UiSelect from '../components/UiSelect.vue'
import UiButton from '../components/UiButton.vue'
import { busy,cloud,operate } from './runtime'
import { wordCount } from './lexicon'
import license from './ECDICT-LICENSE.txt?raw'
const session=useSession(),notices=useNotices()
const prefs=computed(()=>session.preferences)
function change(key:string,value:string|number|undefined) {
  if(value===undefined)return
  const patch=['theme','density','accentColor'].includes(key)?{[key]:value}:{preferences:{...prefs.value.preferences,[key]:value}}
  void session.save(patch).catch(notices.failed)
}
</script>
<template>
<div class="page settings">
  <div class="page-heading"><h1>设置</h1></div>
  <h2>外观</h2>
  <label>主题<UiSelect :model-value="prefs.theme" @update:model-value="change('theme',$event)"><option value="system">跟随系统</option><option value="light">浅色</option><option value="dark">深色</option></UiSelect></label>
  <label>主题色<UiSelect :model-value="prefs.accentColor" @update:model-value="change('accentColor',$event)"><option value="#000000">墨黑</option><option value="#514cdf">靛紫</option><option value="#2265d3">蓝色</option><option value="#138263">松绿</option></UiSelect></label>
  <label>字体大小<UiSelect :model-value="Number(prefs.preferences.fontSize||16)" @update:model-value="change('fontSize',Number($event))"><option v-for="n in [14,15,16,17,18,20]" :key="n" :value="n">{{n}} px</option></UiSelect></label>
  <label>列表密度<UiSelect :model-value="prefs.density" @update:model-value="change('density',$event)"><option value="compact">紧凑</option><option value="standard">标准</option><option value="comfortable">宽松</option></UiSelect></label>
  <h2>学习与模型</h2>
  <label>单词发音<UiSelect :model-value="String(prefs.preferences.pronunciation||'US')" @update:model-value="change('pronunciation',$event)"><option value="US">美式英语</option><option value="UK">英式英语</option></UiSelect></label>
  <label>本机字幕识别<UiSelect :model-value="String(prefs.preferences.language||'en-US')" @update:model-value="change('language',$event)"><option value="en-US">优先英语</option><option value="zh-CN">优先普通话</option></UiSelect></label>
  <small>使用设备的离线语音模型，无需 API 密钥。可用语言取决于系统支持和已下载的语言包。</small>
  <h2>存储</h2>
  <div class="row">iCloud 云盘<UiButton :disabled="busy" @click="operate(cloud?'disconnect':'connect')">{{cloud?'断开此设备':'连接文件夹'}}</UiButton></div>
  <small>仅同步放进 iCloud 的文件。学习计划、收藏、播放进度和设置保存在本设备。断开连接不会删除云盘文件。</small>
  <h2>关于映语</h2>
  <p>映语 0.6.0 · 离线公共词库 {{wordCount.toLocaleString()}} 条</p>
  <details><summary>ECDICT 词库许可</summary><pre>{{license}}</pre></details>
</div>
</template>
<style scoped>
.settings {max-width:840px;margin:0 auto}
.settings label,.row {display:flex;align-items:center;justify-content:space-between;gap:14px;padding:12px 0;border-bottom:1px solid var(--border)}
.settings label :deep(button) {width:145px}
h2 {margin:28px 0 6px}
small,details {display:block;line-height:1.65;margin-top:10px;color:var(--muted)}
summary {cursor:pointer}
pre {white-space:pre-wrap;font-size:.8rem}
</style>
