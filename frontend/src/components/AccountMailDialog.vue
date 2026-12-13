<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { api, errorText } from '../api/http'
import type { User } from '../types/model'
import UiButton from './UiButton.vue'
import UiDialog from './UiDialog.vue'

const props = defineProps<{ mode: 'reset' | 'email'; initialEmail?: string }>()
const emit = defineEmits<{ reset: [email: string]; updated: [user: User] }>()
const open = defineModel<boolean>({ required: true })
const resetting = computed(() => props.mode === 'reset')
const address = ref('')
const currentPassword = ref('')
const token = ref('')
const newPassword = ref('')
const confirming = ref(false)
const busy = ref(false)
const error = ref('')
let dialogVersion = 0

watch(open, (isOpen) => {
  dialogVersion++
  address.value = isOpen ? (props.initialEmail ?? '') : ''
  currentPassword.value = ''
  token.value = ''
  newPassword.value = ''
  confirming.value = false
  busy.value = false
  error.value = ''
}, { flush: 'sync' })

function back() {
  confirming.value = false
  token.value = ''
  newPassword.value = ''
  error.value = ''
}

async function submit() {
  if (busy.value) return
  const version = dialogVersion
  const email = address.value
  busy.value = true
  error.value = ''
  try {
    if (!confirming.value) {
      if (resetting.value) await api('/auth/password-reset/request', { method: 'POST', body: { email } })
      else await api('/users/me/email/request', { method: 'POST', body: { email, currentPassword: currentPassword.value } })
      if (version !== dialogVersion) return
      currentPassword.value = ''
      confirming.value = true
      return
    }
    if (resetting.value) {
      await api('/auth/password-reset/confirm', { method: 'POST', body: { token: token.value, password: newPassword.value } })
      emit('reset', email)
    } else {
      const user = await api<User>('/users/me/email/confirm', { method: 'POST', body: { token: token.value } })
      emit('updated', user)
    }
    if (version === dialogVersion) open.value = false
  } catch (reason) {
    if (version === dialogVersion) error.value = errorText(reason)
  } finally {
    if (version === dialogVersion) busy.value = false
  }
}
</script>

<template>
  <UiDialog v-model="open" :title="resetting ? '重置密码' : '更改邮箱'">
    <form class="form-stack" :aria-busy="busy" @submit.prevent="submit">
      <template v-if="!confirming">
        <label>{{ resetting ? '账户邮箱' : '新邮箱' }}
          <input v-model.trim="address" type="email" autocomplete="email" required maxlength="254" :disabled="busy" />
        </label>
        <label v-if="!resetting">当前密码
          <input v-model="currentPassword" type="password" autocomplete="current-password" required maxlength="256" :disabled="busy" />
        </label>
      </template>
      <template v-else>
        <p class="muted" role="status">
          {{ resetting ? '如果此邮箱已注册，你将收到验证码。' : '验证码已发到新邮箱。' }}验证码有效期为 15 分钟。
        </p>
        <label>邮箱验证码
          <input v-model.trim="token" autocomplete="one-time-code" autocapitalize="off" spellcheck="false"
            required minlength="32" maxlength="32" :disabled="busy" />
        </label>
        <label v-if="resetting">新密码
          <input v-model="newPassword" type="password" autocomplete="new-password" required minlength="8"
            maxlength="256" :disabled="busy" />
        </label>
      </template>
      <p v-if="error" class="error-text" role="alert">{{ error }}</p>
      <div class="dialog-footer">
        <UiButton v-if="confirming" variant="ghost" :disabled="busy" @click="back">返回</UiButton>
        <UiButton type="submit" variant="primary" :disabled="busy">
          {{ busy ? '请稍候…' : !confirming ? '发送验证邮件' : resetting ? '保存新密码' : '验证并保存' }}
        </UiButton>
      </div>
    </form>
  </UiDialog>
</template>
