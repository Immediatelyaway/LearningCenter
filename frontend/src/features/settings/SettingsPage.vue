<script setup lang="ts">
import { embedded, lite } from '../../app/edition'
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { Globe2, Monitor, Moon, Sun, UserRound } from 'lucide-vue-next'
import { api } from '../../api/http'
import { useNotices } from '../../stores/notices'
import { defaultFontSize, useSession } from '../../stores/session'
import type { Preferences, User } from '../../types/model'
import AccountMailDialog from '../../components/AccountMailDialog.vue'
import UiButton from '../../components/UiButton.vue'
import UiSelect from '../../components/UiSelect.vue'
import UiDialog from '../../components/UiDialog.vue'
import ProviderSettings from './ProviderSettings.vue'
import LearningDefaults from './LearningDefaults.vue'
import { defaultAccent } from '../../app/accent'
import { subtitleLanguages } from '../study/languages'
import { accentOptions, playbackDefaults, practiceDefaults } from './preferenceOptions'

const route = useRoute()
const session = useSession()
const notices = useNotices()
const section = computed(() => String(route.params.section))
const headings: Record<string, { title: string; description: string }> = {
  profile: { title:'个人资料', description:embedded ? '编辑这台电脑上的学习资料。' : '管理账户资料与登录安全。' },
  appearance: { title:'外观', description:'设置工作空间的配色和显示方式。' },
  general: { title:'学习偏好', description:lite ? '设置播放、字幕和查词的默认行为。' : '设置播放、字幕、自测和查词的默认行为。' },
  ai: { title:'AI 供应商与模型', description:lite ? '设置语音识别、画面字幕和翻译偏好。' : '连接模型服务，设置对话、语音识别、画面字幕和翻译偏好。' },
}
const username = ref(session.user?.username || '')
const nickname = ref(session.user?.nickname || '')
const currentPassword = ref('')
const newPassword = ref('')
const passwordOpen = ref(false)
const emailOpen = ref(false)
const emailAllowed = ref(false)
const fontSize = ref(Number(session.preferences.preferences.fontSize ?? defaultFontSize))
const subtitleFontSize = ref(Number(session.preferences.preferences.subtitleFontSize || 15))
const learningLanguage = ref(String(session.preferences.preferences.learningLanguage || 'en'))
const nativeLanguage = ref(String(session.preferences.preferences.nativeLanguage || 'zh-CN'))
const playbackRate = ref(Number(session.preferences.preferences.playbackRate || 1))
const subtitleMode = ref(String(session.preferences.preferences.subtitleMode || 'BILINGUAL'))
const playback = ref(playbackDefaults(session.preferences.preferences))
const practice = ref(practiceDefaults(session.preferences.preferences))
const pronunciation = ref(String(session.preferences.preferences.pronunciation || 'US'))
const themes = [{ key:'light', title:'浅色', icon:Sun },{ key:'dark', title:'深色', icon:Moon },{ key:'system', title:'跟随系统', icon:Monitor }] as const
async function save(patch: Partial<Preferences>, report = false) {
  try { await session.save(patch); if (report) notices.show('偏好已保存') }
  catch (error) { notices.failed(error) }
}
async function profile() {
  try { session.user = await api<User>('/users/me',{method:'PATCH',body:{username:username.value,nickname:nickname.value}}); notices.show('个人资料已保存') }
  catch (error) { notices.failed(error) }
}
async function avatar(event: Event) {
  const input = event.currentTarget as HTMLInputElement
  const file = input.files?.[0]
  if (!file) return
  try { const form = new FormData(); form.set('file',file); session.user = await api<User>('/users/me/avatar',{method:'POST',body:form}); notices.show('头像已更新') }
  catch (error) { notices.failed(error) }
  input.value = ''
}
async function password() {
  try {
    await api('/users/me/password',{method:'PUT',body:{currentPassword:currentPassword.value,newPassword:newPassword.value}})
    currentPassword.value='';newPassword.value='';passwordOpen.value=false;notices.show('密码已更新')
  } catch(error) { notices.failed(error) }
}
function updateEmail(user: User) {
  session.user = user
  notices.show('邮箱已更新')
}
async function resetAppearance() {
  await save({ theme:'system', accentColor:defaultAccent, density:'standard', layout:{}, layoutVersion:1, preferences:{fontSize:defaultFontSize,subtitleFontSize:15} }, true)
  fontSize.value=defaultFontSize;subtitleFontSize.value=15
}
onMounted(() => { void api<{accountEmail:boolean}>('/auth/capabilities').then(result=>{emailAllowed.value=result.accountEmail}).catch(()=>{}) })
</script>
<template>
  <div class="page settings-page">
    <div class="breadcrumbs"><span>设置</span><span>›</span><span>{{ headings[section]?.title }}</span></div>
    <div class="page-heading"><div><h1>{{ headings[section]?.title }}</h1><p>{{ headings[section]?.description }}</p></div></div>
    <div class="mobile-settings-tabs"><RouterLink v-for="(heading,key) in headings" :key="key" :to="'/settings/'+key">{{ heading.title }}</RouterLink></div>
    <ProviderSettings v-if="section==='ai'" />
    <div v-else-if="section==='profile'" class="settings-card-wrap">
      <section class="settings-card">
        <h2>账户资料</h2>
        <div class="settings-avatar"><div class="avatar"><img v-if="session.user?.avatarUrl" :src="session.user.avatarUrl" alt=""/><UserRound v-else :size="25" /></div><label class="ui-button default">更换头像<input type="file" class="sr-only" accept="image/jpeg,image/png" aria-label="更换头像" @change="avatar" /></label><small>JPG 或 PNG，最多 2 MB</small></div>
        <form class="form-stack" @submit.prevent="profile"><label>昵称<input v-model.trim="nickname" required maxlength="80" autocomplete="nickname"/></label><label>用户名<input v-model.trim="username" required minlength="3" maxlength="40" autocomplete="username" /></label><label v-if="!embedded">邮箱<input :value="session.user?.email" readonly type="email" /></label><div class="dialog-footer"><UiButton type="submit" variant="primary">保存资料</UiButton></div></form>
      </section>
      <section v-if="!embedded" class="settings-card"><h2>登录安全</h2><div class="setting-row"><div><strong>账户密码</strong><small>使用当前密码确认修改。</small></div><UiButton @click="currentPassword='';newPassword='';passwordOpen=true">修改密码</UiButton></div><div v-if="emailAllowed" class="setting-row"><div><strong>登录邮箱</strong><small>验证新的邮箱后更新。</small></div><UiButton @click="emailOpen=true">更改邮箱</UiButton></div></section>
    </div>
    <div v-else-if="section==='appearance'" class="settings-card-wrap">
      <section class="settings-card"><h2>主题</h2>
        <div class="theme-options">
          <button v-for="theme in themes" :key="theme.key" :class="['theme-option',theme.key,{ selected:session.preferences.theme===theme.key }]" :aria-pressed="session.preferences.theme===theme.key" @click="save({theme:theme.key})">
            <div class="theme-preview"><div class="theme-preview-sidebar"/><div class="theme-preview-content"><i/><i/><i/></div></div>
            <span><component :is="theme.icon" :size="16" />{{ theme.title }}</span>
          </button>
        </div>
        <div class="setting-row"><div><strong>强调色</strong><small>用于导航、主要按钮、选中状态和时间轴。</small></div><div class="swatches"><button v-for="color in accentOptions" :key="color.hex" :title="color.name" :aria-label="color.name" :aria-pressed="session.preferences.accentColor.toLowerCase()===color.hex" :style="{background:color.hex}" @click="save({accentColor:color.hex})"></button><input type="color" :value="session.preferences.accentColor" class="custom-accent" aria-label="自定义强调色" title="自定义强调色" @change="save({accentColor:($event.target as HTMLInputElement).value})" /></div></div>
      </section>
      <section class="settings-card"><h2>显示</h2>
        <div class="setting-row"><strong>显示密度</strong><UiSelect :value="session.preferences.density" aria-label="显示密度" @change="save({density:($event.target as HTMLSelectElement).value as Preferences['density']})"><option value="compact">紧凑</option><option value="standard">标准</option><option value="comfortable">舒适</option></UiSelect></div>
        <div class="setting-row"><strong>界面字号</strong><UiSelect v-model="fontSize" aria-label="界面字号" @change="save({preferences:{fontSize}})"><option v-for="size in [12,13,14,15,16,17,18]" :key="size" :value="size">{{ size }} px</option></UiSelect></div>
        <div class="setting-row"><strong>字幕字号</strong><UiSelect v-model="subtitleFontSize" aria-label="字幕字号" @change="save({preferences:{subtitleFontSize}})"><option v-for="size in [12,13,14,15,16,17,18,20,22,24]" :key="size" :value="size">{{ size }} px</option></UiSelect></div>
      </section>
      <div><UiButton @click="resetAppearance">恢复默认外观和布局</UiButton></div>
    </div>
    <div v-else-if="section==='general'" class="settings-card-wrap">
      <LearningDefaults />
      <section class="settings-card"><h2><Globe2 :size="17" /> 字幕导入与播放</h2>
        <form class="form-stack" @submit.prevent="save({preferences:{learningLanguage,nativeLanguage,playbackRate,subtitleMode,pronunciation,...playback}},true)">
          <div class="form-columns">
            <label>导入字幕的外语<UiSelect v-model="learningLanguage"><option v-for="[code,name] in subtitleLanguages" :key="code" :value="code">{{ name }}</option></UiSelect></label>
            <label>导入字幕的主语言<UiSelect v-model="nativeLanguage"><option v-for="[code,name] in subtitleLanguages" :key="code" :value="code">{{ name }}</option></UiSelect></label>
          </div>
          <div class="form-columns"><label>默认播放速度<UiSelect v-model="playbackRate"><option v-for="value in [.5,.75,1,1.25,1.5,1.75,2]" :key="value" :value="value">{{ value }}×</option></UiSelect></label>
          <label>默认字幕显示<UiSelect v-model="subtitleMode"><option value="BILINGUAL">双语字幕</option><option value="LEARNING">仅外语</option><option value="NATIVE">仅主语言</option><option value="BLIND">盲听</option></UiSelect></label></div>
          <label>默认播放音量<UiSelect v-model="playback.playbackVolume"><option v-if="playback.playbackVolume % 10" :value="playback.playbackVolume">{{ playback.playbackVolume }}%</option><option v-for="value in 11" :key="value" :value="(value-1)*10">{{ (value-1)*10 }}%</option></UiSelect></label>
          <label class="inline-field"><input type="checkbox" v-model="playback.resumePlayback" /> 从上次位置继续播放</label>
          <label class="inline-field"><input type="checkbox" v-model="playback.videoCaptions" /> 在视频上显示字幕</label>
          <label class="inline-field"><input type="checkbox" v-model="playback.followCaptions" /> 台词列表跟随播放</label>
          <label>词典发音<UiSelect v-model="pronunciation"><option value="US">美式英语</option><option value="UK">英式英语</option></UiSelect></label>
          <div class="dialog-footer"><UiButton type="submit" variant="primary">保存学习偏好</UiButton></div>
        </form>
      </section>
      <section v-if="!lite" class="settings-card">
        <h2>自测默认设置</h2>
        <form class="form-stack" @submit.prevent="save({preferences:{...practice}},true)">
          <div class="form-columns">
            <label>默认题数<input v-model.number="practice.practiceQuestionCount" type="number" min="1" max="100" required /></label>
            <label>默认判题方式<UiSelect v-model="practice.practiceJudgeMode"><option value="IMMEDIATE">边做边判题</option><option value="AFTER_SUBMIT">提交后判题</option></UiSelect></label>
          </div>
          <div class="dialog-footer"><UiButton type="submit" variant="primary">保存自测默认设置</UiButton></div>
        </form>
      </section>
    </div>
    <UiDialog v-model="passwordOpen" title="修改密码"><form class="form-stack" @submit.prevent="password"><label>当前密码<input v-model="currentPassword" type="password" autocomplete="current-password" required /></label><label>新密码<input v-model="newPassword" type="password" autocomplete="new-password" required minlength="8" /></label><div class="dialog-footer"><UiButton type="submit" variant="primary">保存密码</UiButton></div></form></UiDialog>
    <AccountMailDialog v-if="emailAllowed && section==='profile'" v-model="emailOpen" mode="email" @updated="updateEmail" />
  </div>
</template>
