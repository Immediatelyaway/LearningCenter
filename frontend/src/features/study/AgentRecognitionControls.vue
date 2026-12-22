<script lang="ts">
export type AgentStrength = 'FAST' | 'BALANCED' | 'PRECISE' | 'ULTRA'
</script>

<script setup lang="ts">
const strength = defineModel<AgentStrength>('strength', {required:true})
defineProps<{ audioOnly:boolean; disabled:boolean; whisper:boolean }>()
const levels = [
  {id:'FAST', label:'低', video:'仅用语音转写合并断句、纠正明显错误。', audio:'按较长片段转写，合并断句、修正文字。'},
  {id:'BALANCED', label:'中', video:'听写并抽帧核对对白，合并重复画面。未发现字幕时，使用语音并定期检查画面。', audio:'缩短转写分段，按时间戳校对，复核遗漏。'},
  {id:'PRECISE', label:'高', video:'加密采样，核对专名、短句和字幕切换时间。无画面字幕时复听语音。', audio:'按更短片段校对，复核遗漏、重复与含糊的语句。'},
  {id:'ULTRA', label:'极高', video:'有画面字幕时每秒加采，用 Whisper 二次听写交叉核对。耗时和模型用量最高。', audio:'使用 Whisper 二次听写，比对两次转写并复核分歧。耗时较长。'},
] as const
</script>

<template>
  <fieldset class="strength" :disabled="disabled">
    <legend>识别强度</legend>
    <div class="levels">
      <label v-for="level in levels" :key="level.id">
        <input v-model="strength" type="radio" name="agent-level" :value="level.id"
          :disabled="!whisper && (level.id==='ULTRA' || (!audioOnly && level.id==='FAST'))" />
        <span>{{ level.label }}</span>
      </label>
    </div>
    <p class="muted" aria-live="polite">{{ levels.find(level=>level.id===strength)?.[audioOnly?'audio':'video'] }}</p>
    <p v-if="!whisper" class="muted">未启用 Whisper，部分档位不可用。{{ audioOnly ? '' : '当前仅按画面识别。' }}</p>
  </fieldset>
</template>

<style scoped>
.strength { min-width:0; border:0; margin:0; padding:0; }
.strength legend { font-weight:600; font-size:.9rem; }
.levels { display:grid; grid-template-columns:repeat(4,1fr); gap:3px; padding:3px; background:var(--soft); border-radius:10px; margin:8px 0; }
.levels label { position:relative; display:block; cursor:pointer; }
.levels input { position:absolute; opacity:0; inset:0; width:100%; height:100%; margin:0; cursor:inherit; }
.levels span { display:block; text-align:center; padding:8px 0; border-radius:7px; color:var(--muted); }
.levels input:checked + span { color:var(--surface); background:var(--text); }
.levels input:focus-visible + span { outline:2px solid var(--accent); outline-offset:1px; }
.levels input:disabled + span { opacity:.5; }
.strength p { font-size:.84rem; line-height:1.55; }
</style>
