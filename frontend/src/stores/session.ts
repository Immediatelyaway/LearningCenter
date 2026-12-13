import { defineStore } from 'pinia'
import { ref } from 'vue'
import { api, ApiError, resetCsrf } from '../api/http'
import { accentPalette, defaultAccent } from '../app/accent'
import type { Preferences, User } from '../types/model'

export const defaultFontSize = 16
const defaults = (): Preferences => ({ theme: 'system', accentColor: defaultAccent, density: 'standard', locale: 'zh-CN', preferences: {}, layout: {}, layoutVersion: 1 })
const scheme = matchMedia('(prefers-color-scheme: dark)')

export const useSession = defineStore('session', () => {
  const user = ref<User | null>(null)
  const preferences = ref<Preferences>(defaults())
  const preferencesReady = ref(false)
  let loaded = false
  let pendingPreference = Promise.resolve()
  function apply() {
    const { theme, accentColor, density, preferences: values } = preferences.value
    const root = document.documentElement
    const dark = theme === 'dark' || (theme === 'system' && scheme.matches)
    try { localStorage.setItem('workspace-theme', theme) } catch {}
    root.dataset.theme = dark ? 'dark' : 'light'
    root.dataset.density = density
    const color = /^#[0-9a-f]{6}$/i.test(accentColor) ? accentColor : defaults().accentColor
    const tones = accentPalette(color, dark)
    root.style.setProperty('--selected-accent', color)
    root.style.setProperty('--accent-fill', tones.fill)
    root.style.setProperty('--accent-ink', tones.ink)
    root.style.setProperty('--on-accent', tones.on)
    root.style.setProperty('--accent-hover-toward', tones.hoverToward)
    root.style.setProperty('--font-size', `${Number(values.fontSize ?? defaultFontSize)}px`)
    root.style.setProperty('--caption-size', `${Number(values.subtitleFontSize ?? 15)}px`)
    document.querySelector('meta[name="theme-color"]')?.setAttribute('content', dark ? '#0e0e0e' : '#f7f8fb')
  }
  scheme.addEventListener('change', apply)

  async function loadPreferences() {
    const result = await api<Partial<Preferences>>('/users/me/preferences')
    preferences.value = { ...defaults(), ...result }
    apply()
    preferencesReady.value = true
  }
  async function initialize() {
    if (loaded) return
    try {
      user.value = await api<User>('/users/me', { announceUnauthorized: false })
      await loadPreferences()
    } catch (error) {
      if (!(error instanceof ApiError) || error.status !== 401) throw error
      user.value = null
    }
    loaded = true
  }
  async function enter(action: 'login' | 'register', body: Record<string, string>) {
    await api<User>('/auth/' + action, { method: 'POST', body })
    resetCsrf()
    user.value = await api<User>('/users/me')
    await loadPreferences()
  }
  function clear() {
    user.value = null
    preferencesReady.value = false
    resetCsrf()
  }
  async function logout() {
    await api('/auth/logout', { method: 'POST' })
    clear()
  }
  function save(patch: Partial<Preferences>) {
    const next = pendingPreference.catch(() => {}).then(async () => {
      const result = await api<Preferences>('/users/me/preferences', { method: 'PATCH', body: patch })
      preferences.value = { ...defaults(), ...result }
      apply()
    })
    pendingPreference = next
    return next
  }
  return { user, preferences, preferencesReady, initialize, enter, clear, logout, save }
})
