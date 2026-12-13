<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter, RouterLink } from 'vue-router'
import { Download, ArrowRight, Captions, Eye, EyeOff, LibraryBig, Play, Volume2 } from 'lucide-vue-next'
import { useSession } from '../../stores/session'
import { desktopGuestAvailable, desktopGuestCredentials, desktopGuestEmail, rememberDesktopWorkspace, shouldOpenDesktopGuest } from '../../app/desktopGuest'
import { api, ApiError, errorText, resetCsrf } from '../../api/http'
import AccountMailDialog from '../../components/AccountMailDialog.vue'
import { useNotices } from '../../stores/notices'
import UiButton from '../../components/UiButton.vue'

const route = useRoute()
const router = useRouter()
const session = useSession()
const notices = useNotices()
type Login = { identifier: string; password: string }
const native = (window as Window & { webkit?: { messageHandlers?: {
  linguaLogin?: { postMessage(input: Record<string,string>): Promise<Login | null> }
} } }).webkit?.messageHandlers?.linguaLogin
const PasswordCredential = (window as Window & {
  PasswordCredential?: new (login: {id:string;password:string}) => Credential
}).PasswordCredential
const rememberKey = 'lingua.login.identifier'
let savedIdentifier = ''
try { savedIdentifier = localStorage.getItem(rememberKey) || '' } catch {}
const remember = ref(Boolean(savedIdentifier))
async function fillSavedLogin() {
  try {
    const saved = await native?.postMessage({action:'load'})
    if (!saved) { notices.show('本机暂无已保存的登录凭据。'); return }
    if (registering.value || busy.value) return
    identifier.value = saved.identifier
    password.value = saved.password
    remember.value = true
  } catch { notices.show('无法读取 macOS 钥匙串。',true) }
}
async function saveLogin(login: Login, enabled: boolean) {
  if (native) {
    try { await native.postMessage(enabled ? {action:'save', ...login} : {action:'remove'}) }
    catch { notices.show('登录成功，但无法更新 macOS 钥匙串。',true) }
    return
  }
  try {
    if (enabled) localStorage.setItem(rememberKey,login.identifier)
    else localStorage.removeItem(rememberKey)
  } catch {}
  if (enabled && PasswordCredential && navigator.credentials) {
    void navigator.credentials.store(new PasswordCredential({id:login.identifier,password:login.password})).catch(()=>{})
  }
}
const registering = computed(() => route.path === '/register')
const username = ref('')
const email = ref('')
const identifier = ref(native ? '' : savedIdentifier)
const password = ref('')
const visible = ref(false)
const busy = ref(false)
const error = ref('')
const mailEnabled = ref(false)
const resetOpen = ref(false)
const resetCompleted = ref(false)
const resetAddress = computed(() => identifier.value.includes('@') ? identifier.value : '')

const openingGuest = ref(false)
async function signInGuest(login: Login) {
  try {
    await session.enter('login', login)
    return true
  } catch (reason) {
    if (!(reason instanceof ApiError) || reason.code !== 'INVALID_CREDENTIALS') throw reason
    return false
  }
}
async function openGuest() {
  if (busy.value || openingGuest.value || registering.value) return
  openingGuest.value = true
  error.value = ''
  try {
    const credentials = await desktopGuestCredentials()
    const email = desktopGuestEmail(credentials.identifier)
    // The generated email stays the same when the guest changes their username.
    if (!await signInGuest({ ...credentials, identifier:email }) && !await signInGuest(credentials)) {
      await session.enter('register',{
        username:credentials.identifier, email, password:credentials.password,
      })
    }
    rememberDesktopWorkspace('guest')
    await openWorkspace()
  } catch (reason) { error.value = errorText(reason) }
  finally { openingGuest.value = false }
}

async function openWorkspace() {
  const next = route.query.next
  await router.replace(typeof next === 'string' && next.startsWith('/') && !next.startsWith('//') ? next : '/library')
}

watch(() => route.query.guest, value => {
  if (value === '1' && shouldOpenDesktopGuest()) void openGuest()
}, {immediate:true})

onMounted(async () => {
  try { mailEnabled.value = (await api<{ accountEmail: boolean }>('/auth/capabilities')).accountEmail }
  catch { mailEnabled.value = false }
})

watch(registering, () => {
  resetOpen.value = false
  resetCompleted.value = false
  password.value = ''
  visible.value = false
})

function resetPassword(address: string) {
  identifier.value = address
  password.value = ''
  error.value = ''
  resetCompleted.value = true
  resetCsrf()
}
async function submit() {
  if (openingGuest.value || busy.value) return
  busy.value = true
  error.value = ''
  try {
    if (registering.value) await session.enter('register', { username: username.value, email: email.value, password: password.value })
    else {
      const login = { identifier: identifier.value, password: password.value }
      const enabled = remember.value
      await session.enter('login', login)
      await saveLogin(login, enabled)
    }
    rememberDesktopWorkspace('account')
    password.value = ''
    await openWorkspace()
  } catch (reason) { error.value = errorText(reason) }
  finally { busy.value = false }
}
</script>

<template>
  <div class="auth-shell">
    <div class="auth-content">
      <RouterLink to="/library" class="auth-brand"><img src="/mark.svg" alt="" /> 映语</RouterLink>
      <div class="auth-form">
        <h1 :class="{ 'login-title':!registering }">{{ registering ? '创建账户' : '登录' }}</h1>
        <p v-if="registering">创建你的个人英语学习工作空间。</p>
        <form :key="route.path" class="form-stack" @submit.prevent="submit">
          <template v-if="registering">
            <label>用户名<input v-model.trim="username" autocomplete="username" required maxlength="32" placeholder="输入用户名" /></label>
            <label>邮箱<input v-model.trim="email" type="email" autocomplete="email" required placeholder="you@example.com" /></label>
          </template>
          <label v-else>邮箱或用户名<input v-model.trim="identifier" name="username" autocomplete="username" required placeholder="输入邮箱或用户名" /></label>
          <label>密码<span class="input-with-button"><input v-model="password" name="password" aria-label="密码" :type="visible ? 'text' : 'password'" :autocomplete="registering ? 'new-password' : 'current-password'" :minlength="registering ? 8 : undefined" required :placeholder="registering ? '至少 8 个字符' : '输入密码'" /><button type="button" class="icon-button" :title="visible ? '隐藏密码' : '显示密码'" :aria-label="visible ? '隐藏密码' : '显示密码'" @click="visible=!visible"><component :is="visible ? EyeOff : Eye" :size="17" /></button></span></label>
          <div v-if="!registering" class="login-options">
            <label class="inline-field"><input v-model="remember" type="checkbox" :disabled="busy" /> 保存账号和密码</label>
            <button v-if="native" type="button" class="bare-link" :disabled="busy" @click="fillSavedLogin">填入已保存凭据</button>
          </div>
          <p v-if="error" class="error-text" role="alert">{{ error }}</p>
          <p v-if="resetCompleted" class="muted" role="status">密码已重置，请使用新密码登录。</p>
          <UiButton type="submit" variant="primary" :disabled="busy || openingGuest">{{ busy ? '请稍候…' : registering ? '创建账户' : '登录' }}<ArrowRight :size="16" /></UiButton>
        </form>
        <UiButton v-if="desktopGuestAvailable && !registering" class="guest-entry" :disabled="busy || openingGuest" @click="openGuest">
          {{ openingGuest ? '正在打开本机工作区…' : '免登录使用' }}
        </UiButton>
        <div v-if="!registering && mailEnabled" class="auth-switch">
          <button type="button" class="bare-link" @click="resetOpen=true">忘记密码？</button>
        </div>
        <div v-if="!desktopGuestAvailable" class="auth-switch"><a class="desktop-download" href="/downloads/"><Download :size="15"/> 下载桌面版</a></div>
        <div class="auth-switch">{{ registering ? '已有账户？' : '还没有账户？' }}<RouterLink :to="{path:registering ? '/login' : '/register',query:{next:route.query.next}}" @click="error=''">{{ registering ? '登录' : '创建账户' }}</RouterLink></div>
      </div>
    </div>
    <AccountMailDialog v-if="!registering && mailEnabled" v-model="resetOpen" mode="reset"
      :initial-email="resetAddress" @reset="resetPassword" />
    <div class="auth-preview" aria-hidden="true">
      <div class="auth-preview-canvas">
        <div class="preview-top"><i/><i/><i/></div>
        <div class="preview-layout">
          <div class="preview-nav"><LibraryBig :size="19" /><Captions :size="19" /></div>
          <div class="preview-player"><div class="preview-orbit"><Play :size="30" :fill="'currentColor'" /></div><div class="preview-player-controls"><Play :size="14" /><div/><Volume2 :size="14" /></div></div>
          <div class="preview-captions"><Captions :size="18" /><div/><div/><div/><div/><div/></div>
        </div>
      </div>
    </div>
  </div>
</template>


<style scoped>
.desktop-download { display:inline-flex; align-items:center; gap:6px; }
.guest-entry { width:100%; margin-top:12px; }
.login-title { text-align:center; margin-bottom:24px; }
.login-options { display:flex; flex-wrap:wrap; gap:8px 16px; align-items:center; justify-content:space-between; }
</style>
